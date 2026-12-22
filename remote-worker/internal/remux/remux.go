package remux

import (
	"bufio"
	"context"
	"errors"
	"fmt"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"strings"

	"github.com/yapingcat/gomedia/go-codec"
	"github.com/yapingcat/gomedia/go-mp4"
	"github.com/yapingcat/gomedia/go-mpeg2"
)

type Remuxer struct {
	FFmpegPath string
}

func NewRemuxer(ffmpegPath string) *Remuxer {
	p := strings.TrimSpace(ffmpegPath)
	if p == "" {
		if found, err := exec.LookPath("ffmpeg"); err == nil {
			p = found
		}
	}
	return &Remuxer{FFmpegPath: p}
}

func (r *Remuxer) HasFFmpeg() bool {
	if r.FFmpegPath == "" {
		return false
	}
	_, err := os.Stat(r.FFmpegPath)
	return err == nil
}

func (r *Remuxer) FFmpegVersion(ctx context.Context) string {
	if !r.HasFFmpeg() {
		return ""
	}
	cmd := exec.CommandContext(ctx, r.FFmpegPath, "-version")
	out, err := cmd.Output()
	if err != nil {
		return ""
	}
	line := strings.SplitN(string(out), "\n", 2)[0]
	return strings.TrimSpace(line)
}

// RemuxSegments converts downloaded HLS segments (single-track or separate video+audio)
// into a faststart MP4 file. Uses pure-Go muxing by default (zero external dependencies)
// and falls back to ffmpeg if available and pure-Go encounters an unsupported codec.
func (r *Remuxer) RemuxSegments(
	ctx context.Context,
	videoFiles []string,
	audioFiles []string,
	isFmp4 bool,
	audioIsFmp4 bool,
	outputMP4 string,
	workDir string,
) error {
	if len(videoFiles) == 0 {
		return errors.New("no video segments to remux")
	}
	if err := os.MkdirAll(filepath.Dir(outputMP4), 0o755); err != nil {
		return err
	}

	// 1. Pure-Go path (always preferred on low-flash routers where ffmpeg is absent)
	if !isFmp4 && (len(audioFiles) == 0 || !audioIsFmp4) {
		rawOut := filepath.Join(workDir, "remux_raw.mp4")
		err := remuxTSPureGo(ctx, videoFiles, audioFiles, rawOut)
		if err == nil {
			return MakeFaststart(rawOut, outputMP4)
		}
		if !r.HasFFmpeg() {
			return fmt.Errorf("pure-Go TS remux failed (and ffmpeg unavailable): %w", err)
		}
		// Fall through to ffmpeg fallback if installed
	}

	if isFmp4 {
		// Try pure-Go fMP4 -> MP4 remux (handles single-track and dual-track fMP4)
		rawOut := filepath.Join(workDir, "remux_fmp4_raw.mp4")
		if err := remuxFmp4PureGo(ctx, videoFiles, audioFiles, rawOut, workDir); err == nil {
			return MakeFaststart(rawOut, outputMP4)
		}
		// Fallback for single-track fMP4: direct binary concat produces a valid fragmented MP4
		if len(audioFiles) == 0 {
			return concatFiles(videoFiles, outputMP4)
		}
		if !r.HasFFmpeg() {
			return errors.New("dual-track fMP4 remux failed in pure-Go and ffmpeg is unavailable")
		}
	}

	// 2. Optional ffmpeg fallback
	return r.remuxWithFFmpeg(ctx, videoFiles, audioFiles, isFmp4, audioIsFmp4, outputMP4, workDir)
}

// ExtractThumbnail optionally uses ffmpeg (if installed) to render a JPEG poster frame.
func (r *Remuxer) ExtractThumbnail(ctx context.Context, videoPath, thumbPath string) error {
	if !r.HasFFmpeg() {
		return errors.New("ffmpeg unavailable")
	}
	if err := os.MkdirAll(filepath.Dir(thumbPath), 0o755); err != nil {
		return err
	}
	tmp := thumbPath + ".tmp.jpg"
	cmd := exec.CommandContext(
		ctx,
		r.FFmpegPath,
		"-y",
		"-ss", "00:00:02",
		"-i", videoPath,
		"-frames:v", "1",
		"-vf", "scale=480:-1",
		"-q:v", "4",
		tmp,
	)
	if err := cmd.Run(); err != nil {
		// Retry at t=0 for very short clips
		cmd0 := exec.CommandContext(
			ctx,
			r.FFmpegPath,
			"-y",
			"-i", videoPath,
			"-frames:v", "1",
			"-vf", "scale=480:-1",
			"-q:v", "4",
			tmp,
		)
		if err0 := cmd0.Run(); err0 != nil {
			_ = os.Remove(tmp)
			return err0
		}
	}
	return os.Rename(tmp, thumbPath)
}

