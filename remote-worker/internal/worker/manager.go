package worker

import (
	"context"
	"crypto/sha1"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"log"
	"net/http"
	"os"
	"path/filepath"
	"runtime"
	"sort"
	"strings"
	"sync"
	"time"

	"github.com/nodownload/remote-worker/internal/m3u8"
	"github.com/nodownload/remote-worker/internal/mp4dl"
	"github.com/nodownload/remote-worker/internal/remux"
	"github.com/nodownload/remote-worker/internal/vaultcrypto"
)

const (
	Version              = "1.7.5"
	minDiskBufferBytes   = 64 * 1024 * 1024
	minUnknownSpaceBytes = 128 * 1024 * 1024
)

type Config struct {
	OutputDir          string
	WorkDir            string
	RequireMount       string
	M3u8Concurrency    int
	Mp4Threads         int
	MaxConcurrentTasks int
	FFmpegPath         string
	HTTPClient         *http.Client
	AutoRetryDelays    []time.Duration
}

type Manager struct {
	cfg        Config
	httpClient *http.Client
	remuxer    *remux.Remuxer

	mu                sync.RWMutex
	vaultMu           sync.Mutex
	wg                sync.WaitGroup
	tasks             []*RemoteTask
	files             map[string]*RemoteFile
	runningCancel     map[string]context.CancelFunc
	retryCancel       map[string]context.CancelFunc
	autoRetryCount    map[string]int
	autoRetryDelays   []time.Duration
	vaultKeys         map[string][]byte // RAM-only per-task vault keys; never persisted to disk
	vaultTitles       map[string]string // RAM-only real titles for active private tasks
	importProgress    map[string]*VaultImportProgress
	taskSem           chan struct{}

	tasksStorePath string
	filesStorePath string
	thumbsDir      string
	rootCtx        context.Context
	rootCancel     context.CancelFunc
}

func NewManager(cfg Config) (*Manager, error) {
	if cfg.OutputDir == "" {
		return nil, errors.New("output-dir is required")
	}
	if cfg.WorkDir == "" {
		cfg.WorkDir = filepath.Join(filepath.Dir(cfg.OutputDir), ".nodownload_work")
	}
	if cfg.M3u8Concurrency < 1 {
		cfg.M3u8Concurrency = 6
	}
	if cfg.Mp4Threads < 1 {
		cfg.Mp4Threads = 4
	}
	if cfg.MaxConcurrentTasks < 1 {
		cfg.MaxConcurrentTasks = 2
	}
	client := cfg.HTTPClient
	if client == nil {
		client = &http.Client{
			Timeout: 0, // per-request timeouts handled via Transport + context
			Transport: &http.Transport{
				MaxIdleConns:          32,
				MaxIdleConnsPerHost:   12,
				IdleConnTimeout:       60 * time.Second,
				ResponseHeaderTimeout: 30 * time.Second,
			},
		}
	}

	// Only create dirs if external mount check passes (or no requireMount specified)
	if err := verifyExternalMount(cfg.RequireMount); err == nil {
		if err := os.MkdirAll(cfg.OutputDir, 0o755); err != nil {
			return nil, fmt.Errorf("create output dir: %w", err)
		}
		if err := os.MkdirAll(cfg.WorkDir, 0o755); err != nil {
			return nil, fmt.Errorf("create work dir: %w", err)
		}
	}

	retryDelays := cfg.AutoRetryDelays
	if retryDelays == nil {
		retryDelays = []time.Duration{15 * time.Second, 45 * time.Second, 120 * time.Second}
	}

	rootCtx, rootCancel := context.WithCancel(context.Background())
	m := &Manager{
		cfg:             cfg,
		httpClient:      client,
		remuxer:         remux.NewRemuxer(cfg.FFmpegPath),
		files:           make(map[string]*RemoteFile),
		runningCancel:   make(map[string]context.CancelFunc),
		retryCancel:     make(map[string]context.CancelFunc),
		autoRetryCount:  make(map[string]int),
		autoRetryDelays: retryDelays,
		vaultKeys:       make(map[string][]byte),
		vaultTitles:     make(map[string]string),
		importProgress:  make(map[string]*VaultImportProgress),
		taskSem:         make(chan struct{}, cfg.MaxConcurrentTasks),
		tasksStorePath: filepath.Join(cfg.WorkDir, "tasks.json"),
		filesStorePath: filepath.Join(cfg.WorkDir, "files.json"),
		thumbsDir:      filepath.Join(cfg.WorkDir, "thumbs"),
		rootCtx:        rootCtx,
		rootCancel:     rootCancel,
	}

	m.loadPersistedTasks()
	m.loadPersistedFiles()
	m.RefreshLibrary()
	m.cleanupOrphanWorkDirs()
	return m, nil
}

func (m *Manager) Close() {
	m.rootCancel()
	m.mu.Lock()
	for id, cancel := range m.runningCancel {
		cancel()
		delete(m.runningCancel, id)
	}
	for id, cancel := range m.retryCancel {
		cancel()
		delete(m.retryCancel, id)
	}
	for id, k := range m.vaultKeys {
		vaultcrypto.Wipe(k)
		delete(m.vaultKeys, id)
	}
	for id := range m.vaultTitles {
		delete(m.vaultTitles, id)
	}
	m.mu.Unlock()
	m.wg.Wait()
}

