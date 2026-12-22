package remux

import (
	"context"
	"encoding/json"
	"os"
	"os/exec"
	"path/filepath"
	"sort"
	"strings"
	"testing"
)

func requireFFmpegTools(t *testing.T) (string, string) {
	t.Helper()
	ff, err1 := exec.LookPath("ffmpeg")
	fp, err2 := exec.LookPath("ffprobe")
	if err1 != nil || err2 != nil {
		t.Skip("ffmpeg/ffprobe not installed on test host; skipping real media remux test")
	}
	return ff, fp
}

func verifyMP4WithFFprobeAndDecode(t *testing.T, ff, fp, mp4Path string, expectAudio bool) {
	t.Helper()

	if !HasFaststart(mp4Path) {
		t.Fatalf("expected faststart (moov before mdat) in %s", mp4Path)
	}

	meta := ProbeMP4(mp4Path)
	if meta.DurationMs <= 0 || meta.Width == 0 || meta.Height == 0 {
		t.Fatalf("pure-Go ProbeMP4 returned incomplete metadata: %+v", meta)
	}

	// 1. ffprobe stream verification
	out, err := exec.Command(fp, "-v", "error", "-show_streams", "-show_format", "-of", "json", mp4Path).CombinedOutput()
	if err != nil {
		t.Fatalf("ffprobe failed: %v\n%s", err, string(out))
	}
	var parsed struct {
		Streams []struct {
			CodecType string `json:"codec_type"`
			CodecName string `json:"codec_name"`
			Width     int    `json:"width"`
			Height    int    `json:"height"`
		} `json:"streams"`
	}
	if err := json.Unmarshal(out, &parsed); err != nil {
		t.Fatalf("parse ffprobe json: %v", err)
	}
	hasV, hasA := false, false
	for _, s := range parsed.Streams {
		if s.CodecType == "video" {
			hasV = true
		}
		if s.CodecType == "audio" {
			hasA = true
		}
	}
	if !hasV {
		t.Fatalf("ffprobe found no video stream in %s: %s", mp4Path, string(out))
	}
	if expectAudio && !hasA {
		t.Fatalf("ffprobe found no audio stream in %s: %s", mp4Path, string(out))
	}

	// 2. Full frame decode check with zero errors
	decOut, err := exec.Command(ff, "-v", "error", "-i", mp4Path, "-f", "null", "-").CombinedOutput()
	if err != nil || strings.TrimSpace(string(decOut)) != "" {
		t.Fatalf("ffmpeg decode reported errors for %s: err=%v output=%q", mp4Path, err, string(decOut))
	}
}

func TestPureGoTSRemuxSingleTrackAndDiscontinuity(t *testing.T) {
	ff, fp := requireFFmpegTools(t)
	tmpDir := t.TempDir()

	// Generate a 4-second HLS TS stream (2 segments)
	hlsDir := filepath.Join(tmpDir, "hls")
	_ = os.MkdirAll(hlsDir, 0o755)
	cmd := exec.Command(ff, "-y",
		"-f", "lavfi", "-i", "testsrc=duration=4:size=320x240:rate=25",
		"-f", "lavfi", "-i", "sine=frequency=440:duration=4",
		"-c:v", "libx264", "-pix_fmt", "yuv420p", "-g", "25", "-bf", "0",
		"-c:a", "aac", "-b:a", "64k",
		"-f", "hls", "-hls_time", "2", "-hls_list_size", "0",
		"-hls_segment_filename", filepath.Join(hlsDir, "seg_%03d.ts"),
		filepath.Join(hlsDir, "index.m3u8"),
	)
	if out, err := cmd.CombinedOutput(); err != nil {
		t.Fatalf("generate HLS TS fixture: %v\n%s", err, string(out))
	}

	// Generate an extra independent TS clip starting from PTS=0 to test discontinuity PTS normalization
	clip2 := filepath.Join(tmpDir, "clip2.ts")
	cmd2 := exec.Command(ff, "-y",
		"-f", "lavfi", "-i", "testsrc=duration=2:size=320x240:rate=25",
		"-f", "lavfi", "-i", "sine=frequency=880:duration=2",
		"-c:v", "libx264", "-pix_fmt", "yuv420p", "-g", "25", "-bf", "0",
		"-c:a", "aac", "-b:a", "64k",
		"-f", "mpegts", clip2,
	)
	if out, err := cmd2.CombinedOutput(); err != nil {
		t.Fatalf("generate clip2 fixture: %v\n%s", err, string(out))
	}

	segs, _ := filepath.Glob(filepath.Join(hlsDir, "seg_*.ts"))
	sort.Strings(segs)
	if len(segs) < 2 {
		t.Fatalf("expected >= 2 TS segments, got %d", len(segs))
	}
	segs = append(segs, clip2)

	// Force pure-Go remuxer by setting FFmpegPath to empty / non-existent
	r := &Remuxer{FFmpegPath: ""}
	outMP4 := filepath.Join(tmpDir, "out_ts.mp4")
	workDir := filepath.Join(tmpDir, "work")
	_ = os.MkdirAll(workDir, 0o755)

	if err := r.RemuxSegments(context.Background(), segs, nil, false, false, outMP4, workDir); err != nil {
		t.Fatalf("pure-Go TS remux failed: %v", err)
	}

	verifyMP4WithFFprobeAndDecode(t, ff, fp, outMP4, true)
	meta := ProbeMP4(outMP4)
	if meta.DurationMs < 5000 {
		t.Fatalf("expected ~6s total duration across discontinuity, got %dms", meta.DurationMs)
	}
}

