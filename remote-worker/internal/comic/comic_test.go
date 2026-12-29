package comic

import (
	"archive/zip"
	"bytes"
	"context"
	"image"
	"image/color"
	"image/png"
	"io"
	"math/rand"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/nodownload/remote-worker/internal/m3u8"
)

func fakeJPEG(tag byte) []byte {
	hdr := []byte{0xFF, 0xD8, 0xFF, 0xE0}
	body := make([]byte, 256)
	for i := range body {
		body[i] = byte(i) ^ (tag * 19)
	}
	return append(hdr, body...)
}

func fakePNG(tag byte) []byte {
	hdr := []byte{0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A}
	body := make([]byte, 256)
	for i := range body {
		body[i] = byte(i) ^ (tag * 31)
	}
	return append(hdr, body...)
}

func TestWebtoonDownloadCheckpointAndCbzRead(t *testing.T) {
	pages := [][]byte{fakeJPEG(1), fakePNG(2), fakeJPEG(3)}
	var page0Hits int32

	ts := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if !strings.Contains(r.Header.Get("Cookie"), "auth=ok") || !strings.Contains(r.Header.Get("Referer"), "/ch/1") {
			w.WriteHeader(http.StatusForbidden)
			return
		}
		idx, _ := strconv.Atoi(strings.TrimSuffix(filepath.Base(r.URL.Path), ".bin"))
		if idx == 0 {
			atomic.AddInt32(&page0Hits, 1)
		}
		if idx == 1 {
			w.Header().Set("Content-Type", "image/png")
		} else {
			w.Header().Set("Content-Type", "image/jpeg")
		}
		_, _ = w.Write(pages[idx])
	}))
	defer ts.Close()

	workDir := t.TempDir()
	pagesDir := filepath.Join(workDir, "pages")
	if err := os.MkdirAll(pagesDir, 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(pagesDir, "00000.jpg"), pages[0], 0o644); err != nil {
		t.Fatal(err)
	}

	outCbz := filepath.Join(t.TempDir(), "webtoon.cbz")
	dl := NewDownloader(ts.Client(), 3)
	res, err := dl.Download(
		context.Background(),
		"远端条漫测试",
		&Spec{
			Mode:      ModeWebtoon,
			PageURL:   ts.URL + "/ch/1",
			ImageURLs: []string{ts.URL + "/0.bin", ts.URL + "/1.bin", ts.URL + "/2.bin"},
		},
		map[string]string{"Cookie": "auth=ok", "Referer": ts.URL + "/ch/1"},
		workDir,
		outCbz,
		nil,
		nil,
	)
	if err != nil {
		t.Fatalf("download failed: %v", err)
	}
	if atomic.LoadInt32(&page0Hits) != 0 {
		t.Fatalf("expected checkpoint skip on page 0, got %d hits", page0Hits)
	}
	if res.PageCount != 3 {
		t.Fatalf("expected 3 pages, got %d", res.PageCount)
	}

	summary, err := InspectCbz(outCbz, true)
	if err != nil {
		t.Fatal(err)
	}
	if summary.PageCount != 3 || !bytes.Equal(summary.CoverBytes, pages[0]) {
		t.Fatalf("unexpected CBZ summary: count=%d", summary.PageCount)
	}
	for i, want := range pages {
		got, _, err := ReadCbzPage(outCbz, i)
		if err != nil {
			t.Fatalf("read page %d: %v", i, err)
		}
		if !bytes.Equal(got, want) {
			t.Fatalf("page %d mismatch", i)
		}
	}
}