func (m *Manager) Health(ctx context.Context) HealthResponse {
	mountErr := verifyExternalMount(m.cfg.RequireMount)
	mountHealthy := mountErr == nil

	var freeB, totalB int64
	if mountHealthy {
		freeB, totalB, _ = diskUsage(m.cfg.OutputDir)
	}

	m.mu.RLock()
	active := 0
	for _, t := range m.tasks {
		if t.IsActive() {
			active++
		}
	}
	libCount := len(m.files)
	m.mu.RUnlock()

	resp := HealthResponse{
		Status:             "ok",
		Version:            Version,
		Arch:               runtime.GOOS + "/" + runtime.GOARCH,
		OutputDir:          m.cfg.OutputDir,
		MountHealthy:       mountHealthy,
		FreeSpaceBytes:     freeB,
		TotalSpaceBytes:    totalB,
		FFmpegAvailable:    m.remuxer.HasFFmpeg(),
		PureGoRemuxEnabled: true,
		ActiveTasks:        active,
		LibraryCount:       libCount,
	}
	if mountErr != nil {
		resp.Status = "degraded"
		resp.MountError = mountErr.Error()
	}
	if resp.FFmpegAvailable {
		resp.FFmpegVersion = m.remuxer.FFmpegVersion(ctx)
	}
	return resp
}

func (m *Manager) Enqueue(req CreateTaskRequest) (*CreateTaskResponse, error) {
	req.URL = strings.TrimSpace(req.URL)
	if req.URL == "" {
		return nil, errors.New("url is required")
	}
	if req.Type != MediaTypeMP4 && req.Type != MediaTypeM3U8 {
		if strings.Contains(strings.ToLower(req.URL), ".m3u8") || strings.HasPrefix(strings.TrimSpace(req.RawM3u8Text), "#EXTM3U") {
			req.Type = MediaTypeM3U8
		} else {
			req.Type = MediaTypeMP4
		}
	}

	if err := verifyExternalMount(m.cfg.RequireMount); err != nil {
		return nil, err
	}
	if err := os.MkdirAll(m.cfg.OutputDir, 0o755); err != nil {
		return nil, err
	}
	if err := os.MkdirAll(m.cfg.WorkDir, 0o755); err != nil {
		return nil, err
	}

	var vaultKey []byte
	if req.IsPrivate {
		k, err := decodeVaultKeyB64(req.VaultKeyB64)
		if err != nil {
			return nil, err
		}
		vaultKey = k
	}

	targetCanonical := CanonicalizeURL(req.Type, req.URL)
	m.mu.Lock()
	for _, existing := range m.tasks {
		if existing.IsActive() && existing.IsPrivate == req.IsPrivate && CanonicalizeURL(existing.Type, existing.URL) == targetCanonical {
			cp := cloneTask(existing)
			m.mu.Unlock()
			vaultcrypto.Wipe(vaultKey)
			return &CreateTaskResponse{Task: cp, AlreadyActive: true}, nil
		}
	}
	m.mu.Unlock()

	// Check free disk space
	if freeB, _, err := diskUsage(m.cfg.OutputDir); err == nil && freeB > 0 {
		required := int64(minUnknownSpaceBytes)
		if req.TotalBytes > 0 {
			mult := int64(1)
			if req.Type == MediaTypeM3U8 {
				mult = 2
			}
			required = req.TotalBytes*mult + minDiskBufferBytes
		}
		if freeB < required {
			vaultcrypto.Wipe(vaultKey)
			return nil, fmt.Errorf("insufficient disk space on router (free %d MB, need ~%d MB)", freeB/(1024*1024), required/(1024*1024))
		}
	}

	title := strings.TrimSpace(req.Title)
	if title == "" {
		title = SanitizeFileName(req.URL)
	}

	storedTitle := title
	titleEncB64 := ""
	if req.IsPrivate {
		encTitle, err := vaultcrypto.EncryptBytesGCM([]byte(title), vaultKey)
		if err != nil {
			vaultcrypto.Wipe(vaultKey)
			return nil, fmt.Errorf("encrypt private title: %w", err)
		}
		titleEncB64 = base64.StdEncoding.EncodeToString(encTitle)
		storedTitle = "私密任务"
	}

	now := time.Now().UnixMilli()
	taskID := newID()
	rawM3u8 := req.RawM3u8Text

	// Persist rawM3u8Text directly to task's work dir so single-use tokens survive retries/restarts
	if req.Type == MediaTypeM3U8 && strings.HasPrefix(strings.TrimSpace(rawM3u8), "#EXTM3U") {
		taskDir := filepath.Join(m.cfg.WorkDir, taskID)
		_ = os.MkdirAll(taskDir, 0o755)
		_ = os.WriteFile(filepath.Join(taskDir, "raw_playlist.m3u8"), []byte(rawM3u8), 0o644)
	}

	detail := "已加入远端队列"
	if req.IsPrivate {
		detail = "私密加密队列（完成后零明文落盘）"
	} else if req.AudioURL != "" {
		detail = "已加入远端队列（音视频双轨合流）"
	}

	headersCopy := make(map[string]string, len(req.Headers))
	for k, v := range req.Headers {
		headersCopy[k] = v
	}

	task := &RemoteTask{
		ID:           taskID,
		Title:        storedTitle,
		TitleEncB64:  titleEncB64,
		URL:          req.URL,
		AudioURL:     strings.TrimSpace(req.AudioURL),
		Type:         req.Type,
		Headers:      headersCopy,
		RawM3u8Text:  rawM3u8,
		HasRawM3u8:   strings.HasPrefix(strings.TrimSpace(rawM3u8), "#EXTM3U"),
		QualityLabel: strings.TrimSpace(req.QualityLabel),
		Status:       StatusQueued,
		TotalBytes:   req.TotalBytes,
		IsPrivate:    req.IsPrivate,
		StatusDetail: detail,
		CreatedAt:    now,
		UpdatedAt:    now,
	}

	m.mu.Lock()
	for _, existing := range m.tasks {
		if existing.IsActive() && existing.IsPrivate == req.IsPrivate && CanonicalizeURL(existing.Type, existing.URL) == targetCanonical {
			cp := cloneTask(existing)
			m.mu.Unlock()
			vaultcrypto.Wipe(vaultKey)
			if task.HasRawM3u8 {
				_ = os.RemoveAll(filepath.Join(m.cfg.WorkDir, taskID))
			}
			return &CreateTaskResponse{Task: cp, AlreadyActive: true}, nil
		}
	}
	if req.IsPrivate {
		m.vaultKeys[taskID] = vaultKey
		m.vaultTitles[taskID] = title
	}
	m.tasks = append([]*RemoteTask{task}, m.tasks...)
	m.persistTasksLocked()
	cp := cloneTask(task)
	m.mu.Unlock()

	m.startTask(taskID)
	return &CreateTaskResponse{Task: cp, AlreadyActive: false}, nil
}

