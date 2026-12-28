package comic

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"github.com/nodownload/remote-worker/internal/m3u8"
)

type Mode string

const (
	ModeWebtoon       Mode = "WEBTOON"
	ModeCanvas        Mode = "CANVAS"
	ModeGalleryIndex  Mode = "GALLERY_INDEX"
	ModeGallerySingle Mode = "GALLERY_SINGLE"
)

type Spec struct {
	Mode                        Mode     `json:"mode"`
	PageURL                     string   `json:"pageUrl"`
	ImageURLs                   []string `json:"imageUrls,omitempty"`
	ViewerURLs                  []string `json:"viewerUrls,omitempty"`
	PaginationURLs              []string `json:"paginationUrls,omitempty"`
	SingleStartPageURL          string   `json:"singleStartPageUrl,omitempty"`
	SingleFirstImageURL         string   `json:"singleFirstImageUrl,omitempty"`
	SingleFirstOriginalImageURL string   `json:"singleFirstOriginalImageUrl,omitempty"`
	SingleNextPageURL           string   `json:"singleNextPageUrl,omitempty"`
	MaxPages                    int      `json:"maxPages,omitempty"`
	RequestDelayMs              int64    `json:"requestDelayMs,omitempty"`
	PreferOriginalImage         bool     `json:"preferOriginalImage,omitempty"`
}

type DownloadProgress struct {
	CompletedPages   int
	TotalPages       int
	DownloadedBytes  int64
	SpeedBytesPerSec int64
	StageDetail      string
}

type DownloadResult struct {
	CbzPath   string
	PageCount int
	SizeBytes int64
}

type Downloader struct {
	client             *http.Client
	webtoonConcurrency int
}

func NewDownloader(client *http.Client, webtoonConcurrency int) *Downloader {
	if webtoonConcurrency < 1 {
		webtoonConcurrency = 4
	}
	if webtoonConcurrency > 6 {
		webtoonConcurrency = 6
	}
	return &Downloader{
		client:             client,
		webtoonConcurrency: webtoonConcurrency,
	}
}

func ParseSpec(raw string) (*Spec, error) {
	var spec Spec
	if err := json.Unmarshal([]byte(raw), &spec); err != nil {
		return nil, fmt.Errorf("invalid comicSpecJson: %w", err)
	}
	if spec.MaxPages <= 0 {
		spec.MaxPages = 500
	}
	if spec.MaxPages > 2000 {
		spec.MaxPages = 2000
	}
	if spec.RequestDelayMs < 0 {
		spec.RequestDelayMs = 0
	}
	if spec.RequestDelayMs > 10000 {
		spec.RequestDelayMs = 10000
	}
	return &spec, nil
}

func (d *Downloader) Download(
	ctx context.Context,
	title string,
	spec *Spec,
	headers map[string]string,
	workDir string,
	outputCbz string,
	onProgress func(DownloadProgress),
	onEnterPacking func(),
) (*DownloadResult, error) {
	pagesDir := filepath.Join(workDir, "pages")
	if err := os.MkdirAll(pagesDir, 0o755); err != nil {
		return nil, err
	}

	var err error
	switch spec.Mode {
	case ModeWebtoon:
		err = d.downloadWebtoon(ctx, spec, headers, pagesDir, onProgress)
	case ModeGalleryIndex:
		err = d.downloadGalleryIndex(ctx, spec, headers, workDir, pagesDir, onProgress)
	case ModeGallerySingle:
		err = d.downloadGallerySingle(ctx, spec, headers, workDir, pagesDir, onProgress)
	default:
		return nil, fmt.Errorf("unsupported remote comic mode %q (canvas capture must run on phone then upload)", spec.Mode)
	}
	if err != nil {
		return nil, err
	}

	ordered, err := collectOrderedPages(pagesDir)
	if err != nil {
		return nil, err
	}
	if len(ordered) == 0 {
		return nil, errors.New("no comic pages were downloaded")
	}

	if onEnterPacking != nil {
		onEnterPacking()
	}

	var totalRawBytes int64
	for _, p := range ordered {
		if fi, sErr := os.Stat(p); sErr == nil {
			totalRawBytes += fi.Size()
		}
	}

	if err := PackToCbz(ordered, outputCbz, title, func(packed, total int) {
		if onProgress != nil {
			onProgress(DownloadProgress{
				CompletedPages:   packed,
				TotalPages:       total,
				DownloadedBytes:  totalRawBytes,
				SpeedBytesPerSec: 0,
				StageDetail:      fmt.Sprintf("正在打包 CBZ (%d / %d 页)...", packed, total),
			})
		}
	}); err != nil {
		return nil, err
	}

	fi, err := os.Stat(outputCbz)
	if err != nil {
		return nil, err
	}
	return &DownloadResult{
		CbzPath:   outputCbz,
		PageCount: len(ordered),
		SizeBytes: fi.Size(),
	}, nil
}

