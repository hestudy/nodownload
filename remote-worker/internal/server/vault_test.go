package server

import (
	"bytes"
	"encoding/base64"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/nodownload/remote-worker/internal/vaultcrypto"
	"github.com/nodownload/remote-worker/internal/worker"
)

func TestRemoteVaultPrivateDownloadEncryptStreamAndIsolation(t *testing.T) {
	ff, err := exec.LookPath("ffmpeg")
	if err != nil {
		t.Skip("ffmpeg not installed; skipping remote vault e2e test")
	}

	tmpDir := t.TempDir()
	tsPath := filepath.Join(tmpDir, "secret.ts")
	if out, err := exec.Command(ff, "-y",
		"-f", "lavfi", "-i", "testsrc=duration=2:size=320x240:rate=25",
		"-f", "lavfi", "-i", "sine=frequency=440:duration=2",
		"-c:v", "libx264", "-pix_fmt", "yuv420p", "-g", "25", "-bf", "0",
		"-c:a", "aac", "-b:a", "64k",
		"-f", "mpegts", tsPath,
	).CombinedOutput(); err != nil {
		t.Fatalf("generate TS: %v\n%s", err, string(out))
	}
	tsBytes, _ := os.ReadFile(tsPath)

	origin := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/seg0.ts" {
			_, _ = w.Write(tsBytes)
			return
		}
		w.WriteHeader(http.StatusNotFound)
	}))
	defer origin.Close()

	outputDir := filepath.Join(tmpDir, "noDownload")
	workDir := filepath.Join(tmpDir, ".nodownload_work")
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

	const apiToken = "vault-api-token"
	apiSrv := httptest.NewServer(New(mgr, apiToken))
	defer apiSrv.Close()

	doReq := func(method, path string, body any, extraHeaders map[string]string) *http.Response {
		var rdr io.Reader
		if body != nil {
			b, _ := json.Marshal(body)
			rdr = bytes.NewReader(b)
		}
		req, err := http.NewRequest(method, apiSrv.URL+path, rdr)
		if err != nil {
			t.Fatal(err)
		}
		req.Header.Set("Authorization", "Bearer "+apiToken)
		for k, v := range extraHeaders {
			req.Header.Set(k, v)
		}
		resp, err := apiSrv.Client().Do(req)
		if err != nil {
			t.Fatal(err)
		}
		return resp
	}

	// 1. Fetch router vault salt and derive PIN key
	infoResp := doReq(http.MethodGet, "/api/v1/vault/info", nil, nil)
	var vInfo worker.VaultInfoResponse
	_ = json.NewDecoder(infoResp.Body).Decode(&vInfo)
	infoResp.Body.Close()
	salt, err := base64.StdEncoding.DecodeString(vInfo.SaltBase64)
	if err != nil || len(salt) != 16 {
		t.Fatalf("expected 16-byte vault salt, got err=%v len=%d", err, len(salt))
	}

	pinKey := vaultcrypto.DeriveKeyPBKDF2SHA256([]byte("246810"), salt, 100000, 32)
	wrongKey := vaultcrypto.DeriveKeyPBKDF2SHA256([]byte("999999"), salt, 100000, 32)
	keyB64 := base64.StdEncoding.EncodeToString(pinKey)

	// 2. Submit private task
	const secretTitle = "绝密私密测试视频_XYZ"
	rawPl := fmt.Sprintf("#EXTM3U\n#EXTINF:2.0,\n%s/seg0.ts\n#EXT-X-ENDLIST\n", origin.URL)
	cResp := doReq(http.MethodPost, "/api/v1/tasks", worker.CreateTaskRequest{
		Title:       secretTitle,
		URL:         origin.URL + "/secret.m3u8",
		Type:        worker.MediaTypeM3U8,
		RawM3u8Text: rawPl,
		IsPrivate:   true,
		VaultKeyB64: keyB64,
	}, nil)
	if cResp.StatusCode != http.StatusCreated {
		b, _ := io.ReadAll(cResp.Body)
		t.Fatalf("create private task failed: %d %s", cResp.StatusCode, string(b))
	}
	var created worker.CreateTaskResponse
	_ = json.NewDecoder(cResp.Body).Decode(&created)
	cResp.Body.Close()

	// 3. Poll /api/v1/vault/tasks until COMPLETED
	var doneTask *worker.RemoteTask
	deadline := time.Now().Add(15 * time.Second)
	for time.Now().Before(deadline) {
		vtResp := doReq(http.MethodGet, "/api/v1/vault/tasks", nil, nil)
		var vtBody struct {
			Tasks []worker.RemoteTask `json:"tasks"`
		}
		_ = json.NewDecoder(vtResp.Body).Decode(&vtBody)
		vtResp.Body.Close()
		for i := range vtBody.Tasks {
			if vtBody.Tasks[i].ID == created.Task.ID &&
				(vtBody.Tasks[i].Status == worker.StatusCompleted || vtBody.Tasks[i].Status == worker.StatusFailed) {
				tCopy := vtBody.Tasks[i]
				doneTask = &tCopy
				break
			}
		}
		if doneTask != nil {
			break
		}
		time.Sleep(100 * time.Millisecond)
	}
	if doneTask == nil || doneTask.Status != worker.StatusCompleted {
		t.Fatalf("private task did not complete: %+v", doneTask)
	}

	// 4. Verify strict isolation: public tasks/files/outputDir & tasks.json have ZERO plaintext leaks
	pubTasksResp := doReq(http.MethodGet, "/api/v1/tasks", nil, nil)
	var pubTasksBody struct {
		Tasks []worker.RemoteTask `json:"tasks"`
	}
	_ = json.NewDecoder(pubTasksResp.Body).Decode(&pubTasksBody)
	pubTasksResp.Body.Close()
	if len(pubTasksBody.Tasks) != 0 {
		t.Fatalf("private task leaked into public /api/v1/tasks: %+v", pubTasksBody.Tasks)
	}

	pubFilesResp := doReq(http.MethodGet, "/api/v1/files", nil, nil)
	var pubFilesBody struct {
		Files []worker.RemoteFile `json:"files"`
	}
	_ = json.NewDecoder(pubFilesResp.Body).Decode(&pubFilesBody)
	pubFilesResp.Body.Close()
	if len(pubFilesBody.Files) != 0 {
		t.Fatalf("private file leaked into public /api/v1/files: %+v", pubFilesBody.Files)
	}

	tasksJSON, _ := os.ReadFile(filepath.Join(workDir, "tasks.json"))
	if strings.Contains(string(tasksJSON), secretTitle) || strings.Contains(string(tasksJSON), keyB64) {
		t.Fatalf("tasks.json leaked plaintext private title or vault key!")
	}

	// 5. Verify /api/v1/vault/files metadata decryption + wrong PIN rejection
	vfResp := doReq(http.MethodGet, "/api/v1/vault/files", nil, nil)
	var vfBody struct {
		Files []worker.VaultEncryptedFile `json:"files"`
	}
	_ = json.NewDecoder(vfResp.Body).Decode(&vfBody)
	vfResp.Body.Close()
	if len(vfBody.Files) != 1 {
		t.Fatalf("expected 1 vault file, got %d", len(vfBody.Files))
	}
	encMetaBytes, _ := base64.StdEncoding.DecodeString(vfBody.Files[0].MetaEncB64)
	if _, err := vaultcrypto.DecryptBytesGCM(encMetaBytes, wrongKey); err == nil {
		t.Fatalf("wrong PIN key should NOT decrypt vault metadata")
	}
	plainMetaBytes, err := vaultcrypto.DecryptBytesGCM(encMetaBytes, pinKey)
	if err != nil {
		t.Fatalf("right PIN key failed to decrypt metadata: %v", err)
	}
	var parsedMeta struct {
		Title      string `json:"title"`
		DurationMs int64  `json:"durationMs"`
		Width      int    `json:"width"`
	}
	_ = json.Unmarshal(plainMetaBytes, &parsedMeta)
	if parsedMeta.Title != secretTitle || parsedMeta.DurationMs <= 0 || parsedMeta.Width != 320 {
		t.Fatalf("unexpected decrypted vault metadata: %+v", parsedMeta)
	}

	// 6. Stream encrypted .enc via Range, decrypt client-side, and verify 0-error ffmpeg decode!
	fileID := vfBody.Files[0].ID
	hdrResp := doReq(http.MethodGet, "/api/v1/vault/files/"+fileID+"/stream", nil, map[string]string{
		"Range": "bytes=0-31",
	})
	hdrBytes, _ := io.ReadAll(hdrResp.Body)
	hdrResp.Body.Close()
	if hdrResp.StatusCode != http.StatusPartialContent || len(hdrBytes) != 32 {
		t.Fatalf("expected 206 with 32-byte NDVLT001 header, got %d len=%d", hdrResp.StatusCode, len(hdrBytes))
	}
	hdr, err := vaultcrypto.ParseHeader(hdrBytes)
	if err != nil {
		t.Fatalf("ParseHeader failed: %v", err)
	}

	ctResp := doReq(http.MethodGet, "/api/v1/vault/files/"+fileID+"/stream", nil, map[string]string{
		"Range": fmt.Sprintf("bytes=32-%d", 32+hdr.PlaintextLength-1),
	})
	ctBytes, _ := io.ReadAll(ctResp.Body)
	ctResp.Body.Close()
	decryptedMP4, err := vaultcrypto.DecryptRangeAt(pinKey, hdr.BaseIV, 0, ctBytes)
	if err != nil {
		t.Fatalf("DecryptRangeAt failed: %v", err)
	}

	decPath := filepath.Join(tmpDir, "decrypted.mp4")
	_ = os.WriteFile(decPath, decryptedMP4, 0o644)
	decOut, err := exec.Command(ff, "-v", "error", "-i", decPath, "-f", "null", "-").CombinedOutput()
	if err != nil || strings.TrimSpace(string(decOut)) != "" {
		t.Fatalf("decrypted vault MP4 failed ffmpeg decode: err=%v out=%q", err, string(decOut))
	}
}