func (m *Manager) ListTasks() []*RemoteTask {
	m.mu.RLock()
	defer m.mu.RUnlock()
	out := make([]*RemoteTask, 0, len(m.tasks))
	for _, t := range m.tasks {
		if t.IsPrivate {
			continue
		}
		cp := cloneTask(t)
		// Strip headers in list response to keep payloads small
		cp.Headers = nil
		out = append(out, cp)
	}
	return out
}

func (m *Manager) ListVaultTasks() []*RemoteTask {
	m.mu.RLock()
	defer m.mu.RUnlock()
	out := make([]*RemoteTask, 0)
	for _, t := range m.tasks {
		if !t.IsPrivate {
			continue
		}
		cp := cloneTask(t)
		cp.Headers = nil
		out = append(out, cp)
	}
	return out
}

func (m *Manager) GetTask(id string) *RemoteTask {
	m.mu.RLock()
	defer m.mu.RUnlock()
	for _, t := range m.tasks {
		if t.ID == id {
			return cloneTask(t)
		}
	}
	return nil
}

func (m *Manager) PauseTask(id string) (*RemoteTask, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	t := m.findTaskLocked(id)
	if t == nil {
		return nil, os.ErrNotExist
	}
	if cancel, ok := m.retryCancel[id]; ok {
		cancel()
		delete(m.retryCancel, id)
	}
	if cancel, ok := m.runningCancel[id]; ok {
		cancel()
		delete(m.runningCancel, id)
	}
	if t.IsActive() {
		t.Status = StatusPaused
		t.SpeedBytesPerSec = 0
		t.StatusDetail = "已暂停"
		t.UpdatedAt = time.Now().UnixMilli()
		m.persistTasksLocked()
	}
	return cloneTask(t), nil
}

func (m *Manager) ResumeOrRetryTask(id string, vaultKeyB64 string) (*RemoteTask, error) {
	if err := verifyExternalMount(m.cfg.RequireMount); err != nil {
		return nil, err
	}
	m.mu.Lock()
	t := m.findTaskLocked(id)
	if t == nil {
		m.mu.Unlock()
		return nil, os.ErrNotExist
	}
	if t.Status == StatusCompleted {
		cp := cloneTask(t)
		m.mu.Unlock()
		return cp, nil
	}
	if cancel, ok := m.retryCancel[id]; ok {
		cancel()
		delete(m.retryCancel, id)
	}
	if _, running := m.runningCancel[id]; running {
		cp := cloneTask(t)
		m.mu.Unlock()
		return cp, nil
	}

	if t.IsPrivate {
		if strings.TrimSpace(vaultKeyB64) != "" {
			k, err := decodeVaultKeyB64(vaultKeyB64)
			if err != nil {
				m.mu.Unlock()
				return nil, err
			}
			if prev, ok := m.vaultKeys[id]; ok {
				vaultcrypto.Wipe(prev)
			}
			m.vaultKeys[id] = k
			// Restore real title in RAM from encrypted titleEncB64 so router reboot resume preserves title
			if t.TitleEncB64 != "" {
				if encBytes, dErr := base64.StdEncoding.DecodeString(t.TitleEncB64); dErr == nil {
					if plain, gErr := vaultcrypto.DecryptBytesGCM(encBytes, k); gErr == nil && len(plain) > 0 {
						m.vaultTitles[id] = string(plain)
					}
				}
			}
		} else if len(m.vaultKeys[id]) != 32 {
			m.mu.Unlock()
			return nil, errors.New("私密密钥已随重启清除，请在手机端重试以重新注入密钥")
		}
	}

	delete(m.autoRetryCount, id)
	t.Status = StatusQueued
	t.ErrorKind = ErrorNone
	t.ErrorMessage = ""
	t.SpeedBytesPerSec = 0
	t.StatusDetail = ifPrivate(t.IsPrivate, "等待恢复私密断点续传", "等待恢复断点续传")
	t.UpdatedAt = time.Now().UnixMilli()
	m.persistTasksLocked()
	cp := cloneTask(t)
	m.mu.Unlock()

	m.startTask(id)
	return cp, nil
}

