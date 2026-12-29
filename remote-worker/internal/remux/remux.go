package remux

import (
	"bufio"
	"context"
	"encoding/binary"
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

// ExtractThumbnailBytes extracts a single JPEG poster frame strictly into memory via pipe:1
// (never writing a plaintext thumbnail to disk, suitable for private vault encryption).
func (r *Remuxer) ExtractThumbnailBytes(ctx context.Context, videoPath string) ([]byte, error) {
	if !r.HasFFmpeg() {
		return nil, errors.New("ffmpeg unavailable")
	}
	run := func(seek bool) ([]byte, error) {
		args := []string{"-v", "error"}
		if seek {
			args = append(args, "-ss", "00:00:02")
		}
		args = append(args,
			"-i", videoPath,
			"-frames:v", "1",
			"-vf", "scale=480:-1",
			"-f", "image2pipe",
			"-vcodec", "mjpeg",
			"-q:v", "4",
			"pipe:1",
		)
		out, err := exec.CommandContext(ctx, r.FFmpegPath, args...).Output()
		if err != nil {
			return nil, err
		}
		if len(out) < 32 {
			return nil, errors.New("ffmpeg produced empty thumbnail")
		}
		return out, nil
	}
	if data, err := run(true); err == nil {
		return data, nil
	}
	return run(false)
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

	// Single-track TS (video + optional muxed audio in the same TS stream): stream lazily with constant RAM
	if len(audioFiles) == 0 {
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
	} else {
		// Dual-track TS: demux video and audio concurrently via small bounded channels and
		// interleave by ascending DTS so playback never seeks across the whole file.
		type tsFrame struct {
			cid  mpeg2.TS_STREAM_TYPE
			data []byte
			pts  uint64
			dts  uint64
		}
		interleaveCtx, cancelInterleave := context.WithCancel(ctx)
		defer cancelInterleave()

		videoCh := make(chan tsFrame, 32)
		audioCh := make(chan tsFrame, 64)
		videoErrCh := make(chan error, 1)
		audioErrCh := make(chan error, 1)

		go func() {
			defer close(videoCh)
			demux := mpeg2.NewTSDemuxer()
			demux.OnFrame = func(cid mpeg2.TS_STREAM_TYPE, frame []byte, pts uint64, dts uint64) {
				if len(frame) == 0 || (cid != mpeg2.TS_STREAM_H264 && cid != mpeg2.TS_STREAM_H265) {
					return
				}
				cp := make([]byte, len(frame))
				copy(cp, frame)
				nPTS, nDTS := videoClock.normalize(pts, dts)
				select {
				case videoCh <- tsFrame{cid: cid, data: cp, pts: nPTS, dts: nDTS}:
				case <-interleaveCtx.Done():
				}
			}
			r := newSequentialFileReader(interleaveCtx, videoFiles)
			defer r.Close()
			err := demux.Input(bufio.NewReaderSize(r, 64*1024))
			if err != nil && !errors.Is(err, io.EOF) {
				videoErrCh <- err
			} else {
				videoErrCh <- nil
			}
		}()

		go func() {
			defer close(audioCh)
			demux := mpeg2.NewTSDemuxer()
			demux.OnFrame = func(cid mpeg2.TS_STREAM_TYPE, frame []byte, pts uint64, dts uint64) {
				if len(frame) == 0 {
					return
				}
				switch cid {
				case mpeg2.TS_STREAM_AAC, mpeg2.TS_STREAM_AUDIO_MPEG1, mpeg2.TS_STREAM_AUDIO_MPEG2:
					cp := make([]byte, len(frame))
					copy(cp, frame)
					select {
					case audioCh <- tsFrame{cid: cid, data: cp, pts: pts, dts: dts}:
					case <-interleaveCtx.Done():
					}
				}
			}
			r := newSequentialFileReader(interleaveCtx, audioFiles)
			defer r.Close()
			err := demux.Input(bufio.NewReaderSize(r, 64*1024))
			if err != nil && !errors.Is(err, io.EOF) {
				audioErrCh <- err
			} else {
				audioErrCh <- nil
			}
		}()

		nextV, okV := <-videoCh
		nextA, okA := <-audioCh
		var audioPeekDTS uint64
		if okA {
			// Preview normalized DTS on demand only when writing; compare using monotonic audioClock estimate
			audioPeekDTS = 0
		}
		var audioBaseDTS int64 = -1
		calcAudioOrderDTS := func(raw uint64) uint64 {
			if audioBaseDTS < 0 {
				audioBaseDTS = int64(raw)
				return 0
			}
			d := int64(raw) - audioBaseDTS
			if d < 0 {
				return audioPeekDTS
			}
			return uint64(d)
		}

		for (okV || okA) && writeErr == nil {
			pickVideo := false
			if okV && okA {
				audioPeekDTS = calcAudioOrderDTS(nextA.dts)
				pickVideo = nextV.dts <= audioPeekDTS
			} else if okV {
				pickVideo = true
			}

			if pickVideo {
				if !hasVideo {
					if nextV.cid == mpeg2.TS_STREAM_H265 {
						vtid = muxer.AddVideoTrack(mp4.MP4_CODEC_H265)
					} else {
						vtid = muxer.AddVideoTrack(mp4.MP4_CODEC_H264)
					}
					hasVideo = true
				}
				writeErr = muxer.Write(vtid, nextV.data, nextV.pts, nextV.dts)
				frameCount++
				nextV, okV = <-videoCh
			} else {
				switch nextA.cid {
				case mpeg2.TS_STREAM_AAC:
					if !hasAudio {
						atid = muxer.AddAudioTrack(mp4.MP4_CODEC_AAC)
						hasAudio = true
					}
					n, err := writeSplitAAC(muxer, atid, audioClock, nextA.data, nextA.pts, nextA.dts)
					writeErr = err
					frameCount += n
				case mpeg2.TS_STREAM_AUDIO_MPEG1, mpeg2.TS_STREAM_AUDIO_MPEG2:
					if !hasAudio {
						atid = muxer.AddAudioTrack(mp4.MP4_CODEC_MP3)
						hasAudio = true
					}
					nPTS, nDTS := audioClock.normalize(nextA.pts, nextA.dts)
					writeErr = muxer.Write(atid, nextA.data, nPTS, nDTS)
					frameCount++
				}
				nextA, okA = <-audioCh
			}
		}

		if writeErr != nil {
			cancelInterleave()
		}
		vErr := <-videoErrCh
		aErr := <-audioErrCh
		if writeErr != nil {
			_ = os.Remove(outPath)
			return fmt.Errorf("mux dual-track TS frames: %w", writeErr)
		}
		if vErr != nil {
			_ = os.Remove(outPath)
			return fmt.Errorf("demux primary TS: %w", vErr)
		}
		if aErr != nil {
			_ = os.Remove(outPath)
			return fmt.Errorf("demux audio TS: %w", aErr)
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

// scanFmp4MinSignedCtsMs walks moov/moof boxes in an fMP4 file (seeking past mdat)
// to find the most-negative signed trun v1 sample_composition_time_offset in milliseconds.
// gomedia's MovDemuxer decodes trun v1 signed int32 offsets as unsigned uint32, which
// wraps negative B-frame CTS offsets into ~+2^32 ticks (hours in the future).
func scanFmp4MinSignedCtsMs(path string) int64 {
	f, err := os.Open(path)
	if err != nil {
		return 0
	}
	defer f.Close()
	fi, err := f.Stat()
	if err != nil {
		return 0
	}
	fileSize := fi.Size()

	timescales := make(map[uint32]uint32)
	var minCtsMs int64 = 0

	var walk func(start, end int64, curTrackID uint32)
	walk = func(start, end int64, curTrackID uint32) {
		pos := start
		var hdr [16]byte
		for pos+8 <= end {
			if _, err := f.ReadAt(hdr[:8], pos); err != nil {
				return
			}
			size := int64(binary.BigEndian.Uint32(hdr[0:4]))
			typ := string(hdr[4:8])
			hdrLen := int64(8)
			if size == 1 {
				if pos+16 > end {
					return
				}
				if _, err := f.ReadAt(hdr[8:16], pos+8); err != nil {
					return
				}
				size = int64(binary.BigEndian.Uint64(hdr[8:16]))
				hdrLen = 16
			} else if size == 0 {
				size = end - pos
			}
			if size < hdrLen || pos+size > end {
				return
			}
			bodyStart := pos + hdrLen
			bodyEnd := pos + size

			switch typ {
			case "moov", "trak", "mdia", "moof", "traf":
				walk(bodyStart, bodyEnd, curTrackID)
			case "tkhd":
				if bodyEnd-bodyStart >= 20 {
					var b [24]byte
					n := bodyEnd - bodyStart
					if n > 24 {
						n = 24
					}
					if _, err := f.ReadAt(b[:n], bodyStart); err == nil {
						ver := b[0]
						if ver == 1 && n >= 24 {
							curTrackID = binary.BigEndian.Uint32(b[20:24])
						} else if ver == 0 && n >= 16 {
							curTrackID = binary.BigEndian.Uint32(b[12:16])
						}
					}
				}
			case "mdhd":
				if curTrackID > 0 && bodyEnd-bodyStart >= 20 {
					var b [24]byte
					n := bodyEnd - bodyStart
					if n > 24 {
						n = 24
					}
					if _, err := f.ReadAt(b[:n], bodyStart); err == nil {
						ver := b[0]
						if ver == 1 && n >= 24 {
							timescales[curTrackID] = binary.BigEndian.Uint32(b[20:24])
						} else if ver == 0 && n >= 16 {
							timescales[curTrackID] = binary.BigEndian.Uint32(b[12:16])
						}
					}
				}
			case "tfhd":
				if bodyEnd-bodyStart >= 8 {
					var b [8]byte
					if _, err := f.ReadAt(b[:], bodyStart); err == nil {
						curTrackID = binary.BigEndian.Uint32(b[4:8])
					}
				}
			case "trun":
				if bodyEnd-bodyStart >= 8 && bodyEnd-bodyStart <= 4*1024*1024 {
					buf := make([]byte, bodyEnd-bodyStart)
					if _, err := f.ReadAt(buf, bodyStart); err == nil {
						ver := buf[0]
						flags := uint32(buf[1])<<16 | uint32(buf[2])<<8 | uint32(buf[3])
						if ver == 1 && (flags&0x000800) != 0 {
							sampleCount := int(binary.BigEndian.Uint32(buf[4:8]))
							off := 8
							if flags&0x000001 != 0 {
								off += 4
							}
							if flags&0x000004 != 0 {
								off += 4
							}
							ts := timescales[curTrackID]
							if ts == 0 {
								ts = 90000
							}
							for i := 0; i < sampleCount; i++ {
								if flags&0x000100 != 0 {
									off += 4
								}
								if flags&0x000200 != 0 {
									off += 4
								}
								if flags&0x000400 != 0 {
									off += 4
								}
								if off+4 > len(buf) {
									break
								}
								ctsSigned := int32(binary.BigEndian.Uint32(buf[off : off+4]))
								off += 4
								if ctsSigned < 0 {
									ctsMs := (int64(ctsSigned) * 1000) / int64(ts)
									if ctsMs < minCtsMs {
										minCtsMs = ctsMs
									}
								}
							}
						}
					}
				}
			}
			pos += size
		}
	}

	walk(0, fileSize, 0)
	return minCtsMs
}

// fixFmp4PacketTimestamps restores negative trun v1 composition time offsets that gomedia
// decoded as unsigned uint32, and applies a constant positive ptsShiftMs so all output samples
// satisfy pts >= dts (required by unsigned ctts v0) while keeping exact A/V sync.
func fixFmp4PacketTimestamps(
	pkt *mp4.AVPacket,
	timescale uint32,
	isVideoPkt bool,
	ptsShiftMs uint64,
) (uint64, uint64) {
	dts := pkt.Dts
	if !isVideoPkt {
		return dts + ptsShiftMs, dts + ptsShiftMs
	}
	rawCtsMs := int64(pkt.Pts) - int64(pkt.Dts)
	if timescale > 0 {
		wrapMs := ((int64(1) << 32) * 1000 + int64(timescale)/2) / int64(timescale)
		if wrapMs > 0 && rawCtsMs > wrapMs/2 {
			rawCtsMs -= wrapMs
		}
	}
	// Guard against extreme corrupt outliers while preserving normal B-frame reordering
	if rawCtsMs < -10000 || rawCtsMs > 10000 {
		rawCtsMs = 0
	}
	shiftedPts := int64(dts) + rawCtsMs + int64(ptsShiftMs)
	if shiftedPts < int64(dts) {
		shiftedPts = int64(dts)
	}
	return uint64(shiftedPts), dts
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

	// Pre-scan trun v1 negative CTS offsets so we can shift video PTS & audio PTS/DTS equally
	// and write valid unsigned ctts v0 with exact B-frame presentation order and zero A/V drift.
	var ptsShiftMs uint64
	if minCts := scanFmp4MinSignedCtsMs(videoBlob); minCts < 0 {
		// +2ms padding absorbs millisecond rounding between (dts+cts)*1000/T and dts*1000/T
		ptsShiftMs = uint64(-minCts) + 2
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

	writePacket := func(pkt *mp4.AVPacket, trackInfoByID map[int]mp4.TrackInfo, allowVideo, allowAudio bool) error {
		if pkt == nil || len(pkt.Data) == 0 {
			return nil
		}
		ti := trackInfoByID[pkt.TrackId]
		switch pkt.Cid {
		case mp4.MP4_CODEC_H264, mp4.MP4_CODEC_H265:
			if !allowVideo {
				return nil
			}
			if !hasVideo {
				var opts []mp4.TrackOption
				if ti.Width > 0 && ti.Height > 0 {
					opts = append(opts, mp4.WithVideoWidth(ti.Width), mp4.WithVideoHeight(ti.Height))
				}
				vtid = muxer.AddVideoTrack(pkt.Cid, opts...)
				hasVideo = true
			}
			outPts, outDts := fixFmp4PacketTimestamps(pkt, ti.Timescale, true, ptsShiftMs)
			if err := muxer.Write(vtid, pkt.Data, outPts, outDts); err != nil {
				return err
			}
			frameCount++
		case mp4.MP4_CODEC_AAC, mp4.MP4_CODEC_MP3, mp4.MP4_CODEC_OPUS:
			if !allowAudio {
				return nil
			}
			if !hasAudio {
				var opts []mp4.TrackOption
				if ti.SampleRate > 0 {
					opts = append(opts, mp4.WithAudioSampleRate(ti.SampleRate))
				}
				if ti.ChannelCount > 0 {
					opts = append(opts, mp4.WithAudioChannelCount(ti.ChannelCount))
				}
				atid = muxer.AddAudioTrack(pkt.Cid, opts...)
				hasAudio = true
			}
			outPts, outDts := fixFmp4PacketTimestamps(pkt, ti.Timescale, false, ptsShiftMs)
			if err := muxer.Write(atid, pkt.Data, outPts, outDts); err != nil {
				return err
			}
			frameCount++
		}
		return nil
	}

	openDemuxer := func(blobPath string) (*os.File, *mp4.MovDemuxer, map[int]mp4.TrackInfo, error) {
		f, err := os.Open(blobPath)
		if err != nil {
			return nil, nil, nil, err
		}
		demuxer := mp4.CreateMp4Demuxer(f)
		tracks, err := demuxer.ReadHead()
		if err != nil {
			f.Close()
			return nil, nil, nil, err
		}
		infoMap := make(map[int]mp4.TrackInfo, len(tracks))
		for _, t := range tracks {
			infoMap[t.TrackId] = t
		}
		return f, demuxer, infoMap, nil
	}

	vf, vDemux, vInfo, err := openDemuxer(videoBlob)
	if err != nil {
		_ = os.Remove(outPath)
		return err
	}
	defer vf.Close()

	if audioBlob == "" {
		for {
			if ctx.Err() != nil {
				_ = os.Remove(outPath)
				return ctx.Err()
			}
			pkt, err := vDemux.ReadPacket()
			if err != nil {
				if errors.Is(err, io.EOF) {
					break
				}
				_ = os.Remove(outPath)
				return err
			}
			if err := writePacket(pkt, vInfo, true, true); err != nil {
				_ = os.Remove(outPath)
				return err
			}
		}
	} else {
		af, aDemux, aInfo, err := openDemuxer(audioBlob)
		if err != nil {
			_ = os.Remove(outPath)
			return err
		}
		defer af.Close()

		readNext := func(d *mp4.MovDemuxer) (*mp4.AVPacket, error) {
			pkt, err := d.ReadPacket()
			if errors.Is(err, io.EOF) {
				return nil, nil
			}
			return pkt, err
		}

		vPkt, err := readNext(vDemux)
		if err != nil {
			_ = os.Remove(outPath)
			return err
		}
		aPkt, err := readNext(aDemux)
		if err != nil {
			_ = os.Remove(outPath)
			return err
		}

		for vPkt != nil || aPkt != nil {
			if ctx.Err() != nil {
				_ = os.Remove(outPath)
				return ctx.Err()
			}
			pickVideo := false
			if vPkt != nil && aPkt != nil {
				pickVideo = vPkt.Dts <= aPkt.Dts
			} else if vPkt != nil {
				pickVideo = true
			}
			if pickVideo {
				if err := writePacket(vPkt, vInfo, true, false); err != nil {
					_ = os.Remove(outPath)
					return err
				}
				vPkt, err = readNext(vDemux)
				if err != nil {
					_ = os.Remove(outPath)
					return err
				}
			} else {
				if err := writePacket(aPkt, aInfo, false, true); err != nil {
					_ = os.Remove(outPath)
					return err
				}
				aPkt, err = readNext(aDemux)
				if err != nil {
					_ = os.Remove(outPath)
					return err
				}
			}
		}
	}

	if frameCount == 0 || (!hasVideo && !hasAudio) {
		_ = os.Remove(outPath)
		return errors.New("no frames extracted from fMP4")
	}
	if err := muxer.WriteTrailer(); err != nil {
		_ = os.Remove(outPath)
		return fmt.Errorf("write MP4 trailer: %w", err)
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
