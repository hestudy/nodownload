package server

import (
	"bytes"
	"encoding/base64"
	"encoding/json"
	"image"
	"image/color"
	"image/png"
	"io"
	"math/rand"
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

func TestVaultDirectEncryptedUploadThumbnailAndComicSmoothMode(t *testing.T) {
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

	srv := httptest.NewServer(New(mgr, "tok-vault"))
	defer srv.Close()

	// 1. Create a realistic large PNG CBZ and upload to public library, then verify ETag 304 & ?maxWidth=600 smooth mode
	rng := rand.New(rand.NewSource(99))
	bigImg := image.NewRGBA(image.Rect(0, 0, 1200, 900))
	for y := 0; y < 900; y++ {
		for x := 0; x < 1200; x++ {
			baseR := (x * 255) / 1200
			baseG := (y * 255) / 900
			noise := rng.Intn(28)
			bigImg.SetRGBA(x, y, color.RGBA{
				R: uint8((baseR + noise) & 0xFF),
				G: uint8((baseG + noise) & 0xFF),
				B: uint8(((baseR + baseG)/2 + rng.Intn(28)) & 0xFF),
				A: 255,
			})
		}
	}
	var pngBuf bytes.Buffer
	if err := png.Encode(&pngBuf, bigImg); err != nil {
		t.Fatal(err)
	}
	tmpDir := t.TempDir()
	pngPath := filepath.Join(tmpDir, "0.png")
	if err := os.WriteFile(pngPath, pngBuf.Bytes(), 0o644); err != nil {
		t.Fatal(err)
	}
	pubCbzPath := filepath.Join(tmpDir, "big.cbz")
	if err := comic.PackToCbz([]string{pngPath}, pubCbzPath, "高清漫画", nil); err != nil {
		t.Fatal(err)
	}
	pubCbzBytes, _ := os.ReadFile(pubCbzPath)

	pubUpReq, _ := http.NewRequest(http.MethodPost, srv.URL+"/api/v1/comics/upload", bytes.NewReader(pubCbzBytes))
	pubUpReq.Header.Set("Authorization", "Bearer tok-vault")
	pubUpReq.Header.Set("X-Comic-Title", url.PathEscape("高清漫画"))
	pubUpResp, err := http.DefaultClient.Do(pubUpReq)
	if err != nil || pubUpResp.StatusCode != http.StatusCreated {
		t.Fatalf("public comic upload failed: err=%v status=%v", err, pubUpResp.StatusCode)
	}
	var pubOut struct {
		File *worker.RemoteFile `json:"file"`
	}
	_ = json.NewDecoder(pubUpResp.Body).Decode(&pubOut)
	_ = pubUpResp.Body.Close()

	// Original streaming fetch returns ETag + exact PNG bytes
	p0Req, _ := http.NewRequest(http.MethodGet, srv.URL+"/api/v1/files/"+pubOut.File.ID+"/pages/0", nil)
	p0Req.Header.Set("Authorization", "Bearer tok-vault")
	p0Resp, err := http.DefaultClient.Do(p0Req)
	if err != nil || p0Resp.StatusCode != http.StatusOK {
		t.Fatalf("get page 0 failed: err=%v", err)
	}
	etag := p0Resp.Header.Get("ETag")
	origData, _ := io.ReadAll(p0Resp.Body)
	_ = p0Resp.Body.Close()
	if etag == "" || !bytes.Equal(origData, pngBuf.Bytes()) {
		t.Fatalf("expected exact original PNG with ETag, got etag=%q len=%d", etag, len(origData))
	}

	// Conditional GET with If-None-Match returns 304 Not Modified
	p0CondReq, _ := http.NewRequest(http.MethodGet, srv.URL+"/api/v1/files/"+pubOut.File.ID+"/pages/0", nil)
	p0CondReq.Header.Set("Authorization", "Bearer tok-vault")
	p0CondReq.Header.Set("If-None-Match", etag)
	p0CondResp, err := http.DefaultClient.Do(p0CondReq)
	if err != nil || p0CondResp.StatusCode != http.StatusNotModified {
		t.Fatalf("expected 304 Not Modified on ETag match, got err=%v status=%v", err, p0CondResp.StatusCode)
	}
	_ = p0CondResp.Body.Close()

	// Smooth mode (?maxWidth=600&q=80) returns smaller JPEG
	smoothReq, _ := http.NewRequest(http.MethodGet, srv.URL+"/api/v1/files/"+pubOut.File.ID+"/pages/0?maxWidth=600&q=80", nil)
	smoothReq.Header.Set("Authorization", "Bearer tok-vault")
	smoothResp, err := http.DefaultClient.Do(smoothReq)
	if err != nil || smoothResp.StatusCode != http.StatusOK {
		t.Fatalf("smooth page request failed: err=%v status=%v", err, smoothResp.StatusCode)
	}
	smoothData, _ := io.ReadAll(smoothResp.Body)
	_ = smoothResp.Body.Close()
	if smoothResp.Header.Get("Content-Type") != "image/jpeg" || len(smoothData) >= len(origData) {
		t.Fatalf("expected smaller image/jpeg in smooth mode, got ct=%s len=%d vs orig=%d",
			smoothResp.Header.Get("Content-Type"), len(smoothData), len(origData))
	}

	// 2. End-to-end zero-plaintext direct vault upload (/api/v1/vault/upload) with encrypted thumbnail
	vaultKey := bytes.Repeat([]byte{0x7C}, 32)
	encBlobPath := filepath.Join(tmpDir, "client_encrypted.enc")
	if _, err := vaultcrypto.EncryptFileToVault(pubCbzPath, encBlobPath, vaultKey); err != nil {
		t.Fatal(err)
	}
	encBlobBytes, _ := os.ReadFile(encBlobPath)
	metaJSON, _ := json.Marshal(map[string]any{
		"title":           "零明文直传漫画",
		"mediaKind":       "comic",
		"pageCount":       1,
		"sizeBytes":       len(pubCbzBytes),
		"resolutionLabel": "1P CBZ",
		"addedAt":         time.Now().UnixMilli(),
	})
	metaEnc, err := vaultcrypto.EncryptBytesGCM(metaJSON, vaultKey)
	if err != nil {
		t.Fatal(err)
	}
	plainThumb := comic.MakeCoverThumbnail(pngBuf.Bytes(), 320, 480, 80)
	thumbEnc, err := vaultcrypto.EncryptBytesGCM(plainThumb, vaultKey)
	if err != nil {
		t.Fatal(err)
	}

	directReq, _ := http.NewRequest(http.MethodPost, srv.URL+"/api/v1/vault/upload", bytes.NewReader(encBlobBytes))
	directReq.Header.Set("Authorization", "Bearer tok-vault")
	directReq.Header.Set("X-Vault-Meta-Enc-B64", base64.StdEncoding.EncodeToString(metaEnc))
	directReq.Header.Set("X-Vault-Thumb-Enc-B64", base64.StdEncoding.EncodeToString(thumbEnc))
	directResp, err := http.DefaultClient.Do(directReq)
	if err != nil || directResp.StatusCode != http.StatusCreated {
		body, _ := io.ReadAll(directResp.Body)
		t.Fatalf("direct vault upload failed: err=%v status=%v body=%s", err, directResp.StatusCode, string(body))
	}
	var directOut struct {
		VaultFile *worker.VaultEncryptedFile `json:"vaultFile"`
	}
	_ = json.NewDecoder(directResp.Body).Decode(&directOut)
	_ = directResp.Body.Close()
	if directOut.VaultFile == nil || !directOut.VaultFile.HasThumbnail {
		t.Fatalf("expected vaultFile with hasThumbnail=true, got %+v", directOut.VaultFile)
	}

	// Verify GET /api/v1/vault/files/{id}/thumb returns the exact encrypted thumbnail bytes
	thumbReq, _ := http.NewRequest(http.MethodGet, srv.URL+"/api/v1/vault/files/"+directOut.VaultFile.ID+"/thumb", nil)
	thumbReq.Header.Set("Authorization", "Bearer tok-vault")
	thumbResp, err := http.DefaultClient.Do(thumbReq)
	if err != nil || thumbResp.StatusCode != http.StatusOK {
		t.Fatalf("vault thumb fetch failed: err=%v status=%v", err, thumbResp.StatusCode)
	}
	gotThumbEnc, _ := io.ReadAll(thumbResp.Body)
	_ = thumbResp.Body.Close()
	if !bytes.Equal(gotThumbEnc, thumbEnc) {
		t.Fatal("encrypted vault thumbnail mismatch")
	}

	// Verify truncated direct upload is rejected with 400
	badReq, _ := http.NewRequest(http.MethodPost, srv.URL+"/api/v1/vault/upload", bytes.NewReader(encBlobBytes[:len(encBlobBytes)-10]))
	badReq.Header.Set("Authorization", "Bearer tok-vault")
	badReq.Header.Set("X-Vault-Meta-Enc-B64", base64.StdEncoding.EncodeToString(metaEnc))
	badResp, err := http.DefaultClient.Do(badReq)
	if err != nil || badResp.StatusCode != http.StatusBadRequest {
		t.Fatalf("expected 400 on truncated encrypted upload, got err=%v status=%v", err, badResp.StatusCode)
	}
	_ = badResp.Body.Close()

	// Delete removes blob, metadata, and thumbnail cleanly
	delReq, _ := http.NewRequest(http.MethodDelete, srv.URL+"/api/v1/vault/files/"+directOut.VaultFile.ID, nil)
	delReq.Header.Set("Authorization", "Bearer tok-vault")
	delResp, err := http.DefaultClient.Do(delReq)
	if err != nil || delResp.StatusCode != http.StatusOK {
		t.Fatalf("delete vault file failed: err=%v status=%v", err, delResp.StatusCode)
	}
	_ = delResp.Body.Close()

	thumbGoneReq, _ := http.NewRequest(http.MethodGet, srv.URL+"/api/v1/vault/files/"+directOut.VaultFile.ID+"/thumb", nil)
	thumbGoneReq.Header.Set("Authorization", "Bearer tok-vault")
	thumbGoneResp, _ := http.DefaultClient.Do(thumbGoneReq)
	if thumbGoneResp.StatusCode != http.StatusNotFound {
		t.Fatalf("expected 404 for deleted vault thumb, got %d", thumbGoneResp.StatusCode)
	}
	_ = thumbGoneResp.Body.Close()
}