func (m *Manager) DeleteTask(id string) error {
	m.mu.Lock()
	idx := -1
	for i, t := range m.tasks {
		if t.ID == id {
			idx = i
			break
		}
	}
	if idx == -1 {
		m.mu.Unlock()
		return os.ErrNotExist
	}
	if cancel, ok := m.retryCancel[id]; ok {
		cancel()
		delete(m.retryCancel, id)
	}
	if cancel, ok := m.runningCancel[id]; ok {
		cancel()
		delete(m.runningCancel, id)
	}
	delete(m.autoRetryCount, id)
	if k, ok := m.vaultKeys[id]; ok {
		vaultcrypto.Wipe(k)
		delete(m.vaultKeys, id)
	}
	delete(m.vaultTitles, id)
	m.tasks = append(m.tasks[:idx], m.tasks[idx+1:]...)
	m.persistTasksLocked()
	m.mu.Unlock()

	_ = os.RemoveAll(filepath.Join(m.cfg.WorkDir, id))
	return nil
}

func (m *Manager) startTask(id string) {
	m.mu.Lock()
	t := m.findTaskLocked(id)
	if t == nil || t.Status == StatusCompleted {
		m.mu.Unlock()
		return
	}
	if _, running := m.runningCancel[id]; running {
		m.mu.Unlock()
		return
	}
	ctx, cancel := context.WithCancel(m.rootCtx)
	m.runningCancel[id] = cancel
	taskSnapshot := cloneTask(t)
	m.wg.Add(1)
	m.mu.Unlock()

	go func() {
		defer m.wg.Done()
		defer func() {
			m.mu.Lock()
			delete(m.runningCancel, id)
			m.mu.Unlock()
		}()

		// Concurrency gate
		select {
		case m.taskSem <- struct{}{}:
			defer func() { <-m.taskSem }()
		case <-ctx.Done():
			return
		}

		m.runTask(ctx, taskSnapshot)
	}()
}

