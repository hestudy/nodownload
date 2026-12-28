package comic

import (
	"bytes"
	"context"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"sync/atomic"
	"testing"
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