func (d *Downloader) downloadWebtoon(
	ctx context.Context,
	spec *Spec,
	headers map[string]string,
	pagesDir string,
	onProgress func(DownloadProgress),
) error {
	if len(spec.ImageURLs) == 0 {
		return errors.New("webtoon imageUrls is empty")
	}
	total := len(spec.ImageURLs)
	var completed int64
	var totalBytes int64
	var failures int64
	startTime := time.Now()

	for i := range spec.ImageURLs {
		if p := findExistingPage(pagesDir, i); p != "" {
			completed++
			if fi, err := os.Stat(p); err == nil {
				totalBytes += fi.Size()
			}
		}
	}
	if completed > 0 && onProgress != nil {
		onProgress(DownloadProgress{
			CompletedPages:  int(completed),
			TotalPages:      total,
			DownloadedBytes: totalBytes,
			StageDetail:     fmt.Sprintf("条漫直采 %d / %d 页（断点续传）", completed, total),
		})
	}

	sem := make(chan struct{}, d.webtoonConcurrency)
	var wg sync.WaitGroup
	var firstErr error
	var errMu sync.Mutex

	for idx, imgURL := range spec.ImageURLs {
		if findExistingPage(pagesDir, idx) != "" {
			continue
		}
		wg.Add(1)
		go func(i int, u string) {
			defer wg.Done()
			select {
			case sem <- struct{}{}:
				defer func() { <-sem }()
			case <-ctx.Done():
				return
			}
			data, err := d.fetchImageWithRetry(ctx, u, spec.PageURL, headers)
			if err != nil {
				if errors.Is(err, context.Canceled) || ctx.Err() != nil {
					return
				}
				atomic.AddInt64(&failures, 1)
				errMu.Lock()
				if firstErr == nil {
					firstErr = err
				}
				errMu.Unlock()
				return
			}
			if _, wErr := writePageAtomically(pagesDir, i, data, extHintFromURL(u)); wErr != nil {
				atomic.AddInt64(&failures, 1)
				return
			}
			done := atomic.AddInt64(&completed, 1)
			acc := atomic.AddInt64(&totalBytes, int64(len(data)))
			if onProgress != nil {
				onProgress(DownloadProgress{
					CompletedPages:   int(done),
					TotalPages:       total,
					DownloadedBytes:  acc,
					SpeedBytesPerSec: computeSpeed(acc, startTime),
					StageDetail:      fmt.Sprintf("条漫直采 %d / %d 页", done, total),
				})
			}
		}(idx, imgURL)
	}
	wg.Wait()

	if ctx.Err() != nil {
		return ctx.Err()
	}
	if atomic.LoadInt64(&completed) == 0 {
		if firstErr != nil {
			return firstErr
		}
		return fmt.Errorf("webtoon download failed (%d pages failed)", atomic.LoadInt64(&failures))
	}
	return nil
}