func TestGalleryIndexPaginationAndNlReloadFallback(t *testing.T) {
	imgs := [][]byte{fakeJPEG(10), fakeJPEG(11), fakeJPEG(12), fakeJPEG(13)}
	var reloadHits int32
	var ts *httptest.Server

	ts = httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch {
		case r.URL.Path == "/g/10/tok/":
			w.Header().Set("Content-Type", "text/html")
			if r.URL.Query().Get("p") == "1" {
				_, _ = w.Write([]byte(`<div id="gdt"><a href="` + ts.URL + `/s/h3/10-3"><img src="t3.jpg"></a><a href="` + ts.URL + `/s/h4/10-4"><img src="t4.jpg"></a></div>`))
			} else {
				_, _ = w.Write([]byte(`<table class="ptt"><tr><td><a href="` + ts.URL + `/g/10/tok/?p=1">2</a></td></tr></table><div id="gdt"><a href="` + ts.URL + `/s/h1/10-1"><img src="t1.jpg"></a><a href="` + ts.URL + `/s/h2/10-2"><img src="t2.jpg"></a></div>`))
			}
		case strings.HasPrefix(r.URL.Path, "/s/"):
			num, _ := strconv.Atoi(r.URL.Path[strings.LastIndex(r.URL.Path, "-")+1:])
			isReload := r.URL.Query().Get("nl") == "node2"
			if isReload {
				atomic.AddInt32(&reloadHits, 1)
			}
			imgHref := ts.URL + "/good/" + strconv.Itoa(num) + ".jpg"
			if num == 2 && !isReload {
				imgHref = ts.URL + "/bad/2.jpg"
			}
			w.Header().Set("Content-Type", "text/html")
			_, _ = w.Write([]byte(`<a id="next" href="` + ts.URL + `/s/h/10-` + strconv.Itoa(num+1) + `"><img id="img" src="` + imgHref + `"></a><a onclick="return nl('node2')">Reload</a>`))
		case strings.HasPrefix(r.URL.Path, "/bad/"):
			w.WriteHeader(http.StatusInternalServerError)
		case strings.HasPrefix(r.URL.Path, "/good/"):
			num, _ := strconv.Atoi(strings.TrimSuffix(filepath.Base(r.URL.Path), ".jpg"))
			w.Header().Set("Content-Type", "image/jpeg")
			_, _ = w.Write(imgs[num-1])
		default:
			w.WriteHeader(http.StatusNotFound)
		}
	}))
	defer ts.Close()

	outCbz := filepath.Join(t.TempDir(), "eh.cbz")
	dl := NewDownloader(ts.Client(), 2)
	res, err := dl.Download(
		context.Background(),
		"E-Gallery Test",
		&Spec{
			Mode:           ModeGalleryIndex,
			PageURL:        ts.URL + "/g/10/tok/",
			ViewerURLs:     []string{ts.URL + "/s/h1/10-1", ts.URL + "/s/h2/10-2"},
			PaginationURLs: []string{ts.URL + "/g/10/tok/?p=1"},
			MaxPages:       10,
			RequestDelayMs: 5,
		},
		map[string]string{"Cookie": "ipb_member_id=1"},
		t.TempDir(),
		outCbz,
		nil,
		nil,
	)
	if err != nil {
		t.Fatalf("gallery download failed: %v", err)
	}
	if atomic.LoadInt32(&reloadHits) != 1 {
		t.Fatalf("expected 1 nl reload hit, got %d", reloadHits)
	}
	if res.PageCount != 4 {
		t.Fatalf("expected 4 pages, got %d", res.PageCount)
	}
	for i, want := range imgs {
		got, _, err := ReadCbzPage(outCbz, i)
		if err != nil || !bytes.Equal(got, want) {
			t.Fatalf("page %d mismatch err=%v", i, err)
		}
	}
}

func TestBuildRequestSanitizesNavigationHeadersAndCrossSiteCookies(t *testing.T) {
	headers := map[string]string{
		"Cookie":                    "ipb_member_id=1",
		"Referer":                   "https://e-hentai.org/s/abc/1-1",
		"Origin":                    "https://e-hentai.org",
		"Sec-Fetch-Dest":            "document",
		"Sec-Fetch-Mode":            "navigate",
		"Sec-Fetch-Site":            "none",
		"TE":                        "trailers",
		"If-None-Match":             `"etag-1"`,
		"Accept":                    "text/html,application/xhtml+xml",
		":authority":                "e-hentai.org",
		"User-Agent":                "CustomUA/1.0",
		"Upgrade-Insecure-Requests": "1",
	}

	// Cross-origin H@H image host: must NOT receive page Cookie, Origin, Sec-Fetch-*, TE, or HTML Accept
	imgReq, err := buildRequest(
		context.Background(),
		"https://198.51.100.10:12345/h/abc/01.jpg",
		"https://e-hentai.org/g/123/tok/",
		headers,
		true,
	)
	if err != nil {
		t.Fatal(err)
	}
	if got := imgReq.Header.Get("Cookie"); got != "" {
		t.Fatalf("expected cross-origin cookie to be stripped, got %q", got)
	}
	for _, forbidden := range []string{"Origin", "Sec-Fetch-Dest", "Sec-Fetch-Mode", "Sec-Fetch-Site", "TE", "If-None-Match"} {
		if got := imgReq.Header.Get(forbidden); got != "" {
			t.Fatalf("expected %s to be stripped, got %q", forbidden, got)
		}
	}
	if !strings.Contains(imgReq.Header.Get("Accept"), "image/") {
		t.Fatalf("expected image Accept header, got %q", imgReq.Header.Get("Accept"))
	}
	if imgReq.Header.Get("Referer") != "https://e-hentai.org/s/abc/1-1" {
		t.Fatalf("expected Referer preserved, got %q", imgReq.Header.Get("Referer"))
	}

	// Same-site subdomain CDN: MUST still receive Cookie
	subReq, err := buildRequest(
		context.Background(),
		"https://cdn-msp.18comic.vip/media/photos/123/00001.webp",
		"https://18comic.vip/photo/123",
		headers,
		true,
	)
	if err != nil {
		t.Fatal(err)
	}
	if got := subReq.Header.Get("Cookie"); got != "ipb_member_id=1" {
		t.Fatalf("expected same-site subdomain cookie preserved, got %q", got)
	}
}

