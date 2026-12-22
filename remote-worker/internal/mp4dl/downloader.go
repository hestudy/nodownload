package mp4dl

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"github.com/nodownload/remote-worker/internal/m3u8"
)

type Progress struct {
	DownloadedBytes  int64
	TotalBytes       int64
	SpeedBytesPerSec int64
}

type Downloader struct {
	Client  *http.Client
	Threads int
}

func NewDownloader(client *http.Client, threads int) *Downloader {
	if threads < 1 {
		threads = 4
	}
	return &Downloader{
		Client:  client,
		Threads: threads,
	}
}

type chunkState struct {
	Start   int64 `json:"start"`
	End     int64 `json:"end"`
	Written int64 `json:"written"`
}

type downloadState struct {
	TotalBytes int64        `json:"totalBytes"`
	Chunks     []chunkState `json:"chunks"`
}

func (d *Downloader) Download(
	ctx context.Context,
	rawURL string,
	headers map[string]string,
	targetFile string,
	workDir string,
	onProgress func(Progress),
) (int64, error) {
	if err := os.MkdirAll(workDir, 0o755); err != nil {
		return 0, err
	}
	if err := os.MkdirAll(filepath.Dir(targetFile), 0o755); err != nil {
		return 0, err
	}

	partFile := filepath.Join(workDir, "video.part")
	stateFile := filepath.Join(workDir, "mp4_state.json")

	totalBytes, supportsRange, err := d.probe(ctx, rawURL, headers)
	if err != nil {
		return 0, err
	}

	const minMultiChunkBytes = 2 * 1024 * 1024
	if supportsRange && totalBytes >= minMultiChunkBytes && d.Threads > 1 {
		if err := d.downloadMulti(ctx, rawURL, headers, partFile, stateFile, totalBytes, onProgress); err != nil {
			return 0, err
		}
	} else {
		written, err := d.downloadSingle(ctx, rawURL, headers, partFile, totalBytes, supportsRange, onProgress)
		if err != nil {
			return 0, err
		}
		if totalBytes <= 0 {
			totalBytes = written
		}
	}

	_ = os.Remove(stateFile)
	if err := os.Rename(partFile, targetFile); err != nil {
		return 0, err
	}
	return totalBytes, nil
}

func (d *Downloader) probe(ctx context.Context, rawURL string, headers map[string]string) (int64, bool, error) {
	// Probe with Range: bytes=0-0 (most reliable across CDNs that reject HEAD)
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, rawURL, nil)
	if err != nil {
		return -1, false, err
	}
	m3u8.ApplySafeHeaders(req, headers)
	req.Header.Set("Range", "bytes=0-0")

	resp, err := d.Client.Do(req)
	if err != nil {
		return -1, false, err
	}
	defer resp.Body.Close()
	_, _ = io.CopyN(io.Discard, resp.Body, 64)

	if resp.StatusCode == http.StatusPartialContent {
		cr := resp.Header.Get("Content-Range")
		if slash := strings.LastIndexByte(cr, '/'); slash >= 0 {
			totalStr := strings.TrimSpace(cr[slash+1:])
			if totalStr != "*" {
				if total, pErr := strconv.ParseInt(totalStr, 10, 64); pErr == nil && total > 0 {
					return total, true, nil
				}
			}
		}
	}

	if resp.StatusCode == http.StatusOK {
		supportsRange := strings.EqualFold(strings.TrimSpace(resp.Header.Get("Accept-Ranges")), "bytes")
		return resp.ContentLength, supportsRange, nil
	}

	if resp.StatusCode == http.StatusRequestedRangeNotSatisfiable {
		// Fall back to HEAD/GET without Range
		return d.probeHead(ctx, rawURL, headers)
	}

	return -1, false, &m3u8.UpstreamHTTPError{StatusCode: resp.StatusCode, URL: rawURL}
}

func (d *Downloader) probeHead(ctx context.Context, rawURL string, headers map[string]string) (int64, bool, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodHead, rawURL, nil)
	if err != nil {
		return -1, false, err
	}
	m3u8.ApplySafeHeaders(req, headers)
	resp, err := d.Client.Do(req)
	if err != nil {
		return -1, false, err
	}
	defer resp.Body.Close()
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return -1, false, &m3u8.UpstreamHTTPError{StatusCode: resp.StatusCode, URL: rawURL}
	}
	supportsRange := strings.EqualFold(strings.TrimSpace(resp.Header.Get("Accept-Ranges")), "bytes")
	return resp.ContentLength, supportsRange, nil
}

