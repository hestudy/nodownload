package server

import (
	"bytes"
	"encoding/base64"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"path/filepath"
	"testing"
	"time"

	"github.com/nodownload/remote-worker/internal/comic"
	"github.com/nodownload/remote-worker/internal/vaultcrypto"
	"github.com/nodownload/remote-worker/internal/worker"
)

func makeTestCbzBytes(t *testing.T) ([]byte, [][]byte) {
	t.Helper()
	dir := t.TempDir()
	p0 := append([]byte{0xFF, 0xD8, 0xFF, 0xE0}, bytes.Repeat([]byte{0x11}, 256)...)
	p1 := append([]byte{0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A}, bytes.Repeat([]byte{0x22}, 256)...)
	f0 := filepath.Join(dir, "0.jpg")
	f1 := filepath.Join(dir, "1.png")
	if err := os.WriteFile(f0, p0, 0o644); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(f1, p1, 0o644); err != nil {
		t.Fatal(err)
	}
	cbzPath := filepath.Join(dir, "sample.cbz")
	if err := comic.PackToCbz([]string{f0, f1}, cbzPath, "上传漫画测试", nil); err != nil {
		t.Fatal(err)
	}
	raw, err := os.ReadFile(cbzPath)
	if err != nil {
		t.Fatal(err)
	}
	return raw, [][]byte{p0, p1}
}