func TestFetchImageReturnsAuthErrorWithoutRetrying403(t *testing.T) {
	var hits int32
	ts := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		atomic.AddInt32(&hits, 1)
		w.WriteHeader(http.StatusForbidden)
	}))
	defer ts.Close()

	dl := NewDownloader(ts.Client(), 1)
	_, err := dl.fetchImageWithRetry(context.Background(), ts.URL+"/1.jpg", ts.URL+"/ch/1", nil)
	if err == nil {
		t.Fatal("expected error on 403")
	}
	if !m3u8.IsAuthOrIPBlocked(err) {
		t.Fatalf("expected UpstreamHTTPError classified as auth/IP blocked, got %T: %v", err, err)
	}
	if atomic.LoadInt32(&hits) != 1 {
		t.Fatalf("expected single attempt on 403 without useless retries, got %d hits", hits)
	}
}

func TestGalleryPreferOriginalImageWithFallback(t *testing.T) {
	origP1 := fakePNG(77)
	stdP2 := fakeJPEG(88)
	var ts *httptest.Server

	ts = httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch {
		case r.URL.Path == "/s/a/300-1":
			w.Header().Set("Content-Type", "text/html")
			_, _ = w.Write([]byte(`<img id="img" src="` + ts.URL + `/std/1.jpg"><div id="i7"><a href="` + ts.URL + `/fullimg.php?p=1">Download original</a></div>`))
		case r.URL.Path == "/s/b/300-2":
			w.Header().Set("Content-Type", "text/html")
			_, _ = w.Write([]byte(`<img id="img" src="` + ts.URL + `/std/2.jpg"><div id="i7"><a href="` + ts.URL + `/fullimg.php?p=2">Download original</a></div>`))
		case r.URL.Path == "/fullimg.php" && r.URL.Query().Get("p") == "1":
			w.Header().Set("Content-Type", "image/png")
			_, _ = w.Write(origP1)
		case r.URL.Path == "/fullimg.php" && r.URL.Query().Get("p") == "2":
			w.WriteHeader(http.StatusForbidden)
		case r.URL.Path == "/std/2.jpg":
			w.Header().Set("Content-Type", "image/jpeg")
			_, _ = w.Write(stdP2)
		default:
			w.WriteHeader(http.StatusNotFound)
		}
	}))
	defer ts.Close()

	outCbz := filepath.Join(t.TempDir(), "orig.cbz")
	dl := NewDownloader(ts.Client(), 2)
	res, err := dl.Download(
		context.Background(),
		"Original Priority",
		&Spec{
			Mode:                ModeGalleryIndex,
			PageURL:             ts.URL + "/g/300/tok/",
			ViewerURLs:          []string{ts.URL + "/s/a/300-1", ts.URL + "/s/b/300-2"},
			MaxPages:            10,
			RequestDelayMs:      5,
			PreferOriginalImage: true,
		},
		nil,
		t.TempDir(),
		outCbz,
		nil,
		nil,
	)
	if err != nil {
		t.Fatalf("download failed: %v", err)
	}
	if res.PageCount != 2 {
		t.Fatalf("expected 2 pages, got %d", res.PageCount)
	}
	got0, ct0, err := ReadCbzPage(outCbz, 0)
	if err != nil || ct0 != "image/png" || !bytes.Equal(got0, origP1) {
		t.Fatalf("page 0 expected original PNG, got ct=%s err=%v", ct0, err)
	}
	got1, ct1, err := ReadCbzPage(outCbz, 1)
	if err != nil || ct1 != "image/jpeg" || !bytes.Equal(got1, stdP2) {
		t.Fatalf("page 1 expected fallback JPEG, got ct=%s err=%v", ct1, err)
	}
}

