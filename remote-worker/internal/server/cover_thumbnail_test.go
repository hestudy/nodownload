package server

import (
	"bytes"
	"encoding/base64"
	"encoding/json"
	"image"
	"image/color"
	"image/jpeg"
	"image/png"
	"io"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"github.com/nodownload/remote-worker/internal/comic"
	"github.com/nodownload/remote-worker/internal/vaultcrypto"
	"github.com/nodownload/remote-worker/internal/worker"
)

func makeSolidJpeg(t *testing.T, c color.RGBA, w, h int) []byte {
	t.Helper()
	img := image.NewRGBA(image.Rect(0, 0, w, h))
	for y := 0; y < h; y++ {
		for x := 0; x < w; x++ {
			img.SetRGBA(x, y, c)
		}
	}
	var buf bytes.Buffer
	if err := jpeg.Encode(&buf, img, &jpeg.Options{Quality: 90}); err != nil {
		t.Fatal(err)
	}
	return buf.Bytes()
}

func makeSolidPng(t *testing.T, c color.RGBA, w, h int) []byte {
	t.Helper()
	img := image.NewRGBA(image.Rect(0, 0, w, h))
	for y := 0; y < h; y++ {
		for x := 0; x < w; x++ {
			img.SetRGBA(x, y, c)
		}
	}
	var buf bytes.Buffer
	if err := png.Encode(&buf, img); err != nil {
		t.Fatal(err)
	}
	return buf.Bytes()
}

func TestLargeWebPCoverPreservedInPrivateVault(t *testing.T) {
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

	srv := httptest.NewServer(New(mgr, "tok-webp"))
	defer srv.Close()

	// Build a 400 KiB synthetic WebP image (> old 256 KiB limit)
	webpBytes := make([]byte, 400*1024)
	copy(webpBytes[0:4], "RIFF")
	copy(webpBytes[8:12], "WEBP")
	copy(webpBytes[12:16], "VP8 ")
	for i := 16; i < len(webpBytes); i++ {
		webpBytes[i] = byte((i * 17) & 0xFF)
	}

	tmpDir := t.TempDir()
	imgPath := filepath.Join(tmpDir, "0001.webp")
	if err := os.WriteFile(imgPath, webpBytes, 0o644); err != nil {
		t.Fatal(err)
	}
	cbzPath := filepath.Join(tmpDir, "webp_comic.cbz")
	if err := comic.PackToCbz([]string{imgPath}, cbzPath, "WebP私密漫画", nil); err != nil {
		t.Fatal(err)
	}
	cbzRaw, _ := os.ReadFile(cbzPath)

	vaultKey := bytes.Repeat([]byte{0x33}, 32)
	req, _ := http.NewRequest(http.MethodPost, srv.URL+"/api/v1/comics/upload", bytes.NewReader(cbzRaw))
	req.Header.Set("Authorization", "Bearer tok-webp")
	req.Header.Set("X-Comic-Title", url.PathEscape("WebP私密漫画"))
	req.Header.Set("X-Comic-Private", "true")
	req.Header.Set("X-Vault-Key-B64", base64.StdEncoding.EncodeToString(vaultKey))
	resp, err := http.DefaultClient.Do(req)
	if err != nil || resp.StatusCode != http.StatusCreated {
		t.Fatalf("private webp comic upload failed: err=%v status=%v", err, resp.StatusCode)
	}
	var out struct {
		VaultFile *worker.VaultEncryptedFile `json:"vaultFile"`
	}
	_ = json.NewDecoder(resp.Body).Decode(&out)
	_ = resp.Body.Close()
	if out.VaultFile == nil || !out.VaultFile.HasThumbnail {
		t.Fatalf("expected large WebP private comic to have HasThumbnail=true, got %+v", out.VaultFile)
	}

	// Fetch encrypted thumbnail and decrypt to confirm exact WebP payload
	tReq, _ := http.NewRequest(http.MethodGet, srv.URL+"/api/v1/vault/files/"+out.VaultFile.ID+"/thumb", nil)
	tReq.Header.Set("Authorization", "Bearer tok-webp")
	tResp, err := http.DefaultClient.Do(tReq)
	if err != nil || tResp.StatusCode != http.StatusOK {
		t.Fatalf("get vault webp thumb failed: err=%v status=%v", err, tResp.StatusCode)
	}
	encThumb, _ := io.ReadAll(tResp.Body)
	_ = tResp.Body.Close()

	plainThumb, err := vaultcrypto.DecryptBytesGCM(encThumb, vaultKey)
	if err != nil {
		t.Fatalf("decrypt webp thumb failed: %v", err)
	}
	if !bytes.Equal(plainThumb, webpBytes) {
		t.Fatalf("decrypted WebP thumbnail mismatch: got %d bytes want %d bytes", len(plainThumb), len(webpBytes))
	}
}