// tsClockNormalizer smooths PTS/DTS discontinuities (e.g. after #EXT-X-DISCONTINUITY or spliced streams)
// and normalizes timestamps to start at 0ms while keeping monotonic DTS.
type tsClockNormalizer struct {
	initialized bool
	baseOffset  int64
	lastRawDTS  int64
	lastOutDTS  int64
	frameStep   int64
}

func newTSClockNormalizer(defaultStepMs int64) *tsClockNormalizer {
	return &tsClockNormalizer{frameStep: defaultStepMs}
}

func (n *tsClockNormalizer) normalize(rawPTS, rawDTS uint64) (uint64, uint64) {
	dts := int64(rawDTS)
	pts := int64(rawPTS)
	if pts < dts {
		pts = dts
	}
	ctOffset := pts - dts
	if ctOffset > 2000 {
		ctOffset = 0
	}

	if !n.initialized {
		n.initialized = true
		n.baseOffset = -dts
		n.lastRawDTS = dts
		n.lastOutDTS = 0
		return uint64(ctOffset), 0
	}

	delta := dts - n.lastRawDTS
	// Discontinuity detected: backward jump > 2s or forward gap > 10s
	if delta < -2000 || delta > 10000 {
		expectedOut := n.lastOutDTS + n.frameStep
		n.baseOffset = expectedOut - dts
	} else if delta > 0 && delta < 500 {
		n.frameStep = delta
	}

	outDTS := dts + n.baseOffset
	if outDTS <= n.lastOutDTS {
		outDTS = n.lastOutDTS + 1
	}
	outPTS := outDTS + ctOffset
	n.lastRawDTS = dts
	n.lastOutDTS = outDTS
	return uint64(outPTS), uint64(outDTS)
}

var adtsSampleRates = [...]int{
	96000, 88200, 64000, 48000, 44100, 32000,
	24000, 22050, 16000, 12000, 11025, 8000, 7350,
}

func adtsSampleRate(adts []byte) int {
	if len(adts) < 4 {
		return 44100
	}
	idx := int((adts[2] >> 2) & 0x0F)
	if idx < len(adtsSampleRates) {
		return adtsSampleRates[idx]
	}
	return 44100
}

// writeSplitAAC splits bundled ADTS frames inside a single PES packet and assigns
// accurate monotonic per-frame PTS/DTS derived from the ADTS sample rate.
func writeSplitAAC(
	muxer *mp4.Movmuxer,
	atid uint32,
	clock *tsClockNormalizer,
	pesPayload []byte,
	pts uint64,
	dts uint64,
) (int, error) {
	var (
		frameIdx int
		writeErr error
	)
	basePTS, baseDTS := clock.normalize(pts, dts)
	codec.SplitAACFrame(pesPayload, func(aac []byte) {
		if writeErr != nil || len(aac) < 7 {
			return
		}
		sr := adtsSampleRate(aac)
		offsetMs := uint64(frameIdx*1024*1000) / uint64(sr)
		fPTS := basePTS + offsetMs
		fDTS := baseDTS + offsetMs
		if frameIdx > 0 && int64(fDTS) <= clock.lastOutDTS {
			fDTS = uint64(clock.lastOutDTS + 1)
			fPTS = fDTS
		}
		clock.lastOutDTS = int64(fDTS)
		writeErr = muxer.Write(atid, aac, fPTS, fDTS)
		frameIdx++
	})
	return frameIdx, writeErr
}