func TestCbzIndexCacheStreamingAndInvalidation(t *testing.T) {
	dir := t.TempDir()
	p0 := fakeJPEG(101)
	p1 := fakePNG(102)
	cbzPath := filepath.Join(dir, "cached.cbz")

	// Write a CBZ containing 1 STORED entry and 1 DEFLATED entry
	f, err := os.Create(cbzPath)
	if err != nil {
		t.Fatal(err)
	}
	zw := zip.NewWriter(f)
	w0, err := zw.CreateHeader(&zip.FileHeader{Name: "0001.jpg", Method: zip.Store})
	if err != nil {
		t.Fatal(err)
	}
	_, _ = w0.Write(p0)
	w1, err := zw.CreateHeader(&zip.FileHeader{Name: "0002.png", Method: zip.Deflate})
	if err != nil {
		t.Fatal(err)
	}
	_, _ = w1.Write(p1)
	if err := zw.Close(); err != nil {
		t.Fatal(err)
	}
	_ = f.Close()

	idx1, err := GetCbzPageIndex(cbzPath)
	if err != nil {
		t.Fatal(err)
	}
	idx2, err := GetCbzPageIndex(cbzPath)
	if err != nil {
		t.Fatal(err)
	}
	if idx1 != idx2 {
		t.Fatal("expected second GetCbzPageIndex call to hit in-memory LRU cache")
	}

	// Stream both STORED and DEFLATED pages via OpenCbzPage
	for i, want := range [][]byte{p0, p1} {
		rc, _, _, etag, err := OpenCbzPage(cbzPath, i)
		if err != nil {
			t.Fatalf("OpenCbzPage(%d): %v", i, err)
		}
		got, err := io.ReadAll(rc)
		_ = rc.Close()
		if err != nil || !bytes.Equal(got, want) {
			t.Fatalf("streamed page %d mismatch: err=%v", i, err)
		}
		if etag == "" {
			t.Fatalf("expected non-empty ETag for page %d", i)
		}
	}

	// Overwrite file with 1 page and bump mtime -> cache must invalidate
	pNew := fakeJPEG(205)
	f2, err := os.Create(cbzPath)
	if err != nil {
		t.Fatal(err)
	}
	zw2 := zip.NewWriter(f2)
	wn, _ := zw2.CreateHeader(&zip.FileHeader{Name: "0001.jpg", Method: zip.Store})
	_, _ = wn.Write(pNew)
	_ = zw2.Close()
	_ = f2.Close()
	future := time.Now().Add(5 * time.Second)
	_ = os.Chtimes(cbzPath, future, future)

	idx3, err := GetCbzPageIndex(cbzPath)
	if err != nil {
		t.Fatal(err)
	}
	if len(idx3.Pages) != 1 {
		t.Fatalf("expected cache invalidation to see 1 page, got %d", len(idx3.Pages))
	}
}

func TestTranscodePageIfNeededAndCoverThumbnail(t *testing.T) {
	// Generate a realistic 1800x1200 textured PNG so PNG is heavy while resized JPEG is much smaller
	rng := rand.New(rand.NewSource(42))
	img := image.NewRGBA(image.Rect(0, 0, 1800, 1200))
	for y := 0; y < 1200; y++ {
		for x := 0; x < 1800; x++ {
			baseR := (x * 255) / 1800
			baseG := (y * 255) / 1200
			noise := rng.Intn(24)
			img.SetRGBA(x, y, color.RGBA{
				R: uint8((baseR + noise) & 0xFF),
				G: uint8((baseG + noise) & 0xFF),
				B: uint8(((baseR + baseG)/2 + rng.Intn(24)) & 0xFF),
				A: 255,
			})
		}
	}
	var pngBuf bytes.Buffer
	if err := png.Encode(&pngBuf, img); err != nil {
		t.Fatal(err)
	}
	rawPng := pngBuf.Bytes()

	scaled, ct := TranscodePageIfNeeded(rawPng, "image/png", 900, 82)
	if ct != "image/jpeg" {
		t.Fatalf("expected image/jpeg after smooth-mode transcode, got %s", ct)
	}
	if len(scaled) >= len(rawPng) {
		t.Fatalf("expected smaller transcoded JPEG: raw=%d scaled=%d", len(rawPng), len(scaled))
	}
	cfg, _, err := image.DecodeConfig(bytes.NewReader(scaled))
	if err != nil {
		t.Fatalf("decode transcoded JPEG: %v", err)
	}
	if cfg.Width != 900 || cfg.Height != 600 {
		t.Fatalf("expected 900x600, got %dx%d", cfg.Width, cfg.Height)
	}

	thumb := MakeCoverThumbnail(rawPng, 480, 640, 80)
	if len(thumb) == 0 {
		t.Fatal("expected non-empty cover thumbnail")
	}
	tCfg, _, err := image.DecodeConfig(bytes.NewReader(thumb))
	if err != nil {
		t.Fatalf("decode cover thumbnail: %v", err)
	}
	if tCfg.Width > 480 || tCfg.Height > 640 {
		t.Fatalf("thumbnail exceeded bounds: %dx%d", tCfg.Width, tCfg.Height)
	}
}