func TestPublicThumbnailOnDemandUploadAndImportPreservation(t *testing.T) {
	outDir := filepath.Join(t.TempDir(), "output")
	workDir := filepath.Join(t.TempDir(), "work")
	mgr, err := worker.NewManager(worker.Config{
		OutputDir:  outDir,
		WorkDir:    workDir,
		FFmpegPath: "/nonexistent/ffmpeg-disabled",
	})
	if err != nil {
		t.Fatal(err)
	}
	defer mgr.Close()

	srv := httptest.NewServer(New(mgr, "tok-thumb"))
	defer srv.Close()

	// 1. Video file on ffmpeg-less router: GET /thumb returns 404 until client backfills via PUT /thumb
	if err := os.WriteFile(filepath.Join(outDir, "sample_video.mp4"), bytes.Repeat([]byte{0x00, 0x00, 0x00, 0x18}, 64), 0o644); err != nil {
		t.Fatal(err)
	}
	files := mgr.RefreshLibrary()
	if len(files) != 1 {
		t.Fatalf("expected 1 file, got %d", len(files))
	}
	vidID := files[0].ID
	if files[0].HasThumbnail {
		t.Fatal("expected video without ffmpeg to start with HasThumbnail=false")
	}

	gReq, _ := http.NewRequest(http.MethodGet, srv.URL+"/api/v1/files/"+vidID+"/thumb", nil)
	gReq.Header.Set("Authorization", "Bearer tok-thumb")
	gResp, _ := http.DefaultClient.Do(gReq)
	if gResp.StatusCode != http.StatusNotFound {
		t.Fatalf("expected 404 before backfill, got %d", gResp.StatusCode)
	}
	_ = gResp.Body.Close()

	// Reject non-image payload
	badPut, _ := http.NewRequest(http.MethodPut, srv.URL+"/api/v1/files/"+vidID+"/thumb", strings.NewReader("not-an-image"))
	badPut.Header.Set("Authorization", "Bearer tok-thumb")
	badResp, _ := http.DefaultClient.Do(badPut)
	if badResp.StatusCode != http.StatusBadRequest {
		t.Fatalf("expected 400 for non-image thumb, got %d", badResp.StatusCode)
	}
	_ = badResp.Body.Close()

	// Upload client-extracted JPEG video poster
	vidPoster := makeSolidJpeg(t, color.RGBA{R: 20, G: 180, B: 220, A: 255}, 320, 180)
	putReq, _ := http.NewRequest(http.MethodPut, srv.URL+"/api/v1/files/"+vidID+"/thumb", bytes.NewReader(vidPoster))
	putReq.Header.Set("Authorization", "Bearer tok-thumb")
	putResp, err := http.DefaultClient.Do(putReq)
	if err != nil || putResp.StatusCode != http.StatusOK {
		t.Fatalf("PUT public video thumb failed: err=%v status=%v", err, putResp.StatusCode)
	}
	_ = putResp.Body.Close()

	if !mgr.GetFile(vidID).HasThumbnail {
		t.Fatal("expected HasThumbnail=true after PUT /thumb")
	}
	gReq2, _ := http.NewRequest(http.MethodGet, srv.URL+"/api/v1/files/"+vidID+"/thumb", nil)
	gReq2.Header.Set("Authorization", "Bearer tok-thumb")
	gResp2, err := http.DefaultClient.Do(gReq2)
	if err != nil || gResp2.StatusCode != http.StatusOK {
		t.Fatalf("GET video thumb after PUT failed: err=%v status=%v", err, gResp2.StatusCode)
	}
	gotVidThumb, _ := io.ReadAll(gResp2.Body)
	_ = gResp2.Body.Close()
	if !comic.IsValidImageHeader(gotVidThumb) {
		t.Fatal("returned video thumb is not a valid image")
	}

	// 2. Public comic: delete cached thumb to simulate legacy entry -> GET /thumb lazily extracts page 0
	redPage := makeSolidJpeg(t, color.RGBA{R: 230, G: 30, B: 30, A: 255}, 240, 320)
	greenCustom := makeSolidPng(t, color.RGBA{R: 20, G: 210, B: 60, A: 255}, 240, 320)
	tmpDir := t.TempDir()
	p0Path := filepath.Join(tmpDir, "0001.jpg")
	_ = os.WriteFile(p0Path, redPage, 0o644)
	comicCbz := filepath.Join(outDir, "legacy_manga.cbz")
	if err := comic.PackToCbz([]string{p0Path}, comicCbz, "存量漫画", nil); err != nil {
		t.Fatal(err)
	}
	mgr.RefreshLibrary()
	var comicID string
	for _, f := range mgr.ListFiles() {
		if f.MediaKind == "comic" {
			comicID = f.ID
		}
	}
	if comicID == "" {
		t.Fatal("comic not found after RefreshLibrary")
	}
	// Remove pre-generated thumbnail to test on-demand GET /thumb healing
	_ = os.Remove(mgr.ThumbnailPath(comicID))
	cThumbReq, _ := http.NewRequest(http.MethodGet, srv.URL+"/api/v1/files/"+comicID+"/thumb", nil)
	cThumbReq.Header.Set("Authorization", "Bearer tok-thumb")
	cThumbResp, err := http.DefaultClient.Do(cThumbReq)
	if err != nil || cThumbResp.StatusCode != http.StatusOK {
		t.Fatalf("expected on-demand comic /thumb 200, got err=%v status=%v", err, cThumbResp.StatusCode)
	}
	etagBefore := cThumbResp.Header.Get("ETag")
	_ = cThumbResp.Body.Close()
	if etagBefore == "" {
		t.Fatal("expected non-empty ETag on comic /thumb")
	}

	// 3. Replace public comic cover with custom green image via PUT /thumb, then import to Private Vault
	putComicThumb, _ := http.NewRequest(http.MethodPut, srv.URL+"/api/v1/files/"+comicID+"/thumb", bytes.NewReader(greenCustom))
	putComicThumb.Header.Set("Authorization", "Bearer tok-thumb")
	putComicResp, err := http.DefaultClient.Do(putComicThumb)
	if err != nil || putComicResp.StatusCode != http.StatusOK {
		t.Fatalf("PUT custom comic cover failed: err=%v status=%v", err, putComicResp.StatusCode)
	}
	_ = putComicResp.Body.Close()

	// Import public comic to private vault -> custom green cover must be preserved encrypted in .tenc
	vaultKey := bytes.Repeat([]byte{0x91}, 32)
	importBody, _ := json.Marshal(worker.VaultImportRequest{
		VaultKeyB64: base64.StdEncoding.EncodeToString(vaultKey),
	})
	impReq, _ := http.NewRequest(http.MethodPost, srv.URL+"/api/v1/vault/import/"+comicID, bytes.NewReader(importBody))
	impReq.Header.Set("Authorization", "Bearer tok-thumb")
	impResp, err := http.DefaultClient.Do(impReq)
	if err != nil || impResp.StatusCode != http.StatusOK {
		t.Fatalf("import public comic to vault failed: err=%v status=%v", err, impResp.StatusCode)
	}
	var vf worker.VaultEncryptedFile
	_ = json.NewDecoder(impResp.Body).Decode(&vf)
	_ = impResp.Body.Close()
	if !vf.HasThumbnail {
		t.Fatal("expected imported vault comic to preserve HasThumbnail=true")
	}

	// Verify decrypted vault thumbnail is predominantly GREEN (not red page 0)
	vtReq, _ := http.NewRequest(http.MethodGet, srv.URL+"/api/v1/vault/files/"+vf.ID+"/thumb", nil)
	vtReq.Header.Set("Authorization", "Bearer tok-thumb")
	vtResp, err := http.DefaultClient.Do(vtReq)
	if err != nil || vtResp.StatusCode != http.StatusOK {
		t.Fatalf("get imported vault comic thumb failed: err=%v status=%v", err, vtResp.StatusCode)
	}
	encThumb, _ := io.ReadAll(vtResp.Body)
	_ = vtResp.Body.Close()
	plainThumb, err := vaultcrypto.DecryptBytesGCM(encThumb, vaultKey)
	if err != nil {
		t.Fatalf("decrypt imported vault thumb failed: %v", err)
	}
	decodedImg, _, err := image.Decode(bytes.NewReader(plainThumb))
	if err != nil {
		t.Fatalf("decode imported vault thumb failed: %v", err)
	}
	r, g, b, _ := decodedImg.At(decodedImg.Bounds().Dx()/2, decodedImg.Bounds().Dy()/2).RGBA()
	if g <= r || g <= b {
		t.Fatalf("expected preserved custom GREEN cover in vault, got RGBA=(%d,%d,%d)", r>>8, g>>8, b>>8)
	}
}