func (d *Downloader) downloadMulti(
	ctx context.Context,
	rawURL string,
	headers map[string]string,
	partFile string,
	stateFile string,
	totalBytes int64,
	onProgress func(Progress),
) error {
	st := loadOrInitState(stateFile, partFile, totalBytes, d.Threads)

	f, err := os.OpenFile(partFile, os.O_CREATE|os.O_RDWR, 0o644)
	if err != nil {
		return err
	}
	defer f.Close()

	if fi, err := f.Stat(); err == nil && fi.Size() != totalBytes {
		if err := f.Truncate(totalBytes); err != nil {
			return err
		}
	}

	var alreadyDone int64
	for _, c := range st.Chunks {
		alreadyDone += c.Written
	}

	var downloaded atomic.Int64
	downloaded.Store(alreadyDone)
	var newlyDownloaded atomic.Int64
	startTime := time.Now()
	var lastReportNs atomic.Int64
	var stateMu sync.Mutex
	var lastPersistNs atomic.Int64

	persistState := func(force bool) {
		nowNs := time.Now().UnixNano()
		prev := lastPersistNs.Load()
		if !force && nowNs-prev < int64(500*time.Millisecond) {
			return
		}
		if force || lastPersistNs.CompareAndSwap(prev, nowNs) {
			stateMu.Lock()
			data, err := json.Marshal(st)
			stateMu.Unlock()
			if err == nil {
				tmp := stateFile + ".tmp"
				if os.WriteFile(tmp, data, 0o644) == nil {
					_ = os.Rename(tmp, stateFile)
				}
			}
		}
	}

	report := func(force bool) {
		if onProgress == nil {
			return
		}
		nowNs := time.Now().UnixNano()
		prev := lastReportNs.Load()
		if !force && nowNs-prev < int64(250*time.Millisecond) {
			return
		}
		if force || lastReportNs.CompareAndSwap(prev, nowNs) {
			elapsed := time.Since(startTime).Seconds()
			if elapsed < 0.25 {
				elapsed = 0.25
			}
			speed := int64(float64(newlyDownloaded.Load()) / elapsed)
			onProgress(Progress{
				DownloadedBytes:  downloaded.Load(),
				TotalBytes:       totalBytes,
				SpeedBytesPerSec: speed,
			})
		}
	}

	ctx, cancel := context.WithCancel(ctx)
	defer cancel()

	var wg sync.WaitGroup
	var firstErr error
	var errOnce sync.Once
	setErr := func(e error) {
		errOnce.Do(func() {
			firstErr = e
			cancel()
		})
	}

	for idx := range st.Chunks {
		chunkIdx := idx
		wg.Add(1)
		go func() {
			defer wg.Done()
			const maxRetries = 5
			buf := make([]byte, 32*1024)

			for attempt := 0; attempt < maxRetries; attempt++ {
				if ctx.Err() != nil {
					return
				}
				stateMu.Lock()
				c := st.Chunks[chunkIdx]
				stateMu.Unlock()

				chunkLen := c.End - c.Start + 1
				if c.Written >= chunkLen {
					return
				}

				rangeStart := c.Start + c.Written
				req, err := http.NewRequestWithContext(ctx, http.MethodGet, rawURL, nil)
				if err != nil {
					setErr(err)
					return
				}
				m3u8.ApplySafeHeaders(req, headers)
				req.Header.Set("Range", fmt.Sprintf("bytes=%d-%d", rangeStart, c.End))

				resp, err := d.Client.Do(req)
				if err != nil {
					if ctx.Err() != nil {
						return
					}
					if attempt == maxRetries-1 {
						setErr(err)
						return
					}
					sleepCtx(ctx, time.Duration(300*(1<<attempt))*time.Millisecond)
					continue
				}

				if resp.StatusCode != http.StatusPartialContent && resp.StatusCode != http.StatusOK {
					resp.Body.Close()
					httpErr := &m3u8.UpstreamHTTPError{StatusCode: resp.StatusCode, URL: rawURL}
					if resp.StatusCode == http.StatusForbidden || resp.StatusCode == http.StatusUnauthorized || resp.StatusCode == http.StatusGone || attempt == maxRetries-1 {
						setErr(httpErr)
						return
					}
					sleepCtx(ctx, time.Duration(300*(1<<attempt))*time.Millisecond)
					continue
				}

				writeOffset := rangeStart
				remaining := c.End - rangeStart + 1
				readErr := func() error {
					defer resp.Body.Close()
					for remaining > 0 {
						if ctx.Err() != nil {
							return ctx.Err()
						}
						toRead := len(buf)
						if int64(toRead) > remaining {
							toRead = int(remaining)
						}
						n, rErr := resp.Body.Read(buf[:toRead])
						if n > 0 {
							if _, wErr := f.WriteAt(buf[:n], writeOffset); wErr != nil {
								return wErr
							}
							writeOffset += int64(n)
							remaining -= int64(n)
							stateMu.Lock()
							st.Chunks[chunkIdx].Written += int64(n)
							stateMu.Unlock()
							downloaded.Add(int64(n))
							newlyDownloaded.Add(int64(n))
							report(false)
							persistState(false)
						}
						if rErr != nil {
							if errors.Is(rErr, io.EOF) {
								if remaining == 0 {
									return nil
								}
								return io.ErrUnexpectedEOF
							}
							return rErr
						}
					}
					return nil
				}()

				if readErr == nil {
					persistState(true)
					return
				}
				if ctx.Err() != nil {
					persistState(true)
					return
				}
				if attempt == maxRetries-1 {
					persistState(true)
					setErr(readErr)
					return
				}
				sleepCtx(ctx, time.Duration(300*(1<<attempt))*time.Millisecond)
			}
		}()
	}

	wg.Wait()
	persistState(true)
	if firstErr != nil {
		return firstErr
	}
	if err := ctx.Err(); err != nil {
		return err
	}
	report(true)
	return nil
}

