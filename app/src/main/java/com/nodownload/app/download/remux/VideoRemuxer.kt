package com.nodownload.app.download.remux

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.nio.ByteBuffer

interface VideoRemuxer {
    suspend fun remuxSegmentsToMp4(
        segmentFiles: List<File>,
        isFmp4: Boolean,
        workDir: File,
        outputMp4: File,
        onProgress: (Float) -> Unit
    ): File

    suspend fun remuxAudioVideoToMp4(
        videoSegments: List<File>,
        videoIsFmp4: Boolean,
        audioSegments: List<File>,
        audioIsFmp4: Boolean,
        workDir: File,
        outputMp4: File,
        onProgress: (Float) -> Unit
    ): File
}

/**
 * Lossless remuxer built on Android's native MediaExtractor + MediaMuxer (-c copy equivalent).
 * Supports both single-stream HLS (TS/fMP4) and dual-track HLS (#EXT-X-MEDIA:TYPE=AUDIO)
 * with timestamp-interleaved muxing and discontinuity PTS offset continuity.
 */
class AndroidMediaMuxerRemuxer : VideoRemuxer {

    internal class TrackPtsNormalizer(
        private val defaultStepUs: Long,
        private val allowBFrameReordering: Boolean = false
    ) {
        private var lastRawPts: Long = -1L
        private var maxRawPts: Long = -1L
        private var lastOutPts: Long = -1L
        private var maxOutPts: Long = -1L
        private var offsetUs: Long = 0L

        fun normalize(rawPtsUs: Long): Long {
            val safeRaw = rawPtsUs.coerceAtLeast(0L)
            if (allowBFrameReordering) {
                // Only treat a large backward jump (> 0.5s from max raw PTS) as an #EXT-X-DISCONTINUITY.
                // Small backward deltas within a GOP (e.g. 33–200ms) are legitimate B-frame presentation
                // timestamps in decode order and MUST be preserved so MediaMuxer writes accurate ctts.
                if (maxRawPts >= 0L && safeRaw < maxRawPts && (maxRawPts - safeRaw) > 500_000L) {
                    offsetUs = (maxOutPts + defaultStepUs) - safeRaw
                    maxRawPts = safeRaw
                }
                val outPts = (safeRaw + offsetUs).coerceAtLeast(0L)
                if (safeRaw > maxRawPts) maxRawPts = safeRaw
                if (outPts > maxOutPts) maxOutPts = outPts
                lastRawPts = safeRaw
                lastOutPts = outPts
                return outPts
            }

            if (lastRawPts >= 0L && lastRawPts > safeRaw && (lastRawPts - safeRaw) > 500_000L) {
                // Backward jump across #EXT-X-DISCONTINUITY: shift offset smoothly forward
                offsetUs = (lastOutPts + defaultStepUs) - safeRaw
            }
            var outPts = safeRaw + offsetUs
            if (lastOutPts >= 0L && outPts <= lastOutPts) {
                outPts = lastOutPts + 1L
            }
            lastRawPts = safeRaw
            lastOutPts = outPts
            if (safeRaw > maxRawPts) maxRawPts = safeRaw
            if (outPts > maxOutPts) maxOutPts = outPts
            return outPts
        }
    }

    override suspend fun remuxSegmentsToMp4(
        segmentFiles: List<File>,
        isFmp4: Boolean,
        workDir: File,
        outputMp4: File,
        onProgress: (Float) -> Unit
    ): File = withContext(Dispatchers.IO) {
        require(segmentFiles.isNotEmpty()) { "无待封装分片" }
        outputMp4.parentFile?.mkdirs()

        val combinedFile = File(workDir, if (isFmp4) "combined.mp4" else "combined.ts")
        concatSegments(segmentFiles, combinedFile) { p -> onProgress(p * 0.35f) }

        val remuxSuccess = runCatching {
            remuxSingleInput(combinedFile, outputMp4) { p ->
                onProgress(0.35f + p * 0.65f)
            }
            true
        }.onFailure {
            Log.e(TAG, "Single-input remux failed, falling back to combined stream", it)
        }.getOrElse { false }

        if (!remuxSuccess || !outputMp4.exists() || outputMp4.length() == 0L) {
            combinedFile.copyTo(outputMp4, overwrite = true)
        }
        combinedFile.delete()
        onProgress(1f)
        outputMp4
    }

