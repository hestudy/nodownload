package mp4dl

import (
	"bytes"
	"context"
	"crypto/rand"
	"crypto/sha256"
	"fmt"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"sync/atomic"
	"testing"
	"time"

	"github.com/nodownload/remote-worker/internal/m3u8"
)

func TestMp4MultiThreadDownloadAndResume(t *testing.T) {
	payload := make([]byte, 3*1024*1024+137) // > 2 MB triggers multi-thread Range mode
	_, _ = rand.Read(payload)
	wantSum := sha256.Sum256(payload)

	var rangeCalls atomic.Int32
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Header.Get("Referer") != "https://example.test/" {
			w.WriteHeader(http.StatusForbidden)
			return
		}
		if r.Header.Get("Range") != "" {
			rangeCalls.Add(1)
		}
		http.ServeContent(w, r, "test.mp4", time.Unix(1700000000, 0), bytes.NewReader(payload))
	}))
	defer srv.Close()

	tmpDir := t.TempDir()
	workDir := filepath.Join(tmpDir, "work")
	target := filepath.Join(tmpDir, "out.mp4")

	dl := NewDownloader(srv.Client(), 4)
	headers := map[string]string{"Referer": "https://example.test/"}

	// First run: cancel partway through after receiving some bytes
	ctx1, cancel1 := context.WithCancel(context.Background())
	_, err1 := dl.Download(ctx1, srv.URL+"/test.mp4", headers, target, workDir, func(p Progress) {
		if p.DownloadedBytes > 512*1024 {
			cancel1()
		}
	})
	_ = err1 // may finish fast on loopback or cancel cleanly

	if _, statErr := os.Stat(target); statErr != nil {
		// Resume to completion
		size, err2 := dl.Download(context.Background(), srv.URL+"/test.mp4", headers, target, workDir, nil)
		if err2 != nil {
			t.Fatalf("resumed download failed: %v", err2)
		}
		if size != int64(len(payload)) {
			t.Fatalf("size mismatch: got %d want %d", size, len(payload))
		}
	}

	gotBytes, err := os.ReadFile(target)
	if err != nil {
		t.Fatalf("read target: %v", err)
	}
	gotSum := sha256.Sum256(gotBytes)
	if gotSum != wantSum {
		t.Fatalf("SHA-256 mismatch after multi-thread download")
	}
	if rangeCalls.Load() < 2 {
		t.Fatalf("expected multi-thread Range requests, got %d", rangeCalls.Load())
	}
}

func TestMp4SingleStreamFallbackAnd403Detection(t *testing.T) {
	payload := []byte("single-stream-no-range-payload-0123456789")
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/blocked.mp4" {
			w.WriteHeader(http.StatusForbidden)
			return
		}
		w.Header().Set("Content-Length", fmt.Sprintf("%d", len(payload)))
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write(payload)
	}))
	defer srv.Close()

	dl := NewDownloader(srv.Client(), 4)
	tmpDir := t.TempDir()

	// 1. Single-stream fallback
	target := filepath.Join(tmpDir, "single.mp4")
	size, err := dl.Download(context.Background(), srv.URL+"/single.mp4", nil, target, filepath.Join(tmpDir, "w1"), nil)
	if err != nil {
		t.Fatalf("single stream failed: %v", err)
	}
	if size != int64(len(payload)) {
		t.Fatalf("got size %d want %d", size, len(payload))
	}

	// 2. 403 detection
	_, err = dl.Download(context.Background(), srv.URL+"/blocked.mp4", nil, filepath.Join(tmpDir, "b.mp4"), filepath.Join(tmpDir, "w2"), nil)
	if err == nil || !m3u8.IsAuthOrIPBlocked(err) {
		t.Fatalf("expected auth_or_ip_blocked error for 403, got: %v", err)
	}
}