func (m *Manager) runTask(ctx context.Context, task *RemoteTask) {
	m.updateTask(task.ID, func(t *RemoteTask) {
		t.Status = StatusDownloading
		t.ErrorKind = ErrorNone
		t.ErrorMessage = ""
		t.StatusDetail = "正在连接源站..."
	})

	taskWorkDir := filepath.Join(m.cfg.WorkDir, task.ID)
	_ = os.MkdirAll(taskWorkDir, 0o755)

	// Reload rawM3u8Text from disk if cleared in memory across restart
	rawM3u8 := task.RawM3u8Text
	if rawM3u8 == "" && task.Type == MediaTypeM3U8 {
		if b, err := os.ReadFile(filepath.Join(taskWorkDir, "raw_playlist.m3u8")); err == nil {
			rawM3u8 = string(b)
		}
	}

	var outputPath string
	if task.IsPrivate {
		// Private tasks never write plaintext into public OutputDir
		outputPath = filepath.Join(taskWorkDir, "private_plain.mp4")
	} else {
		outputName := m.allocateOutputFileName(task.Title)
		outputPath = filepath.Join(m.cfg.OutputDir, outputName)
	}

	var finalErr error
	var finalSize int64

	if task.Type == MediaTypeMP4 {
		dl := mp4dl.NewDownloader(m.httpClient, m.cfg.Mp4Threads)
		finalSize, finalErr = dl.Download(ctx, task.URL, task.Headers, outputPath, taskWorkDir, func(p mp4dl.Progress) {
			m.updateTask(task.ID, func(t *RemoteTask) {
				t.Status = StatusDownloading
				t.DownloadedBytes = p.DownloadedBytes
				if p.TotalBytes > 0 {
					t.TotalBytes = p.TotalBytes
					t.Progress = clampFloat(float64(p.DownloadedBytes)/float64(p.TotalBytes), 0, 0.96)
				}
				t.SpeedBytesPerSec = p.SpeedBytesPerSec
				t.StatusDetail = ifPrivate(task.IsPrivate, "私密下载中", "正在下载 MP4")
			})
		})
		// Ensure moov box precedes mdat so remote HTTP Range playback starts and seeks cleanly
		if finalErr == nil {
			if fsErr := remux.MakeFaststart(outputPath, outputPath); fsErr != nil {
				log.Printf("WARN task %s: faststart moov relocation skipped (%v); remote playback may seek slower", task.ID, fsErr)
			}
		}
	} else {
		finalSize, finalErr = m.runM3u8Task(ctx, task, rawM3u8, taskWorkDir, outputPath)
	}

	if finalErr != nil {
		if errors.Is(finalErr, context.Canceled) || ctx.Err() != nil {
			// Already marked paused or shutting down
			return
		}
		errKind := classifyError(finalErr)
		if errKind == ErrorNetwork && m.scheduleAutoRetryIfEligible(task.ID, task.IsPrivate, finalErr) {
			return
		}
		m.updateTask(task.ID, func(t *RemoteTask) {
			t.Status = StatusFailed
			t.SpeedBytesPerSec = 0
			t.ErrorKind = errKind
			t.ErrorMessage = finalErr.Error()
			if errKind == ErrorAuthOrIPBlocked {
				t.StatusDetail = "源站拒绝访问（可能绑定手机 IP，可回退本机下载）"
			} else {
				t.StatusDetail = "下载失败（已保留分片，点击可断点重试）"
			}
		})
		return
	}

	m.mu.Lock()
	delete(m.autoRetryCount, task.ID)
	m.mu.Unlock()

	if task.IsPrivate {
		m.updateTask(task.ID, func(t *RemoteTask) {
			t.Status = StatusRemuxing
			t.Progress = 0.96
			t.SpeedBytesPerSec = 0
			t.StatusDetail = "正在 AES-256-CTR 加密入库..."
		})
		m.mu.Lock()
		var localKey []byte
		if rawKey := m.vaultKeys[task.ID]; len(rawKey) == 32 {
			localKey = make([]byte, 32)
			copy(localKey, rawKey)
		}
		realTitle := m.vaultTitles[task.ID]
		m.mu.Unlock()
		defer vaultcrypto.Wipe(localKey)
		if len(localKey) != 32 {
			_ = os.RemoveAll(taskWorkDir)
			m.updateTask(task.ID, func(t *RemoteTask) {
				t.Status = StatusFailed
				t.ErrorKind = ErrorUnknown
				t.ErrorMessage = "私密密钥已随重启清除，请从手机重新提交"
				t.StatusDetail = "加密失败"
			})
			return
		}
		if realTitle == "" {
			realTitle = "私密视频"
		}
		vf, encErr := m.EncryptMp4ToVaultWithProgress(outputPath, realTitle, localKey, func(done, total int64) {
			if total <= 0 {
				return
			}
			frac := clampFloat(float64(done)/float64(total), 0, 1)
			pct := int(frac * 100)
			m.updateTask(task.ID, func(t *RemoteTask) {
				t.Status = StatusRemuxing
				t.Progress = 0.96 + frac*0.035
				t.StatusDetail = fmt.Sprintf("正在 AES-256-CTR 加密入库 (%d%%)...", pct)
			})
		})
		// Wipe RAM key immediately after encryption
		m.mu.Lock()
		if k, ok := m.vaultKeys[task.ID]; ok {
			vaultcrypto.Wipe(k)
			delete(m.vaultKeys, task.ID)
		}
		delete(m.vaultTitles, task.ID)
		m.mu.Unlock()
		_ = os.RemoveAll(taskWorkDir)

		if encErr != nil {
			m.updateTask(task.ID, func(t *RemoteTask) {
				t.Status = StatusFailed
				t.ErrorKind = ErrorRemux
				t.ErrorMessage = encErr.Error()
				t.StatusDetail = "私密加密入库失败"
			})
			return
		}

		m.updateTask(task.ID, func(t *RemoteTask) {
			t.Status = StatusCompleted
			t.Progress = 1.0
			t.DownloadedBytes = finalSize
			t.TotalBytes = finalSize
			t.SpeedBytesPerSec = 0
			t.ErrorKind = ErrorNone
			t.ErrorMessage = ""
			t.OutputFileID = vf.ID
			t.OutputFileName = ""
			t.StatusDetail = "已加密存入软路由私密空间"
		})
		return
	}

	// Register public output file in library
	rf := m.registerCompletedFile(task.Title, outputPath, finalSize)
	_ = os.RemoveAll(taskWorkDir)

	m.updateTask(task.ID, func(t *RemoteTask) {
		t.Status = StatusCompleted
		t.Progress = 1.0
		t.DownloadedBytes = rf.SizeBytes
		t.TotalBytes = rf.SizeBytes
		t.SpeedBytesPerSec = 0
		t.ErrorKind = ErrorNone
		t.ErrorMessage = ""
		t.OutputFileID = rf.ID
		t.OutputFileName = rf.FileName
		t.StatusDetail = "已完成（已存至软路由）"
	})
}