    override suspend fun remuxAudioVideoToMp4(
        videoSegments: List<File>,
        videoIsFmp4: Boolean,
        audioSegments: List<File>,
        audioIsFmp4: Boolean,
        workDir: File,
        outputMp4: File,
        onProgress: (Float) -> Unit
    ): File = withContext(Dispatchers.IO) {
        require(videoSegments.isNotEmpty()) { "无待封装视频分片" }
        if (audioSegments.isEmpty()) {
            return@withContext remuxSegmentsToMp4(videoSegments, videoIsFmp4, workDir, outputMp4, onProgress)
        }
        outputMp4.parentFile?.mkdirs()

        val combinedVideo = File(workDir, if (videoIsFmp4) "combined_video.mp4" else "combined_video.ts")
        val combinedAudio = File(workDir, if (audioIsFmp4) "combined_audio.mp4" else "combined_audio.ts")

        concatSegments(videoSegments, combinedVideo) { p -> onProgress(p * 0.2f) }
        concatSegments(audioSegments, combinedAudio) { p -> onProgress(0.2f + p * 0.15f) }

        val remuxSuccess = runCatching {
            remuxDualInputsInterleaved(combinedVideo, combinedAudio, outputMp4) { p ->
                onProgress(0.35f + p * 0.65f)
            }
            true
        }.onFailure {
            Log.e(TAG, "Dual-track interleaved remux failed, falling back to video-only", it)
        }.getOrElse { false }

        if (!remuxSuccess || !outputMp4.exists() || outputMp4.length() == 0L) {
            runCatching { remuxSingleInput(combinedVideo, outputMp4) {} }
            if (!outputMp4.exists() || outputMp4.length() == 0L) {
                combinedVideo.copyTo(outputMp4, overwrite = true)
            }
        }
        combinedVideo.delete()
        combinedAudio.delete()
        onProgress(1f)
        outputMp4
    }

    private suspend fun concatSegments(
        segmentFiles: List<File>,
        targetFile: File,
        onProgress: (Float) -> Unit
    ) = withContext(Dispatchers.IO) {
        BufferedOutputStream(targetFile.outputStream(), 256 * 1024).use { out ->
            val buf = ByteArray(64 * 1024)
            segmentFiles.forEachIndexed { index, seg ->
                ensureActive()
                if (seg.exists() && seg.length() > 0L) {
                    seg.inputStream().use { input ->
                        while (true) {
                            val read = input.read(buf)
                            if (read <= 0) break
                            out.write(buf, 0, read)
                        }
                    }
                }
                onProgress((index + 1).toFloat() / segmentFiles.size)
            }
        }
    }

    private suspend fun remuxSingleInput(
        inputFile: File,
        outputMp4: File,
        onProgress: (Float) -> Unit
    ) = withContext(Dispatchers.IO) {
        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        try {
            extractor.setDataSource(inputFile.absolutePath)
            val trackCount = extractor.trackCount
            check(trackCount > 0) { "未能从流中解析出音视频轨道" }

            if (outputMp4.exists()) outputMp4.delete()
            muxer = MediaMuxer(outputMp4.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

            val trackMap = LinkedHashMap<Int, Int>()
            val normalizers = HashMap<Int, TrackPtsNormalizer>()
            var maxDurationUs = 0L
            var maxInputSize = 1024 * 1024

            for (i in 0 until trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/") || mime.startsWith("audio/")) {
                    extractor.selectTrack(i)
                    val dst = muxer.addTrack(format)
                    trackMap[i] = dst
                    val isVideo = mime.startsWith("video/")
                    normalizers[dst] = TrackPtsNormalizer(
                        defaultStepUs = if (isVideo) 33_333L else 23_220L,
                        allowBFrameReordering = isVideo
                    )
                    if (format.containsKey(MediaFormat.KEY_DURATION)) {
                        maxDurationUs = maxOf(maxDurationUs, format.getLong(MediaFormat.KEY_DURATION))
                    }
                    if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                        maxInputSize = maxOf(maxInputSize, format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE))
                    }
                }
            }