func remuxTSPureGo(ctx context.Context, videoFiles []string, audioFiles []string, outPath string) error {
	mp4File, err := os.OpenFile(outPath, os.O_CREATE|os.O_RDWR|os.O_TRUNC, 0o644)
	if err != nil {
		return err
	}
	defer func() {
		mp4File.Close()
	}()

	muxer, err := mp4.CreateMp4Muxer(mp4File)
	if err != nil {
		_ = os.Remove(outPath)
		return err
	}

	var (
		hasVideo   bool
		hasAudio   bool
		vtid       uint32
		atid       uint32
		writeErr   error
		frameCount int
	)

	videoClock := newTSClockNormalizer(40)
	audioClock := newTSClockNormalizer(23)

	// Only take audio from the primary TS stream if no separate audioFiles were provided
	takeAudioFromPrimary := len(audioFiles) == 0

	primaryDemuxer := mpeg2.NewTSDemuxer()
	primaryDemuxer.OnFrame = func(cid mpeg2.TS_STREAM_TYPE, frame []byte, pts uint64, dts uint64) {
		if writeErr != nil || len(frame) == 0 {
			return
		}
		switch cid {
		case mpeg2.TS_STREAM_H264:
			if !hasVideo {
				vtid = muxer.AddVideoTrack(mp4.MP4_CODEC_H264)
				hasVideo = true
			}
			nPTS, nDTS := videoClock.normalize(pts, dts)
			writeErr = muxer.Write(vtid, frame, nPTS, nDTS)
			frameCount++
		case mpeg2.TS_STREAM_H265:
			if !hasVideo {
				vtid = muxer.AddVideoTrack(mp4.MP4_CODEC_H265)
				hasVideo = true
			}
			nPTS, nDTS := videoClock.normalize(pts, dts)
			writeErr = muxer.Write(vtid, frame, nPTS, nDTS)
			frameCount++
		case mpeg2.TS_STREAM_AAC:
			if !takeAudioFromPrimary {
				return
			}
			if !hasAudio {
				atid = muxer.AddAudioTrack(mp4.MP4_CODEC_AAC)
				hasAudio = true
			}
			n, err := writeSplitAAC(muxer, atid, audioClock, frame, pts, dts)
			writeErr = err
			frameCount += n
		case mpeg2.TS_STREAM_AUDIO_MPEG1, mpeg2.TS_STREAM_AUDIO_MPEG2:
			if !takeAudioFromPrimary {
				return
			}
			if !hasAudio {
				atid = muxer.AddAudioTrack(mp4.MP4_CODEC_MP3)
				hasAudio = true
			}
			nPTS, nDTS := audioClock.normalize(pts, dts)
			writeErr = muxer.Write(atid, frame, nPTS, nDTS)
			frameCount++
		}
	}

	// Stream primary TS segments lazily (constant low RAM footprint)
	primaryReader := newSequentialFileReader(ctx, videoFiles)
	defer primaryReader.Close()
	if err := primaryDemuxer.Input(bufio.NewReaderSize(primaryReader, 64*1024)); err != nil && !errors.Is(err, io.EOF) {
		_ = os.Remove(outPath)
		return fmt.Errorf("demux primary TS: %w", err)
	}
	if writeErr != nil {
		_ = os.Remove(outPath)
		return fmt.Errorf("mux primary frames: %w", writeErr)
	}

	// Separate audio TS segments (dual-track HLS)
	if len(audioFiles) > 0 {
		audioDemuxer := mpeg2.NewTSDemuxer()
		audioDemuxer.OnFrame = func(cid mpeg2.TS_STREAM_TYPE, frame []byte, pts uint64, dts uint64) {
			if writeErr != nil || len(frame) == 0 {
				return
			}
			switch cid {
			case mpeg2.TS_STREAM_AAC:
				if !hasAudio {
					atid = muxer.AddAudioTrack(mp4.MP4_CODEC_AAC)
					hasAudio = true
				}
				n, err := writeSplitAAC(muxer, atid, audioClock, frame, pts, dts)
				writeErr = err
				frameCount += n
			case mpeg2.TS_STREAM_AUDIO_MPEG1, mpeg2.TS_STREAM_AUDIO_MPEG2:
				if !hasAudio {
					atid = muxer.AddAudioTrack(mp4.MP4_CODEC_MP3)
					hasAudio = true
				}
				nPTS, nDTS := audioClock.normalize(pts, dts)
				writeErr = muxer.Write(atid, frame, nPTS, nDTS)
				frameCount++
			}
		}
		audioReader := newSequentialFileReader(ctx, audioFiles)
		defer audioReader.Close()
		if err := audioDemuxer.Input(bufio.NewReaderSize(audioReader, 64*1024)); err != nil && !errors.Is(err, io.EOF) {
			_ = os.Remove(outPath)
			return fmt.Errorf("demux audio TS: %w", err)
		}
		if writeErr != nil {
			_ = os.Remove(outPath)
			return fmt.Errorf("mux audio frames: %w", writeErr)
		}
	}

	if frameCount == 0 || (!hasVideo && !hasAudio) {
		_ = os.Remove(outPath)
		return errors.New("no decodable H264/H265/AAC/MP3 frames found in TS segments")
	}

	if err := muxer.WriteTrailer(); err != nil {
		_ = os.Remove(outPath)
		return fmt.Errorf("write MP4 trailer: %w", err)
	}
	return mp4File.Close()
}