func TestVaultThumbnailUploadAndWebUICoverMarkup(t *testing.T) {
	outDir := filepath.Join(t.TempDir(), "output")
	workDir := filepath.Join(t.TempDir(), "work")
	mgr, err := worker.NewManager(worker.Config{
		OutputDir:  outDir,
		WorkDir:    workDir,
		FFmpegPath: "/nonexistent/ffmpeg-disabled",
	})
	if err != nil {
		t.Fatal(err)
	}
	defer mgr.Close()

	srv := httptest.NewServer(New(mgr, "tok-vput"))
	defer srv.Close()

	// 1. Encrypt a synthetic MP4 to vault without ffmpeg -> starts with HasThumbnail=false
	vaultKey := bytes.Repeat([]byte{0x44}, 32)
	plainMp4 := filepath.Join(t.TempDir(), "clip.mp4")
	if err := os.WriteFile(plainMp4, bytes.Repeat([]byte{0xAA}, 2048), 0o644); err != nil {
		t.Fatal(err)
	}
	vf, err := mgr.EncryptMp4ToVault(plainMp4, "无FFmpeg私密视频", vaultKey)
	if err != nil {
		t.Fatal(err)
	}
	if vf.HasThumbnail {
		t.Fatal("expected HasThumbnail=false when ffmpeg is unavailable")
	}

	// Reject too-short ciphertext
	shortReq, _ := http.NewRequest(http.MethodPut, srv.URL+"/api/v1/vault/files/"+vf.ID+"/thumb", bytes.NewReader([]byte{1, 2, 3}))
	shortReq.Header.Set("Authorization", "Bearer tok-vput")
	shortResp, _ := http.DefaultClient.Do(shortReq)
	if shortResp.StatusCode != http.StatusBadRequest {
		t.Fatalf("expected 400 on short vault thumb, got %d", shortResp.StatusCode)
	}
	_ = shortResp.Body.Close()

	// Reject nonexistent vault id
	missReq, _ := http.NewRequest(http.MethodPut, srv.URL+"/api/v1/vault/files/abcdef0123456789/thumb", bytes.NewReader(bytes.Repeat([]byte{9}, 64)))
	missReq.Header.Set("Authorization", "Bearer tok-vput")
	missResp, _ := http.DefaultClient.Do(missReq)
	if missResp.StatusCode != http.StatusNotFound {
		t.Fatalf("expected 404 on missing vault id, got %d", missResp.StatusCode)
	}
	_ = missResp.Body.Close()

	// Upload client-encrypted .tenc via PUT /api/v1/vault/files/{id}/thumb
	bluePoster := makeSolidJpeg(t, color.RGBA{R: 30, G: 80, B: 230, A: 255}, 320, 180)
	encBlue, err := vaultcrypto.EncryptBytesGCM(bluePoster, vaultKey)
	if err != nil {
		t.Fatal(err)
	}
	putReq, _ := http.NewRequest(http.MethodPut, srv.URL+"/api/v1/vault/files/"+vf.ID+"/thumb", bytes.NewReader(encBlue))
	putReq.Header.Set("Authorization", "Bearer tok-vput")
	putResp, err := http.DefaultClient.Do(putReq)
	if err != nil || putResp.StatusCode != http.StatusOK {
		t.Fatalf("PUT vault thumb failed: err=%v status=%v", err, putResp.StatusCode)
	}
	_ = putResp.Body.Close()

	// Confirm listVaultFiles reports hasThumbnail=true and GET returns exact ciphertext
	listReq, _ := http.NewRequest(http.MethodGet, srv.URL+"/api/v1/vault/files", nil)
	listReq.Header.Set("Authorization", "Bearer tok-vput")
	listResp, err := http.DefaultClient.Do(listReq)
	if err != nil || listResp.StatusCode != http.StatusOK {
		t.Fatalf("list vault files failed: err=%v", err)
	}
	var listOut struct {
		Files []worker.VaultEncryptedFile `json:"files"`
	}
	_ = json.NewDecoder(listResp.Body).Decode(&listOut)
	_ = listResp.Body.Close()
	if len(listOut.Files) != 1 || !listOut.Files[0].HasThumbnail {
		t.Fatalf("expected vault file with hasThumbnail=true, got %+v", listOut.Files)
	}

	getReq, _ := http.NewRequest(http.MethodGet, srv.URL+"/api/v1/vault/files/"+vf.ID+"/thumb", nil)
	getReq.Header.Set("Authorization", "Bearer tok-vput")
	getResp, err := http.DefaultClient.Do(getReq)
	if err != nil || getResp.StatusCode != http.StatusOK {
		t.Fatalf("get vault thumb failed: err=%v", err)
	}
	gotEnc, _ := io.ReadAll(getResp.Body)
	_ = getResp.Body.Close()
	if !bytes.Equal(gotEnc, encBlue) {
		t.Fatal("vault thumbnail ciphertext mismatch")
	}

	// 2. Verify WebUI HTML includes thumbnail rendering & CBZ support
	uiResp, err := http.Get(srv.URL + "/")
	if err != nil || uiResp.StatusCode != http.StatusOK {
		t.Fatalf("GET / failed: err=%v", err)
	}
	uiHTML, _ := io.ReadAll(uiResp.Body)
	_ = uiResp.Body.Close()
	htmlStr := string(uiHTML)
	if !strings.Contains(htmlStr, "/thumb") || !strings.Contains(htmlStr, "file-cover") {
		t.Fatal("expected WebUI HTML to render file-cover /thumb images")
	}
}