func (d *Downloader) downloadGalleryIndex(
	ctx context.Context,
	spec *Spec,
	headers map[string]string,
	workDir, pagesDir string,
	onProgress func(DownloadProgress),
) error {
	indexCachePath := filepath.Join(workDir, "gallery_index.json")
	var viewerURLs []string
	if raw, err := os.ReadFile(indexCachePath); err == nil {
		_ = json.Unmarshal(raw, &viewerURLs)
	}

	if len(viewerURLs) == 0 {
		discovered := make([]string, 0, len(spec.ViewerURLs))
		discSet := make(map[string]struct{})
		for _, u := range spec.ViewerURLs {
			if _, ok := discSet[u]; !ok && len(discovered) < spec.MaxPages {
				discSet[u] = struct{}{}
				discovered = append(discovered, u)
			}
		}
		visitedPag := map[string]bool{spec.PageURL: true}
		pagQueue := make([]string, 0, len(spec.PaginationURLs))
		for _, p := range spec.PaginationURLs {
			if !visitedPag[p] {
				visitedPag[p] = true
				pagQueue = append(pagQueue, p)
			}
		}

		crawledPages := 1
		for len(pagQueue) > 0 && len(discovered) < spec.MaxPages && crawledPages < 50 {
			if ctx.Err() != nil {
				return ctx.Err()
			}
			nextIdxURL := pagQueue[0]
			pagQueue = pagQueue[1:]
			if onProgress != nil {
				onProgress(DownloadProgress{
					CompletedPages: 0,
					TotalPages:     maxInt(len(discovered), 1),
					StageDetail:    fmt.Sprintf("收集画廊目录第 %d 页（已发现 %d 页）...", crawledPages+1, len(discovered)),
				})
			}
			if err := sleepCtx(ctx, time.Duration(spec.RequestDelayMs)*time.Millisecond); err != nil {
				return err
			}
			htmlStr, err := d.fetchTextWithRetry(ctx, nextIdxURL, spec.PageURL, headers)
			if err != nil {
				if ctx.Err() != nil {
					return ctx.Err()
				}
				continue
			}
			crawledPages++
			parsed := ParseGalleryIndexPage(htmlStr, nextIdxURL)
			for _, vu := range parsed.ViewerURLs {
				if _, ok := discSet[vu]; !ok && len(discovered) < spec.MaxPages {
					discSet[vu] = struct{}{}
					discovered = append(discovered, vu)
				}
			}
			for _, pu := range parsed.PaginationURLs {
				if !visitedPag[pu] {
					visitedPag[pu] = true
					pagQueue = append(pagQueue, pu)
				}
			}
		}
		viewerURLs = discovered
		if encoded, err := json.Marshal(viewerURLs); err == nil {
			_ = os.WriteFile(indexCachePath, encoded, 0o644)
		}
	}

	if len(viewerURLs) == 0 {
		return errors.New("no viewer page links found in gallery index")
	}

	total := len(viewerURLs)
	var accBytes int64
	doneCount := 0
	startTime := time.Now()
	lastFetched := false

	for idx, viewerURL := range viewerURLs {
		if ctx.Err() != nil {
			return ctx.Err()
		}
		if existing := findExistingPage(pagesDir, idx); existing != "" {
			doneCount++
			if fi, err := os.Stat(existing); err == nil {
				accBytes += fi.Size()
			}
			continue
		}

		if lastFetched && spec.RequestDelayMs > 0 {
			if err := sleepCtx(ctx, time.Duration(spec.RequestDelayMs)*time.Millisecond); err != nil {
				return err
			}
		}
		lastFetched = true

		if onProgress != nil {
			onProgress(DownloadProgress{
				CompletedPages:   doneCount,
				TotalPages:       total,
				DownloadedBytes:  accBytes,
				SpeedBytesPerSec: computeSpeed(accBytes, startTime),
				StageDetail:      fmt.Sprintf("画廊限速抓取 %d / %d 页...", doneCount+1, total),
			})
		}

		viewerHeaders := headersWithReferer(headers, spec.PageURL)
		htmlStr, err := d.fetchTextWithRetry(ctx, viewerURL, spec.PageURL, viewerHeaders)
		if err != nil {
			return err
		}
		parsed := ParseViewerPage(htmlStr, viewerURL)
		if parsed.ImageURL == "" {
			return fmt.Errorf("page %d missing image URL (%s)", idx+1, viewerURL)
		}

		imgHeaders := headersWithReferer(headers, viewerURL)
		chosenURL := parsed.ImageURL
		var imgData []byte
		err = nil
		if spec.PreferOriginalImage && parsed.OriginalImageURL != "" {
			if origData, oErr := d.fetchImageOnce(ctx, parsed.OriginalImageURL, spec.PageURL, imgHeaders); oErr == nil {
				imgData = origData
				chosenURL = parsed.OriginalImageURL
			}
		}
		if len(imgData) == 0 {
			imgData, err = d.fetchImageWithRetry(ctx, parsed.ImageURL, spec.PageURL, imgHeaders)
		}
		if err != nil {
			if ctx.Err() != nil {
				return ctx.Err()
			}
			if parsed.ReloadToken != "" {
				reloadURL := AppendQueryParam(viewerURL, "nl", parsed.ReloadToken)
				_ = sleepCtx(ctx, minDuration(time.Duration(spec.RequestDelayMs)*time.Millisecond, time.Second))
				retryHTML, rErr := d.fetchTextWithRetry(ctx, reloadURL, spec.PageURL, viewerHeaders)
				if rErr == nil {
					retryParsed := ParseViewerPage(retryHTML, reloadURL)
					if retryParsed.ImageURL != "" {
						chosenURL = retryParsed.ImageURL
						imgData, err = d.fetchImageWithRetry(ctx, retryParsed.ImageURL, spec.PageURL, headersWithReferer(headers, reloadURL))
					}
				}
			}
			if err != nil {
				return err
			}
		}

		if _, err := writePageAtomically(pagesDir, idx, imgData, extHintFromURL(chosenURL)); err != nil {
			return err
		}
		doneCount++
		accBytes += int64(len(imgData))
		if onProgress != nil {
			onProgress(DownloadProgress{
				CompletedPages:   doneCount,
				TotalPages:       total,
				DownloadedBytes:  accBytes,
				SpeedBytesPerSec: computeSpeed(accBytes, startTime),
				StageDetail:      fmt.Sprintf("画廊限速抓取 %d / %d 页", doneCount, total),
			})
		}
	}
	return nil
}

