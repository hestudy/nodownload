package server

import (
	"bytes"
	"crypto/aes"
	"crypto/cipher"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"os/exec"
	"path/filepath"
	"testing"
	"time"

	"github.com/nodownload/remote-worker/internal/m3u8"
	"github.com/nodownload/remote-worker/internal/remux"
	"github.com/nodownload/remote-worker/internal/worker"
)

func TestAPIEndToEndEncryptedDisguisedM3u8AndRangeStream(t *testing.T) {
	ff, err := exec.LookPath("ffmpeg")
	if err != nil {
		t.Skip("ffmpeg not installed; skipping e2e media API test")
	}

	tmpDir := t.TempDir()
	// 1. Synthesize a real H.264+AAC TS segment
	tsPath := filepath.Join(tmpDir, "real.ts")
	if out, err := exec.Command(ff, "-y",
		"-f", "lavfi", "-i", "testsrc=duration=2:size=320x240:rate=25",
		"-f", "lavfi", "-i", "sine=frequency=440:duration=2",
		"-c:v", "libx264", "-pix_fmt", "yuv420p", "-g", "25", "-bf", "0",
		"-c:a", "aac", "-b:a", "64k",
		"-f", "mpegts", tsPath,
	).CombinedOutput(); err != nil {
		t.Fatalf("generate real TS: %v\n%s", err, string(out))
	}
	rawTS, err := os.ReadFile(tsPath)
	if err != nil {
		t.Fatal(err)
	}

	// 2. Prepend fake PNG header + encrypt with AES-128-CBC
	aesKey := []byte("0123456789abcdef")
	iv := m3u8.ResolveAesIv("", 0)
	disguisedTS := append([]byte{0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x01, 0x02}, rawTS...)
	padLen := aes.BlockSize - (len(disguisedTS) % aes.BlockSize)
	padded := append(disguisedTS, bytes.Repeat([]byte{byte(padLen)}, padLen)...)
	encTS := make([]byte, len(padded))
	blk, _ := aes.NewCipher(aesKey)
	cipher.NewCBCEncrypter(blk, iv).CryptBlocks(encTS, padded)

	// 3. Upstream video origin server (enforces Cookie/Referer, rejects playlist re-fetch with 410, serves 403 endpoint)
	origin := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/blocked.mp4" {
			w.WriteHeader(http.StatusForbidden)
			return
		}
		if r.URL.Path == "/once.m3u8" {
			w.WriteHeader(http.StatusGone)
			return
		}
		if r.Header.Get("Cookie") != "token=abc" || r.Header.Get("Referer") != "https://video.test/" {
			w.WriteHeader(http.StatusForbidden)
			return
		}
		switch r.URL.Path {
		case "/key.bin":
			_, _ = w.Write(aesKey)
		case "/seg0.ts":
			_, _ = w.Write(encTS)
		default:
			w.WriteHeader(http.StatusNotFound)
		}
	}))
	defer origin.Close()

	// 4. Start remote-worker API server (force pure-Go remux by pointing ffmpeg to empty)
	outputDir := filepath.Join(tmpDir, "output")
	workDir := filepath.Join(tmpDir, "work")
	mgr, err := worker.NewManager(worker.Config{
		OutputDir:  outputDir,
		WorkDir:    workDir,
		FFmpegPath: "/nonexistent/ffmpeg",
		HTTPClient: origin.Client(),
	})
	if err != nil {
		t.Fatal(err)
	}
	defer mgr.Close()

	const apiToken = "super-secret-mesh-token"
	apiSrv := httptest.NewServer(New(mgr, apiToken))
	defer apiSrv.Close()

	doReq := func(method, path string, body any, tok string, extraHeaders map[string]string) *http.Response {
		var rdr io.Reader
		if body != nil {
			b, _ := json.Marshal(body)
			rdr = bytes.NewReader(b)
		}
		req, err := http.NewRequest(method, apiSrv.URL+path, rdr)
		if err != nil {
			t.Fatal(err)
		}
		if tok != "" {
			req.Header.Set("Authorization", "Bearer "+tok)
		}
		for k, v := range extraHeaders {
			req.Header.Set(k, v)
		}
		resp, err := apiSrv.Client().Do(req)
		if err != nil {
			t.Fatal(err)
		}
		return resp
	}

	// Web UI should be accessible without Bearer token so browser can prompt for token
	uiResp := doReq(http.MethodGet, "/", nil, "", nil)
	uiBody, _ := io.ReadAll(uiResp.Body)
	uiResp.Body.Close()
	if uiResp.StatusCode != http.StatusOK || !bytes.Contains(uiBody, []byte("noDownload")) {
		t.Fatalf("expected 200 HTML Web UI at /, got status=%d len=%d", uiResp.StatusCode, len(uiBody))
	}

	// Auth rejection check
	if resp := doReq(http.MethodGet, "/api/v1/health", nil, "", nil); resp.StatusCode != http.StatusUnauthorized {
		t.Fatalf("expected 401 without token, got %d", resp.StatusCode)
	} else {
		resp.Body.Close()
	}
	if resp := doReq(http.MethodGet, "/api/v1/health", nil, "wrong", nil); resp.StatusCode != http.StatusUnauthorized {
		t.Fatalf("expected 401 with wrong token, got %d", resp.StatusCode)
	} else {
		resp.Body.Close()
	}

	// Health check
	hResp := doReq(http.MethodGet, "/api/v1/health", nil, apiToken, nil)
	var health worker.HealthResponse
	_ = json.NewDecoder(hResp.Body).Decode(&health)
	hResp.Body.Close()
	if health.Status != "ok" || !health.PureGoRemuxEnabled || health.FreeSpaceBytes <= 0 {
		t.Fatalf("unexpected health response: %+v", health)
	}

	// Enqueue encrypted + PNG-disguised + ad-injected + single-use-token M3U8 task
	rawPlaylist := fmt.Sprintf(`#EXTM3U
#EXT-X-MEDIA-SEQUENCE:0
#EXT-X-KEY:METHOD=AES-128,URI="%s/key.bin"
#EXTINF:2.0,
%s/seg0.ts
#EXT-X-DISCONTINUITY
#EXTINF:5.0,
%s/ads/midroll.ts
#EXT-X-ENDLIST
`, origin.URL, origin.URL, origin.URL)

	cResp := doReq(http.MethodPost, "/api/v1/tasks", worker.CreateTaskRequest{
		Title:       "测试视频/特殊字符:01",
		URL:         origin.URL + "/once.m3u8",
		Type:        worker.MediaTypeM3U8,
		Headers:     map[string]string{"Cookie": "token=abc", "Referer": "https://video.test/"},
		RawM3u8Text: rawPlaylist,
	}, apiToken, nil)
	if cResp.StatusCode != http.StatusCreated {
		b, _ := io.ReadAll(cResp.Body)
		t.Fatalf("expected 201 Created, got %d: %s", cResp.StatusCode, string(b))
	}
	var created worker.CreateTaskResponse
	_ = json.NewDecoder(cResp.Body).Decode(&created)
	cResp.Body.Close()

	// Poll until completed
	var finalTask worker.RemoteTask
	deadline := time.Now().Add(15 * time.Second)
	for time.Now().Before(deadline) {
		gResp := doReq(http.MethodGet, "/api/v1/tasks/"+created.Task.ID, nil, apiToken, nil)
		_ = json.NewDecoder(gResp.Body).Decode(&finalTask)
		gResp.Body.Close()
		if finalTask.Status == worker.StatusCompleted || finalTask.Status == worker.StatusFailed {
			break
		}
		time.Sleep(100 * time.Millisecond)
	}
	if finalTask.Status != worker.StatusCompleted {
		t.Fatalf("expected COMPLETED, got %s (err=%s)", finalTask.Status, finalTask.ErrorMessage)
	}
	if finalTask.OutputFileID == "" {
		t.Fatalf("expected OutputFileID to be set")
	}

	// Verify file listing & metadata
	fResp := doReq(http.MethodGet, "/api/v1/files", nil, apiToken, nil)
	var filesBody struct {
		Files []worker.RemoteFile `json:"files"`
	}
	_ = json.NewDecoder(fResp.Body).Decode(&filesBody)
	fResp.Body.Close()
	if len(filesBody.Files) != 1 || filesBody.Files[0].DurationMs <= 0 || filesBody.Files[0].Width != 320 {
		t.Fatalf("unexpected remote files list: %+v", filesBody.Files)
	}

	// Verify faststart on disk
	diskMP4 := filepath.Join(outputDir, finalTask.OutputFileName)
	if !remux.HasFaststart(diskMP4) {
		t.Fatalf("expected output MP4 to have faststart")
	}

	// Verify Range streaming (206 Partial Content)
	sResp := doReq(http.MethodGet, "/api/v1/files/"+finalTask.OutputFileID+"/stream", nil, apiToken, map[string]string{
		"Range": "bytes=0-1023",
	})
	chunk, _ := io.ReadAll(sResp.Body)
	sResp.Body.Close()
	if sResp.StatusCode != http.StatusPartialContent || len(chunk) != 1024 {
		t.Fatalf("expected 206 with 1024 bytes, got status=%d len=%d", sResp.StatusCode, len(chunk))
	}
	diskFull, _ := os.ReadFile(diskMP4)
	if !bytes.Equal(chunk, diskFull[:1024]) {
		t.Fatalf("streamed Range bytes do not match file on disk")
	}

	// Verify 403 upstream sets errorKind=auth_or_ip_blocked
	bResp := doReq(http.MethodPost, "/api/v1/tasks", worker.CreateTaskRequest{
		Title: "Blocked Video",
		URL:   origin.URL + "/blocked.mp4",
		Type:  worker.MediaTypeMP4,
	}, apiToken, nil)
	var blockedCreated worker.CreateTaskResponse
	_ = json.NewDecoder(bResp.Body).Decode(&blockedCreated)
	bResp.Body.Close()

	var blockedTask worker.RemoteTask
	deadline = time.Now().Add(5 * time.Second)
	for time.Now().Before(deadline) {
		gResp := doReq(http.MethodGet, "/api/v1/tasks/"+blockedCreated.Task.ID, nil, apiToken, nil)
		_ = json.NewDecoder(gResp.Body).Decode(&blockedTask)
		gResp.Body.Close()
		if blockedTask.Status == worker.StatusFailed {
			break
		}
		time.Sleep(50 * time.Millisecond)
	}
	if blockedTask.Status != worker.StatusFailed || blockedTask.ErrorKind != worker.ErrorAuthOrIPBlocked {
		t.Fatalf("expected FAILED with auth_or_ip_blocked, got status=%s kind=%s err=%s", blockedTask.Status, blockedTask.ErrorKind, blockedTask.ErrorMessage)
	}

	// Simulate restart: new Manager loads persisted tasks & files
	mgr.Close()
	mgr2, err := worker.NewManager(worker.Config{
		OutputDir: outputDir,
		WorkDir:   workDir,
	})
	if err != nil {
		t.Fatal(err)
	}
	defer mgr2.Close()
	if len(mgr2.ListTasks()) != 2 || len(mgr2.ListFiles()) != 1 {
		t.Fatalf("expected persistence across restart: tasks=%d files=%d", len(mgr2.ListTasks()), len(mgr2.ListFiles()))
	}
}