func TestAutoRetryAndPrivateResumeAfterRestartPreservesSegments(t *testing.T) {
	ff, err := exec.LookPath("ffmpeg")
	if err != nil {
		t.Skip("ffmpeg not installed; skipping resume/auto-retry test")
	}

	tmpDir := t.TempDir()
	tsPath := filepath.Join(tmpDir, "seg.ts")
	if out, err := exec.Command(ff, "-y",
		"-f", "lavfi", "-i", "testsrc=duration=1:size=320x240:rate=25",
		"-f", "lavfi", "-i", "sine=frequency=440:duration=1",
		"-c:v", "libx264", "-pix_fmt", "yuv420p", "-g", "25", "-bf", "0",
		"-c:a", "aac", "-b:a", "64k",
		"-f", "mpegts", tsPath,
	).CombinedOutput(); err != nil {
		t.Fatalf("generate TS: %v\n%s", err, string(out))
	}
	tsBytes, _ := os.ReadFile(tsPath)

	var seg0Hits atomic.Int32
	var seg1FailUntil atomic.Int32
	seg1FailUntil.Store(6) // fail first 6 attempts (>5 per-segment retries) so task-level auto-retry triggers!

	origin := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/seg0.ts":
			seg0Hits.Add(1)
			_, _ = w.Write(tsBytes)
		case "/seg1.ts":
			if seg1FailUntil.Add(-1) >= 0 {
				w.WriteHeader(http.StatusServiceUnavailable)
				return
			}
			_, _ = w.Write(tsBytes)
		default:
			w.WriteHeader(http.StatusNotFound)
		}
	}))
	defer origin.Close()

	outputDir := filepath.Join(tmpDir, "noDownload")
	workDir := filepath.Join(tmpDir, ".nodownload_work")
	mgr, err := worker.NewManager(worker.Config{
		OutputDir:       outputDir,
		WorkDir:         workDir,
		FFmpegPath:      "/nonexistent/ffmpeg",
		HTTPClient:      origin.Client(),
		AutoRetryDelays: []time.Duration{50 * time.Millisecond, 100 * time.Millisecond},
	})
	if err != nil {
		t.Fatal(err)
	}
	defer mgr.Close()

	// 1. Test automatic task-level retry on transient 503: seg0 must NOT be re-fetched!
	rawPl := fmt.Sprintf("#EXTM3U\n#EXTINF:1.0,\n%s/seg0.ts\n#EXTINF:1.0,\n%s/seg1.ts\n#EXT-X-ENDLIST\n", origin.URL, origin.URL)
	res, err := mgr.Enqueue(worker.CreateTaskRequest{
		Title:       "AutoRetryVideo",
		URL:         origin.URL + "/auto.m3u8",
		Type:        worker.MediaTypeM3U8,
		RawM3u8Text: rawPl,
	})
	if err != nil {
		t.Fatal(err)
	}

	deadline := time.Now().Add(20 * time.Second)
	var finalTask *worker.RemoteTask
	for time.Now().Before(deadline) {
		cur := mgr.GetTask(res.Task.ID)
		if cur != nil && (cur.Status == worker.StatusCompleted || cur.Status == worker.StatusFailed) {
			finalTask = cur
			break
		}
		time.Sleep(50 * time.Millisecond)
	}
	if finalTask == nil || finalTask.Status != worker.StatusCompleted {
		t.Fatalf("expected auto-retry task to complete, got %+v", finalTask)
	}
	if seg0Hits.Load() != 1 {
		t.Fatalf("expected seg0 to be fetched once and skipped on auto-retry, got %d hits", seg0Hits.Load())
	}

	// 2. Test private task resume AFTER simulated router restart with vaultKeyB64 re-injection
	var privSeg0Hits atomic.Int32
	var failPrivSeg1 atomic.Bool
	failPrivSeg1.Store(true)

	privOrigin := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/p0.ts":
			privSeg0Hits.Add(1)
			_, _ = w.Write(tsBytes)
		case "/p1.ts":
			if failPrivSeg1.Load() {
				w.WriteHeader(http.StatusInternalServerError)
				return
			}
			_, _ = w.Write(tsBytes)
		default:
			w.WriteHeader(http.StatusNotFound)
		}
	}))
	defer privOrigin.Close()

	salt, err := mgr.GetOrCreateVaultSalt()
	if err != nil {
		t.Fatal(err)
	}
	pinKey := vaultcrypto.DeriveKeyPBKDF2SHA256([]byte("135790"), salt, 1000, 32)
	keyB64 := base64.StdEncoding.EncodeToString(pinKey)

	privPl := fmt.Sprintf("#EXTM3U\n#EXTINF:1.0,\n%s/p0.ts\n#EXTINF:1.0,\n%s/p1.ts\n#EXT-X-ENDLIST\n", privOrigin.URL, privOrigin.URL)
	mgrNoAuto, err := worker.NewManager(worker.Config{
		OutputDir:       outputDir,
		WorkDir:         workDir,
		FFmpegPath:      "/nonexistent/ffmpeg",
		HTTPClient:      privOrigin.Client(),
		AutoRetryDelays: []time.Duration{},
	})
	if err != nil {
		t.Fatal(err)
	}
	pRes, err := mgrNoAuto.Enqueue(worker.CreateTaskRequest{
		Title:       "重启续传私密视频",
		URL:         privOrigin.URL + "/priv.m3u8",
		Type:        worker.MediaTypeM3U8,
		RawM3u8Text: privPl,
		IsPrivate:   true,
		VaultKeyB64: keyB64,
	})
	if err != nil {
		t.Fatal(err)
	}

	// Wait for it to fail on p1.ts while p0.ts is already saved on disk
	deadline = time.Now().Add(20 * time.Second)
	for time.Now().Before(deadline) {
		cur := mgrNoAuto.GetTask(pRes.Task.ID)
		if cur != nil && cur.Status == worker.StatusFailed {
			break
		}
		time.Sleep(50 * time.Millisecond)
	}
	if privSeg0Hits.Load() != 1 {
		t.Fatalf("expected p0.ts to be downloaded before failure, hits=%d", privSeg0Hits.Load())
	}

	// Simulate router restart (RAM vault keys wiped)
	mgrNoAuto.Close()
	failPrivSeg1.Store(false)

	mgrRestarted, err := worker.NewManager(worker.Config{
		OutputDir:       outputDir,
		WorkDir:         workDir,
		FFmpegPath:      "/nonexistent/ffmpeg",
		HTTPClient:      privOrigin.Client(),
		AutoRetryDelays: []time.Duration{},
	})
	if err != nil {
		t.Fatal(err)
	}
	defer mgrRestarted.Close()

	// Resume without key must fail cleanly
	if _, err := mgrRestarted.ResumeOrRetryTask(pRes.Task.ID, ""); err == nil {
		t.Fatalf("expected resume without vaultKeyB64 after restart to fail")
	}

	// Resume WITH vaultKeyB64 restores key + title in RAM and skips already-downloaded p0.ts!
	if _, err := mgrRestarted.ResumeOrRetryTask(pRes.Task.ID, keyB64); err != nil {
		t.Fatalf("ResumeOrRetryTask with key failed: %v", err)
	}

	deadline = time.Now().Add(15 * time.Second)
	var resumedDone *worker.RemoteTask
	for time.Now().Before(deadline) {
		cur := mgrRestarted.GetTask(pRes.Task.ID)
		if cur != nil && (cur.Status == worker.StatusCompleted || cur.Status == worker.StatusFailed) {
			resumedDone = cur
			break
		}
		time.Sleep(50 * time.Millisecond)
	}
	if resumedDone == nil || resumedDone.Status != worker.StatusCompleted {
		t.Fatalf("expected resumed private task to complete, got %+v", resumedDone)
	}
	if privSeg0Hits.Load() != 1 {
		t.Fatalf("expected p0.ts NOT to be re-downloaded on resume after restart, hits=%d", privSeg0Hits.Load())
	}

	// Verify restored real title inside encrypted metadata!
	vFiles, err := mgrRestarted.ListVaultFiles()
	if err != nil || len(vFiles) == 0 {
		t.Fatalf("expected vault file after resumed private task, err=%v len=%d", err, len(vFiles))
	}
	encMeta, _ := base64.StdEncoding.DecodeString(vFiles[0].MetaEncB64)
	plainMeta, err := vaultcrypto.DecryptBytesGCM(encMeta, pinKey)
	if err != nil {
		t.Fatalf("decrypt restored vault metadata failed: %v", err)
	}
	if !strings.Contains(string(plainMeta), "重启续传私密视频") {
		t.Fatalf("expected original title restored after restart resume, got: %s", string(plainMeta))
	}
}