            check(trackMap.isNotEmpty()) { "未找到可封装的 video/audio 轨道" }
            muxer.start()

            val buffer = ByteBuffer.allocate(maxInputSize.coerceAtLeast(1024 * 1024))
            val bufferInfo = MediaCodec.BufferInfo()
            var sampleCount = 0

            while (true) {
                ensureActive()
                val srcTrack = extractor.sampleTrackIndex
                if (srcTrack < 0) break
                val dstTrack = trackMap[srcTrack]
                if (dstTrack == null) {
                    extractor.advance()
                    continue
                }

                bufferInfo.offset = 0
                bufferInfo.size = extractor.readSampleData(buffer, 0)
                if (bufferInfo.size < 0) break

                val pts = normalizers[dstTrack]!!.normalize(extractor.sampleTime)
                bufferInfo.presentationTimeUs = pts
                bufferInfo.flags = toMuxerFlags(extractor.sampleFlags)

                muxer.writeSampleData(dstTrack, buffer, bufferInfo)
                extractor.advance()

                sampleCount++
                if (maxDurationUs > 0L && sampleCount % 80 == 0) {
                    onProgress((pts.toFloat() / maxDurationUs.toFloat()).coerceIn(0f, 0.99f))
                }
            }
            muxer.stop()
            onProgress(1f)
        } finally {
            runCatching { muxer?.release() }
            runCatching { extractor.release() }
        }
    }

    /**
     * Interleaves video and audio samples in ascending PTS order so Android's MPEG4Writer
     * never overflows its track interleave buffer on long streams (e.g. 20+ minute TED talks).
     */
    private suspend fun remuxDualInputsInterleaved(
        videoFile: File,
        audioFile: File,
        outputMp4: File,
        onProgress: (Float) -> Unit
    ) = withContext(Dispatchers.IO) {
        val videoExtractor = MediaExtractor()
        val audioExtractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        try {
            videoExtractor.setDataSource(videoFile.absolutePath)
            audioExtractor.setDataSource(audioFile.absolutePath)

            if (outputMp4.exists()) outputMp4.delete()
            muxer = MediaMuxer(outputMp4.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

            var srcVideoTrack = -1
            var dstVideoTrack = -1
            var srcAudioTrack = -1
            var dstAudioTrack = -1
            var maxDurationUs = 0L
            var maxInputSize = 1024 * 1024

            for (i in 0 until videoExtractor.trackCount) {
                val format = videoExtractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/")) {
                    srcVideoTrack = i
                    videoExtractor.selectTrack(i)
                    dstVideoTrack = muxer.addTrack(format)
                    if (format.containsKey(MediaFormat.KEY_DURATION)) {
                        maxDurationUs = maxOf(maxDurationUs, format.getLong(MediaFormat.KEY_DURATION))
                    }
                    if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                        maxInputSize = maxOf(maxInputSize, format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE))
                    }
                    break
                }
            }

            for (i in 0 until audioExtractor.trackCount) {
                val format = audioExtractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    srcAudioTrack = i
                    audioExtractor.selectTrack(i)
                    dstAudioTrack = muxer.addTrack(format)
                    if (format.containsKey(MediaFormat.KEY_DURATION)) {
                        maxDurationUs = maxOf(maxDurationUs, format.getLong(MediaFormat.KEY_DURATION))
                    }
                    if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                        maxInputSize = maxOf(maxInputSize, format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE))
                    }
                    break
                }
            }

            check(dstVideoTrack >= 0 && dstAudioTrack >= 0) {
                "双轨合流失败：dstVideoTrack=$dstVideoTrack, dstAudioTrack=$dstAudioTrack"
            }

            muxer.start()

            val buffer = ByteBuffer.allocate(maxInputSize.coerceAtLeast(1024 * 1024))
            val info = MediaCodec.BufferInfo()
            val videoNorm = TrackPtsNormalizer(33_333L, allowBFrameReordering = true)
            val audioNorm = TrackPtsNormalizer(23_220L, allowBFrameReordering = false)

            fun seekToTrack(ex: MediaExtractor, targetTrack: Int): Boolean {
                while (true) {
                    val idx = ex.sampleTrackIndex
                    if (idx < 0) return false
                    if (idx == targetTrack) return true
                    ex.advance()
                }
            }

            var hasVideo = seekToTrack(videoExtractor, srcVideoTrack)
            var hasAudio = seekToTrack(audioExtractor, srcAudioTrack)
            var nextVideoPts = if (hasVideo) videoNorm.normalize(videoExtractor.sampleTime) else Long.MAX_VALUE
            var nextAudioPts = if (hasAudio) audioNorm.normalize(audioExtractor.sampleTime) else Long.MAX_VALUE
            var sampleCount = 0

            while (hasVideo || hasAudio) {
                ensureActive()
                val pickVideo = if (hasVideo && hasAudio) {
                    nextVideoPts <= nextAudioPts
                } else {
                    hasVideo
                }

                if (pickVideo) {
                    info.offset = 0
                    info.size = videoExtractor.readSampleData(buffer, 0)
                    if (info.size >= 0) {
                        info.presentationTimeUs = nextVideoPts
                        info.flags = toMuxerFlags(videoExtractor.sampleFlags)
                        muxer.writeSampleData(dstVideoTrack, buffer, info)
                    }
                    hasVideo = videoExtractor.advance() && seekToTrack(videoExtractor, srcVideoTrack)
                    nextVideoPts = if (hasVideo) videoNorm.normalize(videoExtractor.sampleTime) else Long.MAX_VALUE
                } else {
                    info.offset = 0
                    info.size = audioExtractor.readSampleData(buffer, 0)
                    if (info.size >= 0) {
                        info.presentationTimeUs = nextAudioPts
                        info.flags = toMuxerFlags(audioExtractor.sampleFlags)
                        muxer.writeSampleData(dstAudioTrack, buffer, info)
                    }
                    hasAudio = audioExtractor.advance() && seekToTrack(audioExtractor, srcAudioTrack)
                    nextAudioPts = if (hasAudio) audioNorm.normalize(audioExtractor.sampleTime) else Long.MAX_VALUE
                }

                sampleCount++
                if (maxDurationUs > 0L && sampleCount % 120 == 0) {
                    val curPts = minOf(
                        if (hasVideo) nextVideoPts else maxDurationUs,
                        if (hasAudio) nextAudioPts else maxDurationUs
                    )
                    onProgress((curPts.toFloat() / maxDurationUs.toFloat()).coerceIn(0f, 0.99f))
                }
            }

            muxer.stop()
            Log.i(TAG, "Dual-track interleaved remux completed: samples=$sampleCount, size=${outputMp4.length()}")
            onProgress(1f)
        } finally {
            runCatching { muxer?.release() }
            runCatching { videoExtractor.release() }
            runCatching { audioExtractor.release() }
        }
    }

    private fun toMuxerFlags(extractorFlags: Int): Int {
        var flags = 0
        if ((extractorFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
            flags = flags or MediaCodec.BUFFER_FLAG_KEY_FRAME
        }
        if ((extractorFlags and MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME) != 0) {
            flags = flags or MediaCodec.BUFFER_FLAG_PARTIAL_FRAME
        }
        return flags
    }

    companion object {
        private const val TAG = "AndroidMediaMuxerRemuxer"
    }
}