type singleState struct {
	NextIndex   int      `json:"nextIndex"`
	NextPageURL string   `json:"nextPageUrl"`
	Visited     []string `json:"visited"`
}

func (d *Downloader) downloadGallerySingle(
	ctx context.Context,
	spec *Spec,
	headers map[string]string,
	workDir, pagesDir string,
	onProgress func(DownloadProgress),
) error {
	statePath := filepath.Join(workDir, "gallery_single_state.json")
	visited := make(map[string]bool)
	visitedOrder := make([]string, 0)
	nextIndex := 0
	nextPageURL := ""
	startTime := time.Now()

	var accBytes int64
	if existing, err := collectOrderedPages(pagesDir); err == nil {
		for _, p := range existing {
			if fi, sErr := os.Stat(p); sErr == nil {
				accBytes += fi.Size()
			}
		}
	}

	if raw, err := os.ReadFile(statePath); err == nil {
		var st singleState
		if json.Unmarshal(raw, &st) == nil {
			nextIndex = st.NextIndex
			nextPageURL = st.NextPageURL
			for _, v := range st.Visited {
				visited[v] = true
				visitedOrder = append(visitedOrder, v)
			}
		}
	} else {
		startURL := spec.SingleStartPageURL
		if startURL == "" {
			startURL = spec.PageURL
		}
		visited[startURL] = true
		visitedOrder = append(visitedOrder, startURL)
		if spec.SingleFirstImageURL != "" {
			firstHeaders := headersWithReferer(headers, startURL)
			chosenFirst := spec.SingleFirstImageURL
			var imgData []byte
			var err error
			if spec.PreferOriginalImage && spec.SingleFirstOriginalImageURL != "" {
				if origData, oErr := d.fetchImageOnce(ctx, spec.SingleFirstOriginalImageURL, startURL, firstHeaders); oErr == nil {
					imgData = origData
					chosenFirst = spec.SingleFirstOriginalImageURL
				}
			}
			if len(imgData) == 0 {
				imgData, err = d.fetchImageWithRetry(ctx, spec.SingleFirstImageURL, startURL, firstHeaders)
			}
			if err != nil {
				return err
			}
			if _, err := writePageAtomically(pagesDir, 0, imgData, extHintFromURL(chosenFirst)); err != nil {
				return err
			}
			accBytes += int64(len(imgData))
			nextIndex = 1
			nextPageURL = spec.SingleNextPageURL
			saveSingleState(statePath, nextIndex, nextPageURL, visitedOrder)
			if onProgress != nil {
				onProgress(DownloadProgress{
					CompletedPages:   1,
					TotalPages:       spec.MaxPages,
					DownloadedBytes:  accBytes,
					SpeedBytesPerSec: computeSpeed(accBytes, startTime),
					StageDetail:      "单页跟随已抓取第 1 页...",
				})
			}
		} else {
			nextPageURL = startURL
		}
	}

	for nextPageURL != "" && nextIndex < spec.MaxPages {
		if ctx.Err() != nil {
			return ctx.Err()
		}
		curURL := nextPageURL
		if visited[curURL] {
			break
		}
		visited[curURL] = true
		visitedOrder = append(visitedOrder, curURL)

		if nextIndex > 0 && spec.RequestDelayMs > 0 {
			if err := sleepCtx(ctx, time.Duration(spec.RequestDelayMs)*time.Millisecond); err != nil {
				return err
			}
		}

		htmlStr, err := d.fetchTextWithRetry(ctx, curURL, spec.PageURL, headersWithReferer(headers, spec.PageURL))
		if err != nil {
			return err
		}
		parsed := ParseViewerPage(htmlStr, curURL)
		if parsed.ImageURL == "" {
			break
		}

		curHeaders := headersWithReferer(headers, curURL)
		chosenURL := parsed.ImageURL
		var imgData []byte
		if spec.PreferOriginalImage && parsed.OriginalImageURL != "" {
			if origData, oErr := d.fetchImageOnce(ctx, parsed.OriginalImageURL, spec.PageURL, curHeaders); oErr == nil {
				imgData = origData
				chosenURL = parsed.OriginalImageURL
			}
		}
		if len(imgData) == 0 {
			imgData, err = d.fetchImageWithRetry(ctx, parsed.ImageURL, spec.PageURL, curHeaders)
		}
		if err != nil {
			if ctx.Err() != nil {
				return ctx.Err()
			}
			if parsed.ReloadToken != "" {
				reloadURL := AppendQueryParam(curURL, "nl", parsed.ReloadToken)
				_ = sleepCtx(ctx, minDuration(time.Duration(spec.RequestDelayMs)*time.Millisecond, time.Second))
				retryHTML, rErr := d.fetchTextWithRetry(ctx, reloadURL, spec.PageURL, headersWithReferer(headers, spec.PageURL))
				if rErr == nil {
					retryParsed := ParseViewerPage(retryHTML, reloadURL)
					if retryParsed.ImageURL != "" {
						chosenURL = retryParsed.ImageURL
						imgData, err = d.fetchImageWithRetry(ctx, retryParsed.ImageURL, spec.PageURL, headersWithReferer(headers, reloadURL))
					}
				}
			}
			if err != nil {
				return err
			}
		}

		if _, err := writePageAtomically(pagesDir, nextIndex, imgData, extHintFromURL(chosenURL)); err != nil {
			return err
		}
		accBytes += int64(len(imgData))
		nextIndex++
		if parsed.NextPageURL != "" && !visited[parsed.NextPageURL] {
			nextPageURL = parsed.NextPageURL
		} else {
			nextPageURL = ""
		}
		saveSingleState(statePath, nextIndex, nextPageURL, visitedOrder)
		if onProgress != nil {
			estTotal := spec.MaxPages
			if nextPageURL == "" {
				estTotal = nextIndex
			}
			onProgress(DownloadProgress{
				CompletedPages:   nextIndex,
				TotalPages:       estTotal,
				DownloadedBytes:  accBytes,
				SpeedBytesPerSec: computeSpeed(accBytes, startTime),
				StageDetail:      fmt.Sprintf("单页跟随已抓取 %d 页", nextIndex),
			})
		}
	}
	return nil
}