func (m *Manager) runM3u8Task(
	ctx context.Context,
	task *RemoteTask,
	rawM3u8 string,
	taskWorkDir string,
	outputPath string,
) (int64, error) {
	dl := m3u8.NewDownloader(m.httpClient, m.cfg.M3u8Concurrency)
	cacheFile := filepath.Join(taskWorkDir, "playlist.m3u8")

	playlist, err := dl.ResolveMediaPlaylist(ctx, task.URL, rawM3u8, task.Headers, cacheFile)
	if err != nil {
		return 0, fmt.Errorf("resolve M3U8: %w", err)
	}
	if playlist.IsLiveStream {
		return 0, errors.New("暂不支持录制实时直播流")
	}

	adRes := m3u8.FilterDiscontinuityAds(playlist)
	playlist = adRes.Playlist

	m.updateTask(task.ID, func(t *RemoteTask) {
		t.TotalSegments = len(playlist.Segments)
		t.IsAesEncrypted = playlist.HasAesEncryption()
		t.IsFmp4 = playlist.IsFmp4()
		if adRes.RemovedSegmentCount > 0 {
			t.StatusDetail = fmt.Sprintf("已过滤 %d 个插播广告分片，下载中...", adRes.RemovedSegmentCount)
		} else {
			t.StatusDetail = fmt.Sprintf("正在下载 M3U8（共 %d 分片）", len(playlist.Segments))
		}
	})

	videoSegDir := filepath.Join(taskWorkDir, "video_segs")
	hasSeparateAudio := task.AudioURL != ""
	videoWeight := 0.90
	if hasSeparateAudio {
		videoWeight = 0.78
	}

	videoRes, err := dl.Download(ctx, playlist, task.Headers, videoSegDir, func(p m3u8.DownloadProgress) {
		m.updateTask(task.ID, func(t *RemoteTask) {
			t.Status = StatusDownloading
			t.CompletedSegments = p.CompletedSegments
			t.TotalSegments = p.TotalSegments
			t.DownloadedBytes = p.DownloadedBytes
			t.SpeedBytesPerSec = p.SpeedBytesPerSec
			t.IsAesEncrypted = p.IsAesEncrypted
			t.IsFmp4 = p.IsFmp4
			if p.TotalSegments > 0 {
				t.Progress = clampFloat(float64(p.CompletedSegments)/float64(p.TotalSegments)*videoWeight, 0, videoWeight)
			}
			t.StatusDetail = fmt.Sprintf("下载分片 %d/%d", p.CompletedSegments, p.TotalSegments)
		})
	})
	if err != nil {
		return 0, err
	}

	var audioFiles []string
	var audioIsFmp4 bool
	if hasSeparateAudio {
		m.updateTask(task.ID, func(t *RemoteTask) {
			t.StatusDetail = "正在下载独立音轨..."
		})
		audioCache := filepath.Join(taskWorkDir, "audio_playlist.m3u8")
		audioPl, err := dl.ResolveMediaPlaylist(ctx, task.AudioURL, "", task.Headers, audioCache)
		if err != nil {
			return 0, fmt.Errorf("resolve audio M3U8: %w", err)
		}
		audioPl = m3u8.FilterDiscontinuityAds(audioPl).Playlist
		audioSegDir := filepath.Join(taskWorkDir, "audio_segs")
		audioRes, err := dl.Download(ctx, audioPl, task.Headers, audioSegDir, func(p m3u8.DownloadProgress) {
			m.updateTask(task.ID, func(t *RemoteTask) {
				t.SpeedBytesPerSec = p.SpeedBytesPerSec
				t.DownloadedBytes = videoRes.TotalBytes + p.DownloadedBytes
				if p.TotalSegments > 0 {
					t.Progress = clampFloat(videoWeight+float64(p.CompletedSegments)/float64(p.TotalSegments)*0.12, videoWeight, 0.90)
				}
				t.StatusDetail = fmt.Sprintf("下载音轨 %d/%d", p.CompletedSegments, p.TotalSegments)
			})
		})
		if err != nil {
			return 0, err
		}
		audioFiles = audioRes.Files
		audioIsFmp4 = audioRes.IsFmp4
	}

	m.updateTask(task.ID, func(t *RemoteTask) {
		t.Status = StatusRemuxing
		t.SpeedBytesPerSec = 0
		t.Progress = 0.92
		t.StatusDetail = "正在无损合流并优化远程播放..."
	})

	if err := m.remuxer.RemuxSegments(ctx, videoRes.Files, audioFiles, videoRes.IsFmp4, audioIsFmp4, outputPath, taskWorkDir); err != nil {
		return 0, &remuxErr{err: err}
	}

	fi, err := os.Stat(outputPath)
	if err != nil {
		return 0, err
	}
	return fi.Size(), nil
}

type remuxErr struct {
	err error
}

func (e *remuxErr) Error() string { return e.err.Error() }
func (e *remuxErr) Unwrap() error { return e.err }

func classifyError(err error) ErrorKind {
	if m3u8.IsAuthOrIPBlocked(err) {
		return ErrorAuthOrIPBlocked
	}
	var rErr *remuxErr
	if errors.As(err, &rErr) {
		return ErrorRemux
	}
	msg := strings.ToLower(err.Error())
	if strings.Contains(msg, "no space left") || strings.Contains(msg, "disk space") || strings.Contains(msg, "not mounted") {
		return ErrorDiskSpace
	}
	if strings.Contains(msg, "timeout") || strings.Contains(msg, "connection") || strings.Contains(msg, "eof") || strings.Contains(msg, "http ") {
		return ErrorNetwork
	}
	return ErrorUnknown
}

func (m *Manager) registerCompletedFile(title, outputPath string, fallbackSize int64) *RemoteFile {
	fi, err := os.Stat(outputPath)
	size := fallbackSize
	addedAt := time.Now().UnixMilli()
	if err == nil {
		size = fi.Size()
		addedAt = fi.ModTime().UnixMilli()
	}
	fileName := filepath.Base(outputPath)
	fileID := fileIDForName(fileName)
	meta := remux.ProbeMP4(outputPath)

	hasThumb := false
	if m.remuxer.HasFFmpeg() {
		thumbPath := m.ThumbnailPath(fileID)
		if m.remuxer.ExtractThumbnail(context.Background(), outputPath, thumbPath) == nil {
			hasThumb = true
		}
	}

	rf := &RemoteFile{
		ID:              fileID,
		Title:           title,
		FileName:        fileName,
		FilePath:        outputPath,
		SizeBytes:       size,
		DurationMs:      meta.DurationMs,
		Width:           meta.Width,
		Height:          meta.Height,
		ResolutionLabel: meta.ResolutionLabel,
		HasThumbnail:    hasThumb,
		AddedAt:         addedAt,
	}

	m.mu.Lock()
	m.files[rf.ID] = rf
	m.persistFilesLocked()
	cp := *rf
	m.mu.Unlock()
	return &cp
}