func TestPureGoDualTrackTSRemux(t *testing.T) {
	ff, fp := requireFFmpegTools(t)
	tmpDir := t.TempDir()

	videoTS := filepath.Join(tmpDir, "video_only.ts")
	audioTS := filepath.Join(tmpDir, "audio_only.ts")

	if out, err := exec.Command(ff, "-y",
		"-f", "lavfi", "-i", "testsrc=duration=3:size=640x360:rate=25",
		"-c:v", "libx264", "-pix_fmt", "yuv420p", "-g", "25", "-bf", "0", "-an",
		"-f", "mpegts", videoTS,
	).CombinedOutput(); err != nil {
		t.Fatalf("generate video-only TS: %v\n%s", err, string(out))
	}
	if out, err := exec.Command(ff, "-y",
		"-f", "lavfi", "-i", "sine=frequency=520:duration=3",
		"-c:a", "aac", "-b:a", "96k", "-vn",
		"-f", "mpegts", audioTS,
	).CombinedOutput(); err != nil {
		t.Fatalf("generate audio-only TS: %v\n%s", err, string(out))
	}

	r := &Remuxer{FFmpegPath: ""}
	outMP4 := filepath.Join(tmpDir, "out_dual.mp4")
	workDir := filepath.Join(tmpDir, "work")
	_ = os.MkdirAll(workDir, 0o755)

	if err := r.RemuxSegments(context.Background(), []string{videoTS}, []string{audioTS}, false, false, outMP4, workDir); err != nil {
		t.Fatalf("pure-Go dual-track TS remux failed: %v", err)
	}
	verifyMP4WithFFprobeAndDecode(t, ff, fp, outMP4, true)
}

func TestPureGoFmp4Remux(t *testing.T) {
	ff, fp := requireFFmpegTools(t)
	tmpDir := t.TempDir()

	fmp4Dir := filepath.Join(tmpDir, "fmp4")
	_ = os.MkdirAll(fmp4Dir, 0o755)
	if out, err := exec.Command(ff, "-y",
		"-f", "lavfi", "-i", "testsrc=duration=3:size=320x240:rate=25",
		"-f", "lavfi", "-i", "sine=frequency=440:duration=3",
		"-c:v", "libx264", "-pix_fmt", "yuv420p", "-g", "25", "-bf", "0",
		"-c:a", "aac", "-b:a", "64k",
		"-f", "hls", "-hls_time", "1", "-hls_list_size", "0",
		"-hls_segment_type", "fmp4",
		"-hls_fmp4_init_filename", "init.mp4",
		"-hls_segment_filename", filepath.Join(fmp4Dir, "seg_%03d.m4s"),
		filepath.Join(fmp4Dir, "index.m3u8"),
	).CombinedOutput(); err != nil {
		t.Fatalf("generate fMP4 fixture: %v\n%s", err, string(out))
	}

	segs, _ := filepath.Glob(filepath.Join(fmp4Dir, "seg_*.m4s"))
	sort.Strings(segs)
	files := append([]string{filepath.Join(fmp4Dir, "init.mp4")}, segs...)

	r := &Remuxer{FFmpegPath: ""}
	outMP4 := filepath.Join(tmpDir, "out_fmp4.mp4")
	workDir := filepath.Join(tmpDir, "work")
	_ = os.MkdirAll(workDir, 0o755)

	if err := r.RemuxSegments(context.Background(), files, nil, true, false, outMP4, workDir); err != nil {
		t.Fatalf("pure-Go fMP4 remux failed: %v", err)
	}
	verifyMP4WithFFprobeAndDecode(t, ff, fp, outMP4, true)
}