func remuxFmp4PureGo(
	ctx context.Context,
	videoFiles []string,
	audioFiles []string,
	outPath string,
	workDir string,
) error {
	videoBlob := filepath.Join(workDir, "fmp4_video_concat.mp4")
	if err := concatFiles(videoFiles, videoBlob); err != nil {
		return err
	}
	defer os.Remove(videoBlob)

	var audioBlob string
	if len(audioFiles) > 0 {
		audioBlob = filepath.Join(workDir, "fmp4_audio_concat.mp4")
		if err := concatFiles(audioFiles, audioBlob); err != nil {
			return err
		}
		defer os.Remove(audioBlob)
	}

	mp4File, err := os.OpenFile(outPath, os.O_CREATE|os.O_RDWR|os.O_TRUNC, 0o644)
	if err != nil {
		return err
	}
	defer mp4File.Close()

	muxer, err := mp4.CreateMp4Muxer(mp4File)
	if err != nil {
		_ = os.Remove(outPath)
		return err
	}

	var (
		hasVideo   bool
		hasAudio   bool
		vtid       uint32
		atid       uint32
		frameCount int
	)

	feedFmp4 := func(blobPath string, allowVideo, allowAudio bool) error {
		f, err := os.Open(blobPath)
		if err != nil {
			return err
		}
		defer f.Close()

		demuxer := mp4.CreateMp4Demuxer(f)
		tracks, err := demuxer.ReadHead()
		if err != nil {
			return err
		}
		trackInfoByID := make(map[int]mp4.TrackInfo, len(tracks))
		for _, t := range tracks {
			trackInfoByID[t.TrackId] = t
		}

		for {
			if ctx.Err() != nil {
				return ctx.Err()
			}
			pkt, err := demuxer.ReadPacket()
			if err != nil {
				if errors.Is(err, io.EOF) {
					break
				}
				return err
			}
			if pkt == nil || len(pkt.Data) == 0 {
				continue
			}
			switch pkt.Cid {
			case mp4.MP4_CODEC_H264, mp4.MP4_CODEC_H265:
				if !allowVideo {
					continue
				}
				if !hasVideo {
					var opts []mp4.TrackOption
					if ti, ok := trackInfoByID[pkt.TrackId]; ok && ti.Width > 0 && ti.Height > 0 {
						opts = append(opts, mp4.WithVideoWidth(ti.Width), mp4.WithVideoHeight(ti.Height))
					}
					vtid = muxer.AddVideoTrack(pkt.Cid, opts...)
					hasVideo = true
				}
				if err := muxer.Write(vtid, pkt.Data, pkt.Pts, pkt.Dts); err != nil {
					return err
				}
				frameCount++
			case mp4.MP4_CODEC_AAC, mp4.MP4_CODEC_MP3, mp4.MP4_CODEC_OPUS:
				if !allowAudio {
					continue
				}
				if !hasAudio {
					var opts []mp4.TrackOption
					if ti, ok := trackInfoByID[pkt.TrackId]; ok {
						if ti.SampleRate > 0 {
							opts = append(opts, mp4.WithAudioSampleRate(ti.SampleRate))
						}
						if ti.ChannelCount > 0 {
							opts = append(opts, mp4.WithAudioChannelCount(ti.ChannelCount))
						}
					}
					atid = muxer.AddAudioTrack(pkt.Cid, opts...)
					hasAudio = true
				}
				if err := muxer.Write(atid, pkt.Data, pkt.Pts, pkt.Dts); err != nil {
					return err
				}
				frameCount++
			}
		}
		return nil
	}

	if err := feedFmp4(videoBlob, true, len(audioFiles) == 0); err != nil {
		_ = os.Remove(outPath)
		return err
	}
	if audioBlob != "" {
		if err := feedFmp4(audioBlob, false, true); err != nil {
			_ = os.Remove(outPath)
			return err
		}
	}
	if frameCount == 0 || (!hasVideo && !hasAudio) {
		_ = os.Remove(outPath)
		return errors.New("no frames extracted from fMP4")
	}
	if err := muxer.WriteTrailer(); err != nil {
		_ = os.Remove(outPath)
		return err
	}
	return mp4File.Close()
}