func (m *Manager) RefreshLibrary() []*RemoteFile {
	if err := verifyExternalMount(m.cfg.RequireMount); err != nil {
		return nil
	}
	entries, err := os.ReadDir(m.cfg.OutputDir)
	if err != nil {
		return m.ListFiles()
	}

	seen := make(map[string]struct{})
	m.mu.Lock()
	for _, entry := range entries {
		if entry.IsDir() {
			continue
		}
		name := entry.Name()
		lower := strings.ToLower(name)
		if !strings.HasSuffix(lower, ".mp4") && !strings.HasSuffix(lower, ".ts") && !strings.HasSuffix(lower, ".mkv") {
			continue
		}
		if strings.HasSuffix(lower, ".tmp") || strings.HasSuffix(lower, ".part") {
			continue
		}
		info, err := entry.Info()
		if err != nil || info.Size() == 0 {
			continue
		}
		id := fileIDForName(name)
		seen[id] = struct{}{}
		fullPath := filepath.Join(m.cfg.OutputDir, name)
		existing, ok := m.files[id]
		if ok && existing.SizeBytes == info.Size() && existing.FilePath == fullPath {
			continue
		}
		title := strings.TrimSuffix(name, filepath.Ext(name))
		if ok && existing.Title != "" {
			title = existing.Title
		}
		meta := remux.ProbeMP4(fullPath)
		_, thumbErr := os.Stat(m.ThumbnailPath(id))
		m.files[id] = &RemoteFile{
			ID:              id,
			Title:           title,
			FileName:        name,
			FilePath:        fullPath,
			SizeBytes:       info.Size(),
			DurationMs:      meta.DurationMs,
			Width:           meta.Width,
			Height:          meta.Height,
			ResolutionLabel: meta.ResolutionLabel,
			HasThumbnail:    thumbErr == nil,
			AddedAt:         info.ModTime().UnixMilli(),
		}
	}
	for id := range m.files {
		if _, ok := seen[id]; !ok {
			delete(m.files, id)
			_ = os.Remove(m.ThumbnailPath(id))
		}
	}
	m.persistFilesLocked()
	m.mu.Unlock()
	return m.ListFiles()
}

func (m *Manager) ListFiles() []*RemoteFile {
	m.mu.RLock()
	out := make([]*RemoteFile, 0, len(m.files))
	for _, f := range m.files {
		cp := *f
		out = append(out, &cp)
	}
	m.mu.RUnlock()
	sort.Slice(out, func(i, j int) bool {
		return out[i].AddedAt > out[j].AddedAt
	})
	return out
}

func (m *Manager) GetFile(id string) *RemoteFile {
	m.mu.RLock()
	defer m.mu.RUnlock()
	if f, ok := m.files[id]; ok {
		cp := *f
		return &cp
	}
	return nil
}

func (m *Manager) DeleteFile(id string) error {
	m.mu.Lock()
	if _, importing := m.importProgress[id]; importing {
		m.mu.Unlock()
		return ErrImportInProgress
	}
	f, ok := m.files[id]
	if !ok {
		m.mu.Unlock()
		return os.ErrNotExist
	}
	filePath := f.FilePath
	delete(m.files, id)
	m.persistFilesLocked()
	m.mu.Unlock()

	_ = os.Remove(m.ThumbnailPath(id))
	if err := os.Remove(filePath); err != nil && !errors.Is(err, os.ErrNotExist) {
		return err
	}
	return nil
}

func (m *Manager) ThumbnailPath(fileID string) string {
	return filepath.Join(m.thumbsDir, fileID+".jpg")
}

func (m *Manager) allocateOutputFileName(title string) string {
	base := SanitizeFileName(title)
	candidate := base + ".mp4"
	for i := 1; i < 1000; i++ {
		if _, err := os.Stat(filepath.Join(m.cfg.OutputDir, candidate)); errors.Is(err, os.ErrNotExist) {
			return candidate
		}
		candidate = fmt.Sprintf("%s_%d.mp4", base, i)
	}
	return fmt.Sprintf("%s_%s.mp4", base, newID()[:6])
}

func (m *Manager) updateTask(id string, fn func(*RemoteTask)) {
	m.mu.Lock()
	defer m.mu.Unlock()
	t := m.findTaskLocked(id)
	if t == nil {
		return
	}
	prevStatus := t.Status
	fn(t)
	t.UpdatedAt = time.Now().UnixMilli()
	if t.Status != prevStatus {
		m.persistTasksLocked()
	}
}

func (m *Manager) findTaskLocked(id string) *RemoteTask {
	for _, t := range m.tasks {
		if t.ID == id {
			return t
		}
	}
	return nil
}

func (m *Manager) persistTasksLocked() {
	if err := verifyExternalMount(m.cfg.RequireMount); err != nil {
		return
	}
	data, err := json.MarshalIndent(m.tasks, "", "  ")
	if err != nil {
		return
	}
	_ = os.MkdirAll(filepath.Dir(m.tasksStorePath), 0o755)
	tmp := m.tasksStorePath + ".tmp"
	if os.WriteFile(tmp, data, 0o644) == nil {
		_ = os.Rename(tmp, m.tasksStorePath)
	}
}