type rateLimitError struct{ msg string }

func (e rateLimitError) Error() string { return e.msg }

const (
	imageAttemptTimeout = 60 * time.Second
	htmlAttemptTimeout  = 45 * time.Second
	defaultComicUA      = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
)

func (d *Downloader) fetchImageOnce(ctx context.Context, rawURL, pageURL string, headers map[string]string) ([]byte, error) {
	reqCtx, cancel := context.WithTimeout(ctx, imageAttemptTimeout)
	defer cancel()
	req, err := buildRequest(reqCtx, rawURL, pageURL, headers, true)
	if err != nil {
		return nil, err
	}
	resp, err := d.client.Do(req)
	if err != nil {
		return nil, err
	}
	body, rErr := io.ReadAll(io.LimitReader(resp.Body, 40*1024*1024))
	_ = resp.Body.Close()
	if resp.StatusCode == http.StatusTooManyRequests || resp.StatusCode == http.StatusServiceUnavailable {
		return nil, rateLimitError{msg: fmt.Sprintf("HTTP %d", resp.StatusCode)}
	}
	if resp.StatusCode == http.StatusUnauthorized || resp.StatusCode == http.StatusForbidden || resp.StatusCode == http.StatusGone || resp.StatusCode == http.StatusNotFound {
		return nil, &m3u8.UpstreamHTTPError{StatusCode: resp.StatusCode, URL: rawURL}
	}
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return nil, fmt.Errorf("HTTP %d (%s)", resp.StatusCode, rawURL)
	}
	if rErr != nil {
		return nil, rErr
	}
	ct := strings.ToLower(resp.Header.Get("Content-Type"))
	if strings.Contains(ct, "image/svg") || strings.HasPrefix(strings.ToLower(strings.TrimSpace(string(body[:minInt(len(body), 64)]))), "<svg") {
		return nil, errors.New("skipped SVG vector icon (not a raster comic page)")
	}
	if strings.Contains(ct, "text/html") && len(body) < 256*1024 {
		return nil, errors.New("server returned HTML instead of image (rate limited or hotlink blocked)")
	}
	if len(body) < 64 {
		return nil, fmt.Errorf("image payload too small (%d B)", len(body))
	}
	return body, nil
}