func TestRemoteComicTaskPagesAndPrivateUpload(t *testing.T) {
	p0 := append([]byte{0xFF, 0xD8, 0xFF, 0xE0}, bytes.Repeat([]byte{0x41}, 256)...)
	p1 := append([]byte{0xFF, 0xD8, 0xFF, 0xE0}, bytes.Repeat([]byte{0x42}, 256)...)

	origin := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "image/jpeg")
		if r.URL.Path == "/1.jpg" {
			_, _ = w.Write(p0)
		} else {
			_, _ = w.Write(p1)
		}
	}))
	defer origin.Close()

	outDir := filepath.Join(t.TempDir(), "output")
	workDir := filepath.Join(t.TempDir(), "work")
	mgr, err := worker.NewManager(worker.Config{
		OutputDir: outDir,
		WorkDir:   workDir,
	})
	if err != nil {
		t.Fatal(err)
	}
	defer mgr.Close()

	srv := httptest.NewServer(New(mgr, "secret-tok"))
	defer srv.Close()

	// 1. Enqueue public remote comic task
	specBytes, _ := json.Marshal(comic.Spec{
		Mode:      comic.ModeWebtoon,
		PageURL:   origin.URL + "/ch/1",
		ImageURLs: []string{origin.URL + "/1.jpg", origin.URL + "/2.jpg"},
	})
	taskReqBytes, _ := json.Marshal(worker.CreateTaskRequest{
		Title:         "远端公有漫画",
		URL:           origin.URL + "/ch/1",
		Type:          worker.MediaTypeComic,
		ComicSpecJSON: string(specBytes),
	})
	req, _ := http.NewRequest(http.MethodPost, srv.URL+"/api/v1/tasks", bytes.NewReader(taskReqBytes))
	req.Header.Set("Authorization", "Bearer secret-tok")
	resp, err := http.DefaultClient.Do(req)
	if err != nil || resp.StatusCode != http.StatusCreated {
		t.Fatalf("enqueue comic failed: err=%v status=%v", err, resp.StatusCode)
	}
	var createRes worker.CreateTaskResponse
	_ = json.NewDecoder(resp.Body).Decode(&createRes)
	_ = resp.Body.Close()

	// Wait for completion
	var fileID string
	deadline := time.Now().Add(8 * time.Second)
	for time.Now().Before(deadline) {
		gReq, _ := http.NewRequest(http.MethodGet, srv.URL+"/api/v1/tasks/"+createRes.Task.ID, nil)
		gReq.Header.Set("Authorization", "Bearer secret-tok")
		gResp, _ := http.DefaultClient.Do(gReq)
		var task worker.RemoteTask
		_ = json.NewDecoder(gResp.Body).Decode(&task)
		_ = gResp.Body.Close()
		if task.Status == worker.StatusCompleted {
			fileID = task.OutputFileID
			break
		}
		if task.Status == worker.StatusFailed {
			t.Fatalf("comic task failed: %s", task.ErrorMessage)
		}
		time.Sleep(50 * time.Millisecond)
	}
	if fileID == "" {
		t.Fatal("comic task did not complete in time")
	}

	// 2. Verify page-by-page endpoints (/pages and /pages/{idx}) + cover thumb
	pReq, _ := http.NewRequest(http.MethodGet, srv.URL+"/api/v1/files/"+fileID+"/pages", nil)
	pReq.Header.Set("Authorization", "Bearer secret-tok")
	pResp, err := http.DefaultClient.Do(pReq)
	if err != nil || pResp.StatusCode != http.StatusOK {
		t.Fatalf("list pages failed: err=%v status=%v", err, pResp.StatusCode)
	}
	var pagesPayload struct {
		PageCount int      `json:"pageCount"`
		Pages     []string `json:"pages"`
	}
	_ = json.NewDecoder(pResp.Body).Decode(&pagesPayload)
	_ = pResp.Body.Close()
	if pagesPayload.PageCount != 2 {
		t.Fatalf("expected 2 pages, got %d", pagesPayload.PageCount)
	}

	imgReq, _ := http.NewRequest(http.MethodGet, srv.URL+"/api/v1/files/"+fileID+"/pages/1", nil)
	imgReq.Header.Set("Authorization", "Bearer secret-tok")
	imgResp, err := http.DefaultClient.Do(imgReq)
	if err != nil || imgResp.StatusCode != http.StatusOK {
		t.Fatalf("get page 1 failed: err=%v", err)
	}
	gotP1, _ := io.ReadAll(imgResp.Body)
	_ = imgResp.Body.Close()
	if !bytes.Equal(gotP1, p1) {
		t.Fatal("remote page 1 bytes mismatch")
	}

	// 3. Upload a local Canvas CBZ straight into Private Vault (zero plaintext in public OutputDir)
	rawCbz, _ := makeTestCbzBytes(t)
	vaultKey := bytes.Repeat([]byte{0x5A}, 32)
	keyB64 := base64.StdEncoding.EncodeToString(vaultKey)

	upReq, _ := http.NewRequest(http.MethodPost, srv.URL+"/api/v1/comics/upload", bytes.NewReader(rawCbz))
	upReq.Header.Set("Authorization", "Bearer secret-tok")
	upReq.Header.Set("X-Comic-Title", url.PathEscape("私密Canvas上传"))
	upReq.Header.Set("X-Comic-Private", "true")
	upReq.Header.Set("X-Vault-Key-B64", keyB64)
	upResp, err := http.DefaultClient.Do(upReq)
	if err != nil || upResp.StatusCode != http.StatusCreated {
		t.Fatalf("private comic upload failed: err=%v status=%v", err, upResp.StatusCode)
	}
	var upOut struct {
		VaultFile *worker.VaultEncryptedFile `json:"vaultFile"`
	}
	_ = json.NewDecoder(upResp.Body).Decode(&upOut)
	_ = upResp.Body.Close()
	if upOut.VaultFile == nil || upOut.VaultFile.ID == "" {
		t.Fatal("missing vaultFile in upload response")
	}

	// Decrypt vault metadata and verify mediaKind=comic & pageCount=2
	encMeta, _ := base64.StdEncoding.DecodeString(upOut.VaultFile.MetaEncB64)
	plainMeta, err := vaultcrypto.DecryptBytesGCM(encMeta, vaultKey)
	if err != nil {
		t.Fatalf("decrypt vault comic meta: %v", err)
	}
	var meta struct {
		Title     string `json:"title"`
		MediaKind string `json:"mediaKind"`
		PageCount int    `json:"pageCount"`
	}
	_ = json.Unmarshal(plainMeta, &meta)
	if meta.MediaKind != "comic" || meta.PageCount != 2 || meta.Title != "私密Canvas上传" {
		t.Fatalf("unexpected vault comic metadata: %+v", meta)
	}

	// Verify HTTP Range on vault stream works for random-access encrypted CBZ reading
	rangeReq, _ := http.NewRequest(http.MethodGet, srv.URL+"/api/v1/vault/files/"+upOut.VaultFile.ID+"/stream", nil)
	rangeReq.Header.Set("Authorization", "Bearer secret-tok")
	rangeReq.Header.Set("Range", "bytes=0-31")
	rangeResp, err := http.DefaultClient.Do(rangeReq)
	if err != nil || rangeResp.StatusCode != http.StatusPartialContent {
		t.Fatalf("expected 206 Partial Content on vault comic stream, got err=%v status=%v", err, rangeResp.StatusCode)
	}
	hdrBytes, _ := io.ReadAll(rangeResp.Body)
	_ = rangeResp.Body.Close()
	if len(hdrBytes) != 32 || !bytes.Equal(hdrBytes[:8], vaultcrypto.Magic) {
		t.Fatalf("invalid NDVLT001 header from Range request")
	}
}