func (d *Downloader) downloadSingle(
	ctx context.Context,
	rawURL string,
	headers map[string]string,
	partFile string,
	totalBytes int64,
	supportsRange bool,
	onProgress func(Progress),
) (int64, error) {
	var existing int64
	if supportsRange {
		if fi, err := os.Stat(partFile); err == nil && fi.Size() > 0 {
			if totalBytes <= 0 || fi.Size() < totalBytes {
				existing = fi.Size()
			} else if totalBytes > 0 && fi.Size() == totalBytes {
				return totalBytes, nil
			}
		}
	}

	req, err := http.NewRequestWithContext(ctx, http.MethodGet, rawURL, nil)
	if err != nil {
		return 0, err
	}
	m3u8.ApplySafeHeaders(req, headers)
	if existing > 0 {
		req.Header.Set("Range", fmt.Sprintf("bytes=%d-", existing))
	}

	resp, err := d.Client.Do(req)
	if err != nil {
		return 0, err
	}
	defer resp.Body.Close()

	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return 0, &m3u8.UpstreamHTTPError{StatusCode: resp.StatusCode, URL: rawURL}
	}

	appendMode := existing > 0 && resp.StatusCode == http.StatusPartialContent
	if !appendMode {
		existing = 0
		if totalBytes <= 0 && resp.ContentLength > 0 {
			totalBytes = resp.ContentLength
		}
	} else if totalBytes <= 0 && resp.ContentLength > 0 {
		totalBytes = existing + resp.ContentLength
	}

	flags := os.O_CREATE | os.O_WRONLY
	if appendMode {
		flags |= os.O_APPEND
	} else {
		flags |= os.O_TRUNC
	}
	f, err := os.OpenFile(partFile, flags, 0o644)
	if err != nil {
		return 0, err
	}
	defer f.Close()

	buf := make([]byte, 32*1024)
	downloaded := existing
	var newly int64
	startTime := time.Now()
	lastReport := time.Now()

	for {
		if ctx.Err() != nil {
			return downloaded, ctx.Err()
		}
		n, rErr := resp.Body.Read(buf)
		if n > 0 {
			if _, wErr := f.Write(buf[:n]); wErr != nil {
				return downloaded, wErr
			}
			downloaded += int64(n)
			newly += int64(n)
			if onProgress != nil && time.Since(lastReport) >= 250*time.Millisecond {
				lastReport = time.Now()
				elapsed := time.Since(startTime).Seconds()
				if elapsed < 0.25 {
					elapsed = 0.25
				}
				onProgress(Progress{
					DownloadedBytes:  downloaded,
					TotalBytes:       totalBytes,
					SpeedBytesPerSec: int64(float64(newly) / elapsed),
				})
			}
		}
		if rErr != nil {
			if errors.Is(rErr, io.EOF) {
				break
			}
			return downloaded, rErr
		}
	}

	if onProgress != nil {
		elapsed := time.Since(startTime).Seconds()
		if elapsed < 0.25 {
			elapsed = 0.25
		}
		onProgress(Progress{
			DownloadedBytes:  downloaded,
			TotalBytes:       totalBytes,
			SpeedBytesPerSec: int64(float64(newly) / elapsed),
		})
	}
	return downloaded, nil
}

func loadOrInitState(stateFile, partFile string, totalBytes int64, threads int) *downloadState {
	if fi, err := os.Stat(partFile); err == nil && fi.Size() == totalBytes {
		if raw, err := os.ReadFile(stateFile); err == nil {
			var st downloadState
			if json.Unmarshal(raw, &st) == nil && st.TotalBytes == totalBytes && len(st.Chunks) > 0 {
				valid := true
				for _, c := range st.Chunks {
					if c.Start < 0 || c.End < c.Start || c.Written < 0 || c.Written > (c.End-c.Start+1) {
						valid = false
						break
					}
				}
				if valid {
					return &st
				}
			}
		}
	}

	if threads < 1 {
		threads = 1
	}
	chunkSize := totalBytes / int64(threads)
	chunks := make([]chunkState, 0, threads)
	var offset int64
	for i := 0; i < threads; i++ {
		end := offset + chunkSize - 1
		if i == threads-1 || end >= totalBytes {
			end = totalBytes - 1
		}
		if offset <= end {
			chunks = append(chunks, chunkState{Start: offset, End: end})
		}
		offset = end + 1
		if offset >= totalBytes {
			break
		}
	}
	return &downloadState{
		TotalBytes: totalBytes,
		Chunks:     chunks,
	}
}

func sleepCtx(ctx context.Context, d time.Duration) {
	if d > 4*time.Second {
		d = 4 * time.Second
	}
	t := time.NewTimer(d)
	defer t.Stop()
	select {
	case <-t.C:
	case <-ctx.Done():
	}
}