func (d *Downloader) fetchImageWithRetry(ctx context.Context, rawURL, pageURL string, headers map[string]string) ([]byte, error) {
	var lastErr error
	for attempt := 0; attempt < 4; attempt++ {
		body, err := d.fetchImageOnce(ctx, rawURL, pageURL, headers)
		if err == nil {
			return body, nil
		}
		var httpErr *m3u8.UpstreamHTTPError
		if errors.As(err, &httpErr) {
			return nil, err
		}
		if ctx.Err() != nil {
			return nil, ctx.Err()
		}
		lastErr = err
		if attempt < 3 {
			backoff := time.Duration(500*(1<<attempt)) * time.Millisecond
			if _, isRL := err.(rateLimitError); isRL {
				backoff = time.Duration(2500*(attempt+1)) * time.Millisecond
			}
			if sErr := sleepCtx(ctx, backoff); sErr != nil {
				return nil, sErr
			}
		}
	}
	return nil, lastErr
}

func (d *Downloader) fetchTextWithRetry(ctx context.Context, rawURL, pageURL string, headers map[string]string) (string, error) {
	var lastErr error
	for attempt := 0; attempt < 4; attempt++ {
		reqCtx, cancel := context.WithTimeout(ctx, htmlAttemptTimeout)
		req, err := buildRequest(reqCtx, rawURL, pageURL, headers, false)
		if err != nil {
			cancel()
			return "", err
		}
		resp, err := d.client.Do(req)
		if err == nil {
			body, rErr := io.ReadAll(io.LimitReader(resp.Body, 8*1024*1024))
			_ = resp.Body.Close()
			cancel()
			if resp.StatusCode == http.StatusTooManyRequests || resp.StatusCode == http.StatusServiceUnavailable {
				err = rateLimitError{msg: fmt.Sprintf("HTTP %d", resp.StatusCode)}
			} else if resp.StatusCode == http.StatusUnauthorized || resp.StatusCode == http.StatusForbidden || resp.StatusCode == http.StatusGone || resp.StatusCode == http.StatusNotFound {
				return "", &m3u8.UpstreamHTTPError{StatusCode: resp.StatusCode, URL: rawURL}
			} else if resp.StatusCode < 200 || resp.StatusCode >= 300 {
				err = fmt.Errorf("HTTP %d (%s)", resp.StatusCode, rawURL)
			} else if rErr != nil {
				err = rErr
			} else {
				return string(body), nil
			}
		} else {
			cancel()
		}
		if ctx.Err() != nil {
			return "", ctx.Err()
		}
		lastErr = err
		if attempt < 3 {
			backoff := time.Duration(600*(1<<attempt)) * time.Millisecond
			if _, isRL := err.(rateLimitError); isRL {
				backoff = time.Duration(3000*(attempt+1)) * time.Millisecond
			}
			if sErr := sleepCtx(ctx, backoff); sErr != nil {
				return "", sErr
			}
		}
	}
	return "", lastErr
}

