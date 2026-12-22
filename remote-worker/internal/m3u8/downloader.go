package m3u8

import (
	"context"
	"errors"
	"fmt"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"sync/atomic"
	"time"
)

const cacheBasePrefix = "#NODOWNLOAD-BASE-URL:"

// UpstreamHTTPError preserves the upstream HTTP status code so callers can distinguish
// 401/403 IP-bound anti-leech failures from transient network errors.
type UpstreamHTTPError struct {
	StatusCode int
	URL        string
}

func (e *UpstreamHTTPError) Error() string {
	return fmt.Sprintf("HTTP %d: %s", e.StatusCode, e.URL)
}

func IsAuthOrIPBlocked(err error) bool {
	var httpErr *UpstreamHTTPError
	if errors.As(err, &httpErr) {
		return httpErr.StatusCode == http.StatusForbidden ||
			httpErr.StatusCode == http.StatusUnauthorized ||
			httpErr.StatusCode == http.StatusGone
	}
	return false
}

type DownloadProgress struct {
	CompletedSegments int
	TotalSegments     int
	DownloadedBytes   int64
	SpeedBytesPerSec  int64
	IsAesEncrypted    bool
	IsFmp4            bool
}

type DownloadResult struct {
	Files      []string
	IsFmp4     bool
	TotalBytes int64
}

type Downloader struct {
	Client      *http.Client
	Concurrency int
}

func NewDownloader(client *http.Client, concurrency int) *Downloader {
	if concurrency < 1 {
		concurrency = 4
	}
	return &Downloader{
		Client:      client,
		Concurrency: concurrency,
	}
}

func (d *Downloader) ResolveMediaPlaylist(
	ctx context.Context,
	playlistURL string,
	rawM3u8Text string,
	headers map[string]string,
	cacheFile string,
) (*MediaPlaylist, error) {
	var sourceURL, text string

	if trimmed := strings.TrimSpace(rawM3u8Text); strings.HasPrefix(trimmed, "#EXTM3U") {
		sourceURL = playlistURL
		text = rawM3u8Text
	} else if cacheFile != "" {
		if cachedURL, cachedBody, ok := readCachedPlaylist(cacheFile, playlistURL); ok {
			sourceURL = cachedURL
			text = cachedBody
		}
	}

	if text == "" {
		fetched, err := d.fetchText(ctx, playlistURL, headers)
		if err != nil {
			return nil, err
		}
		sourceURL = playlistURL
		text = fetched
	}

	parsed, err := Parse(sourceURL, text)
	if err != nil {
		return nil, err
	}

	effectiveBaseURL := sourceURL
	mediaText := text
	var media *MediaPlaylist

	if parsed.Master != nil {
		if len(parsed.Master.Variants) == 0 {
			return nil, errors.New("M3U8 Master Playlist has no variants")
		}
		best := parsed.Master.Variants[0]
		childText, err := d.fetchText(ctx, best.URL, headers)
		if err != nil {
			return nil, err
		}
		childParsed, err := Parse(best.URL, childText)
		if err != nil {
			return nil, err
		}
		if childParsed.Media == nil {
			return nil, errors.New("nested M3U8 did not resolve to a media playlist")
		}
		effectiveBaseURL = best.URL
		mediaText = childText
		media = childParsed.Media
	} else {
		media = parsed.Media
	}

	if cacheFile != "" {
		if _, err := os.Stat(cacheFile); errors.Is(err, os.ErrNotExist) {
			_ = os.MkdirAll(filepath.Dir(cacheFile), 0o755)
			payload := cacheBasePrefix + effectiveBaseURL + "\n" + mediaText
			_ = atomicWriteFile(cacheFile, []byte(payload))
		}
	}

	return media, nil
}

func readCachedPlaylist(cacheFile, fallbackURL string) (string, string, bool) {
	rawBytes, err := os.ReadFile(cacheFile)
	if err != nil || len(rawBytes) == 0 {
		return "", "", false
	}
	raw := string(rawBytes)
	if strings.HasPrefix(raw, cacheBasePrefix) {
		nl := strings.IndexByte(raw, '\n')
		if nl > len(cacheBasePrefix) {
			savedBase := strings.TrimSpace(raw[len(cacheBasePrefix):nl])
			body := raw[nl+1:]
			if strings.HasPrefix(strings.TrimSpace(body), "#EXTM3U") {
				return savedBase, body, true
			}
		}
		return "", "", false
	}
	if strings.HasPrefix(strings.TrimSpace(raw), "#EXTM3U") {
		return fallbackURL, raw, true
	}
	return "", "", false
}

