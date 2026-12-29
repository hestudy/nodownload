package worker

import (
	"crypto/rand"
	"encoding/hex"
	"net/url"
	"regexp"
	"strings"
)

type MediaType string

const (
	MediaTypeMP4   MediaType = "MP4"
	MediaTypeM3U8  MediaType = "M3U8"
	MediaTypeComic MediaType = "COMIC"
)

type TaskStatus string

const (
	StatusQueued      TaskStatus = "QUEUED"
	StatusDownloading TaskStatus = "DOWNLOADING"
	StatusPaused      TaskStatus = "PAUSED"
	StatusRemuxing    TaskStatus = "REMUXING"
	StatusCompleted   TaskStatus = "COMPLETED"
	StatusFailed      TaskStatus = "FAILED"
)

type ErrorKind string

const (
	ErrorNone            ErrorKind = ""
	ErrorAuthOrIPBlocked ErrorKind = "auth_or_ip_blocked"
	ErrorDiskSpace       ErrorKind = "disk_space"
	ErrorNetwork         ErrorKind = "network"
	ErrorRemux           ErrorKind = "remux"
	ErrorUnknown         ErrorKind = "unknown"
)

type CreateTaskRequest struct {
	Title         string            `json:"title"`
	URL           string            `json:"url"`
	AudioURL      string            `json:"audioUrl,omitempty"`
	Type          MediaType         `json:"type"`
	Headers       map[string]string `json:"headers,omitempty"`
	RawM3u8Text   string            `json:"rawM3u8Text,omitempty"`
	ComicSpecJSON string            `json:"comicSpecJson,omitempty"`
	QualityLabel  string            `json:"qualityLabel,omitempty"`
	TotalBytes    int64             `json:"totalBytes,omitempty"`
	IsPrivate     bool              `json:"isPrivate,omitempty"`
	VaultKeyB64   string            `json:"vaultKeyB64,omitempty"`
}

type CreateTaskResponse struct {
	Task          *RemoteTask `json:"task"`
	AlreadyActive bool        `json:"alreadyActive"`
}

type RemoteTask struct {
	ID                string            `json:"id"`
	Title             string            `json:"title"`
	URL               string            `json:"url"`
	AudioURL          string            `json:"audioUrl,omitempty"`
	Type              MediaType         `json:"type"`
	Headers           map[string]string `json:"headers,omitempty"`
	RawM3u8Text       string            `json:"-"`
	HasRawM3u8        bool              `json:"hasRawM3u8,omitempty"`
	ComicSpecJSON     string            `json:"comicSpecJson,omitempty"`
	QualityLabel      string            `json:"qualityLabel,omitempty"`
	Status            TaskStatus        `json:"status"`
	Progress          float64           `json:"progress"`
	DownloadedBytes   int64             `json:"downloadedBytes"`
	TotalBytes        int64             `json:"totalBytes"`
	CompletedSegments int               `json:"completedSegments"`
	TotalSegments     int               `json:"totalSegments"`
	IsAesEncrypted    bool              `json:"isAesEncrypted"`
	IsFmp4            bool              `json:"isFmp4"`
	IsPrivate         bool              `json:"isPrivate,omitempty"`
	TitleEncB64       string            `json:"titleEncB64,omitempty"`
	SpeedBytesPerSec  int64             `json:"speedBytesPerSec"`
	StatusDetail      string            `json:"statusDetail"`
	ErrorKind         ErrorKind         `json:"errorKind,omitempty"`
	ErrorMessage      string            `json:"errorMessage,omitempty"`
	OutputFileID      string            `json:"outputFileId,omitempty"`
	OutputFileName    string            `json:"outputFileName,omitempty"`
	CreatedAt         int64             `json:"createdAt"`
	UpdatedAt         int64             `json:"updatedAt"`
}

type VaultInfoResponse struct {
	SaltBase64      string `json:"saltBase64"`
	FileCount       int    `json:"fileCount"`
	ActiveTaskCount int    `json:"activeTaskCount"`
	TotalEncBytes   int64  `json:"totalEncBytes"`
	FreeSpaceBytes  int64  `json:"freeSpaceBytes"`
}

type VaultEncryptedFile struct {
	ID           string `json:"id"`
	EncSizeBytes int64  `json:"encSizeBytes"`
	MetaEncB64   string `json:"metaEncB64"`
	HasThumbnail bool   `json:"hasThumbnail,omitempty"`
	AddedAt      int64  `json:"addedAt"`
}

type VaultImportRequest struct {
	VaultKeyB64 string `json:"vaultKeyB64"`
}

type VaultImportProgress struct {
	FileID           string `json:"fileId"`
	BytesProcessed   int64  `json:"bytesProcessed"`
	TotalBytes       int64  `json:"totalBytes"`
	SpeedBytesPerSec int64  `json:"speedBytesPerSec"`
	Done             bool   `json:"done"`
}

func (t *RemoteTask) IsActive() bool {
	return t.Status == StatusQueued || t.Status == StatusDownloading || t.Status == StatusRemuxing
}

type RemoteFile struct {
	ID              string `json:"id"`
	Title           string `json:"title"`
	FileName        string `json:"fileName"`
	FilePath        string `json:"-"`
	MediaKind       string `json:"mediaKind,omitempty"`
	PageCount       int    `json:"pageCount,omitempty"`
	SizeBytes       int64  `json:"sizeBytes"`
	DurationMs      int64  `json:"durationMs"`
	Width           int    `json:"width"`
	Height          int    `json:"height"`
	ResolutionLabel string `json:"resolutionLabel"`
	HasThumbnail    bool   `json:"hasThumbnail"`
	AddedAt         int64  `json:"addedAt"`
}

type HealthResponse struct {
	Status             string `json:"status"`
	Version            string `json:"version"`
	Arch               string `json:"arch"`
	OutputDir          string `json:"outputDir"`
	MountHealthy       bool   `json:"mountHealthy"`
	MountError         string `json:"mountError,omitempty"`
	FreeSpaceBytes     int64  `json:"freeSpaceBytes"`
	TotalSpaceBytes    int64  `json:"totalSpaceBytes"`
	FFmpegAvailable    bool   `json:"ffmpegAvailable"`
	FFmpegVersion      string `json:"ffmpegVersion,omitempty"`
	PureGoRemuxEnabled bool   `json:"pureGoRemuxEnabled"`
	ActiveTasks        int    `json:"activeTasks"`
	LibraryCount       int    `json:"libraryCount"`
}

func newID() string {
	b := make([]byte, 12)
	_, _ = rand.Read(b)
	return hex.EncodeToString(b)
}

var unsafeNameRegex = regexp.MustCompile(`[\\/:*?"<>|\r\n\t]+`)

func SanitizeFileName(raw string) string {
	cleaned := strings.TrimSpace(unsafeNameRegex.ReplaceAllString(raw, "_"))
	cleaned = strings.Trim(cleaned, ". ")
	runes := []rune(cleaned)
	if len(runes) > 64 {
		cleaned = string(runes[:64])
	}
	if cleaned == "" {
		return "video_" + newID()[:8]
	}
	return cleaned
}

func CanonicalizeURL(typ MediaType, rawURL string) string {
	u, err := url.Parse(rawURL)
	if err != nil {
		return string(typ) + ":" + rawURL
	}
	host := strings.ToLower(u.Hostname())
	p := u.Path
	lowerP := strings.ToLower(p)
	if strings.HasSuffix(lowerP, ".mp4") || strings.HasSuffix(lowerP, ".m3u8") {
		return string(typ) + ":" + host + p
	}
	return string(typ) + ":" + host + p + "?" + u.RawQuery
}
