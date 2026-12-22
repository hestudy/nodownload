package m3u8

import (
	"bytes"
	"context"
	"crypto/aes"
	"crypto/cipher"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"testing"
)

func TestParseMasterWithSeparateAudio(t *testing.T) {
	master := `#EXTM3U
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aac",NAME="English",LANGUAGE="en",DEFAULT=YES,AUTOSELECT=YES,URI="audio/en.m3u8"
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aac",NAME="Chinese",LANGUAGE="zh",DEFAULT=NO,AUTOSELECT=YES,URI="audio/zh.m3u8"
#EXT-X-STREAM-INF:BANDWIDTH=1200000,RESOLUTION=1280x720,AUDIO="aac"
720p/index.m3u8
#EXT-X-STREAM-INF:BANDWIDTH=3500000,RESOLUTION=1920x1080,AUDIO="aac"
1080p/index.m3u8
`
	parsed, err := Parse("https://cdn.example.com/hls/master.m3u8", master)
	if err != nil {
		t.Fatalf("Parse error: %v", err)
	}
	if parsed.Master == nil {
		t.Fatalf("expected Master playlist")
	}
	if len(parsed.Master.Variants) != 2 {
		t.Fatalf("expected 2 variants, got %d", len(parsed.Master.Variants))
	}
	best := parsed.Master.Variants[0]
	if best.Resolution != "1920x1080" || best.URL != "https://cdn.example.com/hls/1080p/index.m3u8" {
		t.Fatalf("unexpected best variant: %+v", best)
	}
	if best.AudioURL != "https://cdn.example.com/hls/audio/en.m3u8" {
		t.Fatalf("expected default audio URL, got %q", best.AudioURL)
	}
}

func TestFilterDiscontinuityAds(t *testing.T) {
	mediaText := `#EXTM3U
#EXT-X-MEDIA-SEQUENCE:0
#EXTINF:10.0,
https://video.example.com/seg0.ts
#EXTINF:10.0,
https://video.example.com/seg1.ts
#EXT-X-DISCONTINUITY
#EXTINF:5.0,
https://ads.other.com/promo/ad0.ts
#EXTINF:5.0,
https://ads.other.com/promo/ad1.ts
#EXT-X-DISCONTINUITY
#EXTINF:10.0,
https://video.example.com/seg2.ts
#EXT-X-ENDLIST
`
	parsed, err := Parse("https://video.example.com/index.m3u8", mediaText)
	if err != nil {
		t.Fatalf("Parse error: %v", err)
	}
	res := FilterDiscontinuityAds(parsed.Media)
	if res.RemovedSegmentCount != 2 {
		t.Fatalf("expected 2 ad segments removed, got %d", res.RemovedSegmentCount)
	}
	if len(res.Playlist.Segments) != 3 {
		t.Fatalf("expected 3 kept segments, got %d", len(res.Playlist.Segments))
	}
}

func TestAesDecryptAndDisguisedHeaders(t *testing.T) {
	// Build a fake 3-packet MPEG-TS payload
	tsPayload := make([]byte, 188*3)
	tsPayload[0] = 0x47
	tsPayload[188] = 0x47
	tsPayload[376] = 0x47
	for i := 1; i < len(tsPayload); i++ {
		if i != 188 && i != 376 {
			tsPayload[i] = byte(i % 251)
		}
	}

	// Prepend fake inner PNG header inside plaintext
	innerDisguised := append([]byte{0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0xAA, 0xBB}, tsPayload...)

	key := []byte("0123456789abcdef")
	iv := ResolveAesIv("", 42)
	block, err := aes.NewCipher(key)
	if err != nil {
		t.Fatal(err)
	}
	padLen := aes.BlockSize - (len(innerDisguised) % aes.BlockSize)
	padded := append(append([]byte{}, innerDisguised...), bytes.Repeat([]byte{byte(padLen)}, padLen)...)
	ct := make([]byte, len(padded))
	cipher.NewCBCEncrypter(block, iv).CryptBlocks(ct, padded)

	// Wrap ciphertext in an outer PNG header (magic + IEND + 4-byte CRC)
	outerPNG := append(append([]byte{}, pngMagic...), 0x00, 0x00, 0x00, 0x00)
	outerPNG = append(outerPNG, pngIEND...)
	outerPNG = append(outerPNG, 0xAE, 0x42, 0x60, 0x82)
	wrapped := append(outerPNG, ct...)

	decrypted, err := DecryptAes128Cbc(wrapped, key, iv)
	if err != nil {
		t.Fatalf("DecryptAes128Cbc failed: %v", err)
	}
	cleanTS := StripDisguisedHeader(decrypted, 32768)
	if !bytes.Equal(cleanTS, tsPayload) {
		t.Fatalf("stripped TS mismatch: got len %d want %d", len(cleanTS), len(tsPayload))
	}
}

func TestSingleUseTokenRawM3u8AndHeaders(t *testing.T) {
	tsSeg := make([]byte, 188*3)
	tsSeg[0], tsSeg[188], tsSeg[376] = 0x47, 0x47, 0x47

	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/once.m3u8" {
			w.WriteHeader(http.StatusGone)
			return
		}
		if r.Header.Get("Cookie") != "sid=secret" || r.Header.Get("Referer") != "https://site.test/" {
			w.WriteHeader(http.StatusForbidden)
			return
		}
		if r.URL.Path == "/seg0.ts" {
			_, _ = w.Write(tsSeg)
			return
		}
		w.WriteHeader(http.StatusNotFound)
	}))
	defer srv.Close()

	rawText := "#EXTM3U\n#EXTINF:4.0,\nseg0.ts\n#EXT-X-ENDLIST\n"
	headers := map[string]string{
		"Cookie":  "sid=secret",
		"Referer": "https://site.test/",
	}

	dl := NewDownloader(srv.Client(), 2)
	tmpDir := t.TempDir()
	cachePath := filepath.Join(tmpDir, "playlist.m3u8")

	pl, err := dl.ResolveMediaPlaylist(context.Background(), srv.URL+"/once.m3u8", rawText, headers, cachePath)
	if err != nil {
		t.Fatalf("ResolveMediaPlaylist should use rawM3u8Text without hitting 410 URL: %v", err)
	}
	if len(pl.Segments) != 1 {
		t.Fatalf("expected 1 segment, got %d", len(pl.Segments))
	}

	// Second call with empty rawM3u8Text must resume from cached playlist.m3u8
	pl2, err := dl.ResolveMediaPlaylist(context.Background(), srv.URL+"/once.m3u8", "", headers, cachePath)
	if err != nil || len(pl2.Segments) != 1 {
		t.Fatalf("expected cache resume to succeed, got err=%v", err)
	}

	res, err := dl.Download(context.Background(), pl2, headers, filepath.Join(tmpDir, "segs"), nil)
	if err != nil {
		t.Fatalf("Download failed: %v", err)
	}
	if len(res.Files) != 1 || res.TotalBytes != int64(len(tsSeg)) {
		t.Fatalf("unexpected download result: %+v", res)
	}
}