func (d *Downloader) Download(
	ctx context.Context,
	playlist *MediaPlaylist,
	headers map[string]string,
	workDir string,
	onProgress func(DownloadProgress),
) (*DownloadResult, error) {
	if playlist == nil || len(playlist.Segments) == 0 {
		return nil, errors.New("M3U8 playlist contains no segments")
	}
	if err := os.MkdirAll(workDir, 0o755); err != nil {
		return nil, err
	}

	isFmp4 := playlist.IsFmp4()
	hasAes := playlist.HasAesEncryption()
	ext := "ts"
	if isFmp4 {
		ext = "m4s"
	}

	var initFile string
	var initSize int64
	if playlist.InitMapURL != "" {
		initFile = filepath.Join(workDir, "000000_init.mp4")
		if fi, err := os.Stat(initFile); err == nil && fi.Size() > 0 {
			initSize = fi.Size()
		} else {
			data, err := d.fetchBytesWithRetry(ctx, playlist.InitMapURL, headers)
			if err != nil {
				return nil, fmt.Errorf("download init map: %w", err)
			}
			if err := atomicWriteFile(initFile, data); err != nil {
				return nil, err
			}
			initSize = int64(len(data))
		}
	}

	var (
		keyMu    sync.Mutex
		keyCache = make(map[string][]byte)
	)
	getKey := func(uri string) ([]byte, error) {
		keyMu.Lock()
		if k, ok := keyCache[uri]; ok {
			keyMu.Unlock()
			return k, nil
		}
		keyMu.Unlock()

		k, err := d.fetchBytesWithRetry(ctx, uri, headers)
		if err != nil {
			return nil, err
		}
		keyMu.Lock()
		keyCache[uri] = k
		keyMu.Unlock()
		return k, nil
	}

	totalSegments := len(playlist.Segments)
	segFiles := make([]string, totalSegments)

	var completedCount atomic.Int32
	var totalBytes atomic.Int64
	totalBytes.Store(initSize)
	var newlyDownloaded atomic.Int64
	startTime := time.Now()
	var lastReportNs atomic.Int64

	ctx, cancel := context.WithCancel(ctx)
	defer cancel()

	sem := make(chan struct{}, d.Concurrency)
	var wg sync.WaitGroup
	var firstErr error
	var errOnce sync.Once

	setErr := func(err error) {
		errOnce.Do(func() {
			firstErr = err
			cancel()
		})
	}

	for i, seg := range playlist.Segments {
		segIdx := i
		segment := seg
		outPath := filepath.Join(workDir, fmt.Sprintf("%06d.%s", segment.Index, ext))
		segFiles[segIdx] = outPath

		wg.Add(1)
		go func() {
			defer wg.Done()
			if ctx.Err() != nil {
				return
			}

			if fi, err := os.Stat(outPath); err == nil && fi.Size() > 0 {
				totalBytes.Add(fi.Size())
			} else {
				select {
				case sem <- struct{}{}:
				case <-ctx.Done():
					return
				}
				data, err := d.fetchBytesWithRetry(ctx, segment.URL, headers)
				if err == nil && segment.Key != nil {
					keyBytes, kErr := getKey(segment.Key.URI)
					if kErr != nil {
						err = fmt.Errorf("fetch AES key: %w", kErr)
					} else {
						iv := ResolveAesIv(segment.Key.IVHex, segment.Sequence)
						data, err = DecryptAes128Cbc(data, keyBytes, iv)
					}
				}
				if err == nil && !isFmp4 {
					data = StripDisguisedHeader(data, 32768)
				}
				if err == nil {
					err = atomicWriteFile(outPath, data)
				}
				<-sem

				if err != nil {
					setErr(err)
					return
				}
				totalBytes.Add(int64(len(data)))
				newlyDownloaded.Add(int64(len(data)))
			}

			done := int(completedCount.Add(1))
			nowNs := time.Now().UnixNano()
			prevNs := lastReportNs.Load()
			if onProgress != nil && (done == totalSegments || nowNs-prevNs >= int64(250*time.Millisecond)) {
				if done == totalSegments || lastReportNs.CompareAndSwap(prevNs, nowNs) {
					elapsed := time.Since(startTime).Seconds()
					if elapsed < 0.25 {
						elapsed = 0.25
					}
					speed := int64(float64(newlyDownloaded.Load()) / elapsed)
					onProgress(DownloadProgress{
						CompletedSegments: done,
						TotalSegments:     totalSegments,
						DownloadedBytes:   totalBytes.Load(),
						SpeedBytesPerSec:  speed,
						IsAesEncrypted:    hasAes,
						IsFmp4:            isFmp4,
					})
				}
			}
		}()
	}

	wg.Wait()
	if firstErr != nil {
		return nil, firstErr
	}
	if err := ctx.Err(); err != nil {
		return nil, err
	}

	ordered := make([]string, 0, totalSegments+1)
	if initFile != "" {
		ordered = append(ordered, initFile)
	}
	ordered = append(ordered, segFiles...)
	return &DownloadResult{
		Files:      ordered,
		IsFmp4:     isFmp4,
		TotalBytes: totalBytes.Load(),
	}, nil
}