func (m *Manager) loadPersistedTasks() {
	raw, err := os.ReadFile(m.tasksStorePath)
	if err != nil || len(raw) == 0 {
		return
	}
	var list []*RemoteTask
	if err := json.Unmarshal(raw, &list); err != nil {
		return
	}
	// Any task that was active before a router reboot becomes PAUSED so user can cleanly resume
	for _, t := range list {
		if t.IsActive() {
			if t.IsPrivate {
				t.Status = StatusFailed
				t.SpeedBytesPerSec = 0
				t.ErrorKind = ErrorUnknown
				t.ErrorMessage = "软路由已重启，内存密钥已清除，请从手机重新提交"
				t.StatusDetail = "请重新提交私密任务"
			} else {
				t.Status = StatusPaused
				t.SpeedBytesPerSec = 0
				t.StatusDetail = "服务已重启，点击继续"
			}
		}
	}
	m.tasks = list
}

func (m *Manager) persistFilesLocked() {
	if err := verifyExternalMount(m.cfg.RequireMount); err != nil {
		return
	}
	list := make([]*RemoteFile, 0, len(m.files))
	for _, f := range m.files {
		list = append(list, f)
	}
	data, err := json.MarshalIndent(list, "", "  ")
	if err != nil {
		return
	}
	_ = os.MkdirAll(filepath.Dir(m.filesStorePath), 0o755)
	tmp := m.filesStorePath + ".tmp"
	if os.WriteFile(tmp, data, 0o644) == nil {
		_ = os.Rename(tmp, m.filesStorePath)
	}
}

func (m *Manager) loadPersistedFiles() {
	raw, err := os.ReadFile(m.filesStorePath)
	if err != nil || len(raw) == 0 {
		return
	}
	var list []*RemoteFile
	if err := json.Unmarshal(raw, &list); err != nil {
		return
	}
	for _, f := range list {
		f.FilePath = filepath.Join(m.cfg.OutputDir, f.FileName)
		m.files[f.ID] = f
	}
}

func (m *Manager) cleanupOrphanWorkDirs() {
	entries, err := os.ReadDir(m.cfg.WorkDir)
	if err != nil {
		return
	}
	activeIDs := make(map[string]struct{})
	m.mu.RLock()
	for _, t := range m.tasks {
		if t.Status != StatusCompleted {
			activeIDs[t.ID] = struct{}{}
		}
	}
	m.mu.RUnlock()

	for _, e := range entries {
		if !e.IsDir() || e.Name() == "thumbs" {
			continue
		}
		if _, keep := activeIDs[e.Name()]; !keep {
			_ = os.RemoveAll(filepath.Join(m.cfg.WorkDir, e.Name()))
		}
	}
}

func fileIDForName(fileName string) string {
	sum := sha1.Sum([]byte(fileName))
	return hex.EncodeToString(sum[:8])
}

func cloneTask(t *RemoteTask) *RemoteTask {
	cp := *t
	if t.Headers != nil {
		cp.Headers = make(map[string]string, len(t.Headers))
		for k, v := range t.Headers {
			cp.Headers[k] = v
		}
	}
	return &cp
}

func clampFloat(v, minV, maxV float64) float64 {
	if v < minV {
		return minV
	}
	if v > maxV {
		return maxV
	}
	return v
}

func ifPrivate(isPriv bool, a, b string) string {
	if isPriv {
		return a
	}
	return b
}

// scheduleAutoRetryIfEligible schedules an automatic backoff resume from existing temp segments
// on transient network errors (never retries 401/403 IP blocks, disk full, or remux failures).
func (m *Manager) scheduleAutoRetryIfEligible(id string, isPrivate bool, lastErr error) bool {
	m.mu.Lock()
	t := m.findTaskLocked(id)
	if t == nil || m.rootCtx.Err() != nil {
		m.mu.Unlock()
		return false
	}
	if isPrivate && len(m.vaultKeys[id]) != 32 {
		m.mu.Unlock()
		return false
	}
	attempt := m.autoRetryCount[id]
	if attempt >= len(m.autoRetryDelays) {
		m.mu.Unlock()
		return false
	}
	wait := m.autoRetryDelays[attempt]
	m.autoRetryCount[id] = attempt + 1
	retryCtx, retryCancel := context.WithCancel(m.rootCtx)
	if prev, ok := m.retryCancel[id]; ok {
		prev()
	}
	m.retryCancel[id] = retryCancel

	waitSec := int(wait.Seconds())
	if waitSec < 1 {
		waitSec = 1
	}
	t.Status = StatusQueued
	t.SpeedBytesPerSec = 0
	t.ErrorKind = ErrorNetwork
	t.ErrorMessage = lastErr.Error()
	t.StatusDetail = fmt.Sprintf("网络异常，%d 秒后自动断点续传 (%d/%d)", waitSec, attempt+1, len(m.autoRetryDelays))
	t.UpdatedAt = time.Now().UnixMilli()
	m.persistTasksLocked()
	m.wg.Add(1)
	m.mu.Unlock()

	go func() {
		defer m.wg.Done()
		timer := time.NewTimer(wait)
		defer timer.Stop()
		select {
		case <-timer.C:
			m.mu.Lock()
			delete(m.retryCancel, id)
			cur := m.findTaskLocked(id)
			shouldStart := cur != nil && cur.Status == StatusQueued
			m.mu.Unlock()
			if shouldStart {
				m.startTask(id)
			}
		case <-retryCtx.Done():
			return
		}
	}()
	return true
}