var skippedHeaders = map[string]bool{
	"host":                      true,
	"content-length":            true,
	"connection":                true,
	"keep-alive":                true,
	"proxy-connection":          true,
	"transfer-encoding":         true,
	"upgrade":                   true,
	"te":                        true,
	"accept":                    true,
	"accept-encoding":           true,
	"upgrade-insecure-requests": true,
	"range":                     true,
	"if-range":                  true,
	"if-modified-since":         true,
	"if-none-match":             true,
	"origin":                    true,
	"priority":                  true,
}

func buildRequest(ctx context.Context, rawURL, pageURL string, headers map[string]string, isImage bool) (*http.Request, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, rawURL, nil)
	if err != nil {
		return nil, err
	}
	hasUA := false
	for k, v := range headers {
		key := strings.TrimSpace(k)
		if key == "" || strings.HasPrefix(key, ":") || strings.TrimSpace(v) == "" {
			continue
		}
		lower := strings.ToLower(key)
		if skippedHeaders[lower] || strings.HasPrefix(lower, "sec-fetch-") || strings.HasPrefix(lower, "sec-ch-") {
			continue
		}
		if lower == "cookie" && !shouldForwardCookie(rawURL, pageURL) {
			continue
		}
		if lower == "user-agent" {
			hasUA = true
		}
		req.Header.Set(key, v)
	}
	if !hasUA {
		req.Header.Set("User-Agent", defaultComicUA)
	}
	if isImage {
		req.Header.Set("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
	} else {
		req.Header.Set("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
	}
	return req, nil
}

func shouldForwardCookie(targetURL, pageURL string) bool {
	if strings.TrimSpace(pageURL) == "" {
		return true
	}
	tu, err1 := url.Parse(targetURL)
	pu, err2 := url.Parse(pageURL)
	if err1 != nil || err2 != nil {
		return false
	}
	th := strings.ToLower(strings.TrimSuffix(tu.Hostname(), "."))
	ph := strings.ToLower(strings.TrimSuffix(pu.Hostname(), "."))
	if th == "" || ph == "" {
		return false
	}
	if th == ph {
		return true
	}
	if net.ParseIP(th) != nil || net.ParseIP(ph) != nil {
		return false
	}
	return registrableSite(th) == registrableSite(ph)
}

func registrableSite(host string) string {
	parts := strings.Split(host, ".")
	if len(parts) <= 2 {
		return host
	}
	secondLast := parts[len(parts)-2]
	if len(parts) >= 3 && (secondLast == "co" || secondLast == "com" || secondLast == "net" || secondLast == "org" || secondLast == "edu" || secondLast == "gov") {
		return strings.Join(parts[len(parts)-3:], ".")
	}
	return strings.Join(parts[len(parts)-2:], ".")
}

func headersWithReferer(base map[string]string, referer string) map[string]string {
	out := make(map[string]string, len(base)+1)
	for k, v := range base {
		if !strings.EqualFold(k, "referer") {
			out[k] = v
		}
	}
	if referer != "" {
		out["Referer"] = referer
	}
	return out
}

func writePageAtomically(pagesDir string, index int, data []byte, hintExt string) (string, error) {
	ext := DetectImageExtension(data, hintExt)
	name := fmt.Sprintf("%05d.%s", index, ext)
	target := filepath.Join(pagesDir, name)
	part := target + ".part"
	if err := os.WriteFile(part, data, 0o644); err != nil {
		return "", err
	}
	if err := os.Rename(part, target); err != nil {
		_ = os.Remove(part)
		return "", err
	}
	return target, nil
}

func findExistingPage(pagesDir string, index int) string {
	prefix := fmt.Sprintf("%05d.", index)
	entries, err := os.ReadDir(pagesDir)
	if err != nil {
		return ""
	}
	for _, e := range entries {
		if e.IsDir() {
			continue
		}
		name := e.Name()
		if strings.HasPrefix(name, prefix) && !strings.HasSuffix(name, ".part") {
			if fi, err := e.Info(); err == nil && fi.Size() > 64 {
				return filepath.Join(pagesDir, name)
			}
		}
	}
	return ""
}

func collectOrderedPages(pagesDir string) ([]string, error) {
	entries, err := os.ReadDir(pagesDir)
	if err != nil {
		return nil, err
	}
	names := make([]string, 0, len(entries))
	for _, e := range entries {
		if e.IsDir() {
			continue
		}
		name := e.Name()
		if strings.HasSuffix(name, ".part") || !IsImageEntryName(name) {
			continue
		}
		if fi, err := e.Info(); err == nil && fi.Size() > 64 {
			names = append(names, name)
		}
	}
	sort.Slice(names, func(i, j int) bool {
		return NaturalLess(names[i], names[j])
	})
	paths := make([]string, len(names))
	for i, n := range names {
		paths[i] = filepath.Join(pagesDir, n)
	}
	return paths, nil
}

func extHintFromURL(rawURL string) string {
	u := strings.SplitN(strings.SplitN(rawURL, "?", 2)[0], "#", 2)[0]
	return strings.TrimPrefix(filepath.Ext(u), ".")
}

func computeSpeed(bytes int64, start time.Time) int64 {
	sec := time.Since(start).Seconds()
	if sec < 0.25 {
		sec = 0.25
	}
	return int64(float64(bytes) / sec)
}

func saveSingleState(path string, nextIdx int, nextURL string, visited []string) {
	b, err := json.Marshal(singleState{
		NextIndex:   nextIdx,
		NextPageURL: nextURL,
		Visited:     visited,
	})
	if err == nil {
		_ = os.WriteFile(path, b, 0o644)
	}
}

func sleepCtx(ctx context.Context, d time.Duration) error {
	if d <= 0 {
		return nil
	}
	t := time.NewTimer(d)
	defer t.Stop()
	select {
	case <-ctx.Done():
		return ctx.Err()
	case <-t.C:
		return nil
	}
}

func maxInt(a, b int) int {
	if a > b {
		return a
	}
	return b
}

func minInt(a, b int) int {
	if a < b {
		return a
	}
	return b
}

func minDuration(a, b time.Duration) time.Duration {
	if a < b {
		return a
	}
	return b
}