func (d *Downloader) fetchText(ctx context.Context, rawURL string, headers map[string]string) (string, error) {
	b, err := d.fetchBytesWithRetry(ctx, rawURL, headers)
	if err != nil {
		return "", err
	}
	return string(b), nil
}

func (d *Downloader) fetchBytesWithRetry(ctx context.Context, rawURL string, headers map[string]string) ([]byte, error) {
	const maxAttempts = 5
	var lastErr error
	for attempt := 0; attempt < maxAttempts; attempt++ {
		if ctx.Err() != nil {
			return nil, ctx.Err()
		}
		data, retryable, err := d.fetchOnce(ctx, rawURL, headers)
		if err == nil {
			return data, nil
		}
		lastErr = err
		if !retryable || attempt == maxAttempts-1 {
			break
		}
		backoff := time.Duration(300*(1<<attempt)) * time.Millisecond
		if backoff > 4*time.Second {
			backoff = 4 * time.Second
		}
		select {
		case <-time.After(backoff):
		case <-ctx.Done():
			return nil, ctx.Err()
		}
	}
	return nil, lastErr
}

func (d *Downloader) fetchOnce(ctx context.Context, rawURL string, headers map[string]string) ([]byte, bool, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, rawURL, nil)
	if err != nil {
		return nil, false, err
	}
	ApplySafeHeaders(req, headers)
	resp, err := d.Client.Do(req)
	if err != nil {
		return nil, ctx.Err() == nil, err
	}
	defer resp.Body.Close()

	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		httpErr := &UpstreamHTTPError{StatusCode: resp.StatusCode, URL: rawURL}
		// Do not hammer 401/403/404/410 auth/expiry responses
		retryable := resp.StatusCode == http.StatusTooManyRequests || resp.StatusCode >= 500
		return nil, retryable, httpErr
	}
	data, err := io.ReadAll(resp.Body)
	if err != nil {
		return nil, ctx.Err() == nil, err
	}
	return data, false, nil
}

// ApplySafeHeaders forwards anti-leech headers while stripping hop-by-hop headers.
func ApplySafeHeaders(req *http.Request, headers map[string]string) {
	for k, v := range headers {
		key := strings.TrimSpace(k)
		if key == "" || strings.HasPrefix(key, ":") || v == "" {
			continue
		}
		switch strings.ToLower(key) {
		case "host", "content-length", "connection", "keep-alive", "range",
			"accept-encoding", "transfer-encoding", "upgrade", "if-range",
			"if-modified-since", "if-none-match":
			continue
		}
		req.Header.Set(key, v)
	}
}

func atomicWriteFile(target string, data []byte) error {
	tmp := target + ".tmp"
	if err := os.WriteFile(tmp, data, 0o644); err != nil {
		return err
	}
	return os.Rename(tmp, target)
}