func (r *Remuxer) remuxWithFFmpeg(
	ctx context.Context,
	videoFiles []string,
	audioFiles []string,
	isFmp4 bool,
	audioIsFmp4 bool,
	outputMP4 string,
	workDir string,
) error {
	videoInput := filepath.Join(workDir, "ff_video.bin")
	if err := concatFiles(videoFiles, videoInput); err != nil {
		return err
	}
	defer os.Remove(videoInput)

	args := []string{"-y", "-i", videoInput}
	if len(audioFiles) > 0 {
		audioInput := filepath.Join(workDir, "ff_audio.bin")
		if err := concatFiles(audioFiles, audioInput); err != nil {
			return err
		}
		defer os.Remove(audioInput)
		args = append(args, "-i", audioInput, "-map", "0:v:0", "-map", "1:a:0")
	}
	_ = isFmp4
	_ = audioIsFmp4
	tmpOut := outputMP4 + ".ff.tmp.mp4"
	args = append(args, "-c", "copy", "-movflags", "+faststart", tmpOut)

	cmd := exec.CommandContext(ctx, r.FFmpegPath, args...)
	out, err := cmd.CombinedOutput()
	if err != nil {
		_ = os.Remove(tmpOut)
		return fmt.Errorf("ffmpeg remux failed: %w (%s)", err, strings.TrimSpace(string(out)))
	}
	return os.Rename(tmpOut, outputMP4)
}

func concatFiles(files []string, dstPath string) error {
	dst, err := os.Create(dstPath)
	if err != nil {
		return err
	}
	buf := make([]byte, 64*1024)
	for _, p := range files {
		src, err := os.Open(p)
		if err != nil {
			dst.Close()
			_ = os.Remove(dstPath)
			return err
		}
		_, err = io.CopyBuffer(dst, src, buf)
		src.Close()
		if err != nil {
			dst.Close()
			_ = os.Remove(dstPath)
			return err
		}
	}
	return dst.Close()
}

// sequentialFileReader streams a slice of files sequentially while keeping only 1 file open at a time.
type sequentialFileReader struct {
	ctx   context.Context
	files []string
	idx   int
	cur   *os.File
}

func newSequentialFileReader(ctx context.Context, files []string) *sequentialFileReader {
	return &sequentialFileReader{ctx: ctx, files: files}
}

func (s *sequentialFileReader) Read(p []byte) (int, error) {
	for {
		if s.ctx.Err() != nil {
			return 0, s.ctx.Err()
		}
		if s.cur == nil {
			if s.idx >= len(s.files) {
				return 0, io.EOF
			}
			f, err := os.Open(s.files[s.idx])
			if err != nil {
				return 0, err
			}
			s.cur = f
			s.idx++
		}
		n, err := s.cur.Read(p)
		if n > 0 {
			if errors.Is(err, io.EOF) {
				s.cur.Close()
				s.cur = nil
				return n, nil
			}
			return n, err
		}
		if errors.Is(err, io.EOF) {
			s.cur.Close()
			s.cur = nil
			continue
		}
		return 0, err
	}
}

func (s *sequentialFileReader) Close() error {
	if s.cur != nil {
		err := s.cur.Close()
		s.cur = nil
		return err
	}
	return nil
}
