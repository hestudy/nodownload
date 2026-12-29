package worker

import (
	"context"
	"crypto/rand"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"regexp"
	"sort"
	"strings"
	"time"

	"github.com/nodownload/remote-worker/internal/comic"
	"github.com/nodownload/remote-worker/internal/remux"
	"github.com/nodownload/remote-worker/internal/vaultcrypto"
)

var (
	validVaultIDRegex   = regexp.MustCompile(`^[a-fA-F0-9]{12,64}$`)
	ErrImportInProgress = errors.New("file is already being imported to vault")
)

type vaultPlainMetadata struct {
	ID              string `json:"id"`
	Title           string `json:"title"`
	MediaKind       string `json:"mediaKind,omitempty"`
	PageCount       int    `json:"pageCount,omitempty"`
	SizeBytes       int64  `json:"sizeBytes"`
	DurationMs      int64  `json:"durationMs"`
	Width           int    `json:"width"`
	Height          int    `json:"height"`
	ResolutionLabel string `json:"resolutionLabel"`
	AddedAt         int64  `json:"addedAt"`
}

func (m *Manager) vaultRootDir() string {
	return filepath.Join(filepath.Dir(m.cfg.OutputDir), ".nodownload_vault")
}

func (m *Manager) vaultBlobsDir() string {
	return filepath.Join(m.vaultRootDir(), "blobs")
}

func (m *Manager) vaultSaltPath() string {
	return filepath.Join(m.vaultRootDir(), "vault_salt.bin")
}

// GetOrCreateVaultSalt returns the 16-byte public salt persisted on external storage so
// any device with the user's 6-digit PIN derives the exact same 256-bit vault key.
func (m *Manager) GetOrCreateVaultSalt() ([]byte, error) {
	if err := verifyExternalMount(m.cfg.RequireMount); err != nil {
		return nil, err
	}
	m.vaultMu.Lock()
	defer m.vaultMu.Unlock()

	saltPath := m.vaultSaltPath()
	if existing, err := os.ReadFile(saltPath); err == nil && len(existing) == 16 {
		return existing, nil
	}
	if err := os.MkdirAll(m.vaultBlobsDir(), 0o700); err != nil {
		return nil, err
	}
	salt := make([]byte, 16)
	if _, err := io.ReadFull(rand.Reader, salt); err != nil {
		return nil, err
	}
	tmp := saltPath + ".tmp"
	if err := os.WriteFile(tmp, salt, 0o600); err != nil {
		return nil, err
	}
	if err := os.Rename(tmp, saltPath); err != nil {
		_ = os.Remove(tmp)
		return nil, err
	}
	return salt, nil
}

func (m *Manager) VaultInfo() (*VaultInfoResponse, error) {
	salt, err := m.GetOrCreateVaultSalt()
	if err != nil {
		return nil, err
	}
	files, err := m.ListVaultFiles()
	if err != nil {
		return nil, err
	}
	var totalEnc int64
	for _, f := range files {
		totalEnc += f.EncSizeBytes
	}

	m.mu.RLock()
	activePrivate := 0
	for _, t := range m.tasks {
		if t.IsPrivate && t.IsActive() {
			activePrivate++
		}
	}
	m.mu.RUnlock()

	freeB, _, _ := diskUsage(m.vaultRootDir())
	return &VaultInfoResponse{
		SaltBase64:      base64.StdEncoding.EncodeToString(salt),
		FileCount:       len(files),
		ActiveTaskCount: activePrivate,
		TotalEncBytes:   totalEnc,
		FreeSpaceBytes:  freeB,
	}, nil
}

func (m *Manager) ListVaultFiles() ([]*VaultEncryptedFile, error) {
	if err := verifyExternalMount(m.cfg.RequireMount); err != nil {
		return nil, err
	}
	blobsDir := m.vaultBlobsDir()
	entries, err := os.ReadDir(blobsDir)
	if err != nil {
		if errors.Is(err, os.ErrNotExist) {
			return []*VaultEncryptedFile{}, nil
		}
		return nil, err
	}

	out := make([]*VaultEncryptedFile, 0)
	for _, e := range entries {
		if e.IsDir() {
			continue
		}
		name := e.Name()
		if !strings.HasSuffix(name, ".enc") || strings.HasSuffix(name, ".meta.enc") {
			continue
		}
		id := strings.TrimSuffix(name, ".enc")
		if !validVaultIDRegex.MatchString(id) {
			continue
		}
		fi, err := e.Info()
		if err != nil || fi.Size() <= vaultcrypto.HeaderSize {
			continue
		}
		metaBytes, err := os.ReadFile(filepath.Join(blobsDir, id+".meta.enc"))
		if err != nil || len(metaBytes) == 0 {
			continue
		}
		_, thumbErr := os.Stat(filepath.Join(blobsDir, id+".tenc"))
		out = append(out, &VaultEncryptedFile{
			ID:           id,
			EncSizeBytes: fi.Size(),
			MetaEncB64:   base64.StdEncoding.EncodeToString(metaBytes),
			HasThumbnail: thumbErr == nil,
			AddedAt:      fi.ModTime().UnixMilli(),
		})
	}
	sort.Slice(out, func(i, j int) bool {
		return out[i].AddedAt > out[j].AddedAt
	})
	return out, nil
}

func (m *Manager) GetVaultBlobPath(id string) (string, error) {
	if !validVaultIDRegex.MatchString(id) {
		return "", os.ErrNotExist
	}
	p := filepath.Join(m.vaultBlobsDir(), id+".enc")
	if _, err := os.Stat(p); err != nil {
		return "", err
	}
	return p, nil
}

func (m *Manager) GetVaultThumbPath(id string) (string, error) {
	if !validVaultIDRegex.MatchString(id) {
		return "", os.ErrNotExist
	}
	p := filepath.Join(m.vaultBlobsDir(), id+".tenc")
	if _, err := os.Stat(p); err != nil {
		return "", err
	}
	return p, nil
}

// SaveVaultThumbnail atomically persists a client-side AES-256-GCM encrypted thumbnail blob
// (.tenc) for an existing encrypted vault item (zero plaintext touches the router).
func (m *Manager) SaveVaultThumbnail(id string, encBytes []byte) error {
	if !validVaultIDRegex.MatchString(id) {
		return os.ErrNotExist
	}
	if len(encBytes) < 28 {
		return errors.New("encrypted thumbnail must be a valid AES-GCM blob (>= 28 bytes)")
	}
	if len(encBytes) > 4*1024*1024 {
		return errors.New("encrypted thumbnail exceeds 4 MiB limit")
	}
	if err := verifyExternalMount(m.cfg.RequireMount); err != nil {
		return err
	}
	m.vaultMu.Lock()
	defer m.vaultMu.Unlock()

	blobsDir := m.vaultBlobsDir()
	encPath := filepath.Join(blobsDir, id+".enc")
	if _, err := os.Stat(encPath); err != nil {
		if errors.Is(err, os.ErrNotExist) {
			return os.ErrNotExist
		}
		return err
	}
	thumbPath := filepath.Join(blobsDir, id+".tenc")
	tmpThumb := thumbPath + ".tmp." + newID()[:6]
	if err := os.WriteFile(tmpThumb, encBytes, 0o600); err != nil {
		return err
	}
	if err := os.Rename(tmpThumb, thumbPath); err != nil {
		_ = os.Remove(tmpThumb)
		return err
	}
	return nil
}

func (m *Manager) DeleteVaultFile(id string) error {
	if !validVaultIDRegex.MatchString(id) {
		return os.ErrNotExist
	}
	m.vaultMu.Lock()
	defer m.vaultMu.Unlock()
	encPath := filepath.Join(m.vaultBlobsDir(), id+".enc")
	metaPath := filepath.Join(m.vaultBlobsDir(), id+".meta.enc")
	thumbPath := filepath.Join(m.vaultBlobsDir(), id+".tenc")
	if _, err := os.Stat(encPath); errors.Is(err, os.ErrNotExist) {
		return os.ErrNotExist
	}
	_ = os.Remove(metaPath)
	_ = os.Remove(thumbPath)
	return os.Remove(encPath)
}

func (m *Manager) EncryptMp4ToVault(plainMp4Path, title string, key []byte) (*VaultEncryptedFile, error) {
	return m.EncryptMp4ToVaultWithProgress(plainMp4Path, title, key, nil)
}

func (m *Manager) EncryptMp4ToVaultWithProgress(
	plainMp4Path, title string,
	key []byte,
	onProgress func(done, total int64),
) (*VaultEncryptedFile, error) {
	return m.encryptMp4ToVaultInternal(plainMp4Path, title, key, nil, onProgress)
}

func (m *Manager) encryptMp4ToVaultInternal(
	plainMp4Path, title string,
	key []byte,
	preExtractedThumb []byte,
	onProgress func(done, total int64),
) (*VaultEncryptedFile, error) {
	if len(key) != 32 {
		return nil, errors.New("invalid vault key length")
	}
	if _, err := m.GetOrCreateVaultSalt(); err != nil {
		return nil, err
	}
	blobsDir := m.vaultBlobsDir()
	if err := os.MkdirAll(blobsDir, 0o700); err != nil {
		return nil, err
	}

	fi, err := os.Stat(plainMp4Path)
	if err != nil {
		return nil, err
	}
	meta := remux.ProbeMP4(plainMp4Path)

	// Best-effort in-memory poster extraction (zero plaintext thumbnail written to disk)
	thumbBytes := preExtractedThumb
	if len(thumbBytes) == 0 && m.remuxer.HasFFmpeg() {
		if extracted, tErr := m.remuxer.ExtractThumbnailBytes(context.Background(), plainMp4Path); tErr == nil && len(extracted) > 0 {
			thumbBytes = extracted
		}
	}

	id := newID()
	encPath := filepath.Join(blobsDir, id+".enc")
	metaPath := filepath.Join(blobsDir, id+".meta.enc")
	thumbPath := filepath.Join(blobsDir, id+".tenc")

	encSize, err := vaultcrypto.EncryptFileToVaultWithProgress(plainMp4Path, encPath, key, onProgress)
	if err != nil {
		vaultcrypto.Wipe(thumbBytes)
		return nil, fmt.Errorf("encrypt video to vault: %w", err)
	}

	now := time.Now().UnixMilli()
	plainMeta := vaultPlainMetadata{
		ID:              id,
		Title:           title,
		SizeBytes:       fi.Size(),
		DurationMs:      meta.DurationMs,
		Width:           meta.Width,
		Height:          meta.Height,
		ResolutionLabel: meta.ResolutionLabel,
		AddedAt:         now,
	}
	metaJSON, err := json.Marshal(plainMeta)
	if err != nil {
		vaultcrypto.Wipe(thumbBytes)
		_ = os.Remove(encPath)
		return nil, err
	}
	encMeta, err := vaultcrypto.EncryptBytesGCM(metaJSON, key)
	if err != nil {
		vaultcrypto.Wipe(thumbBytes)
		_ = os.Remove(encPath)
		return nil, fmt.Errorf("encrypt vault metadata: %w", err)
	}
	tmpMeta := metaPath + ".tmp"
	if err := os.WriteFile(tmpMeta, encMeta, 0o600); err != nil {
		vaultcrypto.Wipe(thumbBytes)
		_ = os.Remove(encPath)
		return nil, err
	}
	if err := os.Rename(tmpMeta, metaPath); err != nil {
		vaultcrypto.Wipe(thumbBytes)
		_ = os.Remove(tmpMeta)
		_ = os.Remove(encPath)
		return nil, err
	}

	hasThumb := false
	if len(thumbBytes) > 0 {
		if encThumb, tErr := vaultcrypto.EncryptBytesGCM(thumbBytes, key); tErr == nil {
			tmpThumb := thumbPath + ".tmp"
			if os.WriteFile(tmpThumb, encThumb, 0o600) == nil && os.Rename(tmpThumb, thumbPath) == nil {
				hasThumb = true
			} else {
				_ = os.Remove(tmpThumb)
			}
		}
		vaultcrypto.Wipe(thumbBytes)
	}

	// Immediately remove plaintext source
	_ = os.Remove(plainMp4Path)

	return &VaultEncryptedFile{
		ID:           id,
		EncSizeBytes: encSize,
		MetaEncB64:   base64.StdEncoding.EncodeToString(encMeta),
		HasThumbnail: hasThumb,
		AddedAt:      now,
	}, nil
}

func (m *Manager) EncryptCbzToVaultWithProgress(
	plainCbzPath, title string,
	pageCount int,
	key []byte,
	onProgress func(done, total int64),
) (*VaultEncryptedFile, error) {
	return m.encryptCbzToVaultInternal(plainCbzPath, title, pageCount, key, nil, onProgress)
}

func (m *Manager) encryptCbzToVaultInternal(
	plainCbzPath, title string,
	pageCount int,
	key []byte,
	customCoverBytes []byte,
	onProgress func(done, total int64),
) (*VaultEncryptedFile, error) {
	if len(key) != 32 {
		return nil, errors.New("invalid vault key length")
	}
	if _, err := m.GetOrCreateVaultSalt(); err != nil {
		return nil, err
	}
	blobsDir := m.vaultBlobsDir()
	if err := os.MkdirAll(blobsDir, 0o700); err != nil {
		return nil, err
	}

	fi, err := os.Stat(plainCbzPath)
	if err != nil {
		return nil, err
	}
	var coverBytes []byte
	if len(customCoverBytes) > 0 {
		coverBytes = comic.MakeCoverThumbnail(customCoverBytes, 480, 640, 82)
		if len(coverBytes) == 0 {
			coverBytes = customCoverBytes
		}
	}
	if summary, sErr := comic.InspectCbz(plainCbzPath, len(coverBytes) == 0); sErr == nil {
		if pageCount <= 0 {
			pageCount = summary.PageCount
		}
		if len(coverBytes) == 0 && len(summary.CoverBytes) > 0 {
			coverBytes = comic.MakeCoverThumbnail(summary.CoverBytes, 480, 640, 80)
		}
	}

	id := newID()
	encPath := filepath.Join(blobsDir, id+".enc")
	metaPath := filepath.Join(blobsDir, id+".meta.enc")
	thumbPath := filepath.Join(blobsDir, id+".tenc")

	encSize, err := vaultcrypto.EncryptFileToVaultWithProgress(plainCbzPath, encPath, key, onProgress)
	if err != nil {
		return nil, fmt.Errorf("encrypt comic to vault: %w", err)
	}

	now := time.Now().UnixMilli()
	plainMeta := vaultPlainMetadata{
		ID:              id,
		Title:           title,
		MediaKind:       "comic",
		PageCount:       pageCount,
		SizeBytes:       fi.Size(),
		ResolutionLabel: fmt.Sprintf("%dP CBZ", pageCount),
		AddedAt:         now,
	}
	metaJSON, err := json.Marshal(plainMeta)
	if err != nil {
		_ = os.Remove(encPath)
		return nil, err
	}
	encMeta, err := vaultcrypto.EncryptBytesGCM(metaJSON, key)
	if err != nil {
		_ = os.Remove(encPath)
		return nil, fmt.Errorf("encrypt vault comic metadata: %w", err)
	}
	tmpMeta := metaPath + ".tmp"
	if err := os.WriteFile(tmpMeta, encMeta, 0o600); err != nil {
		_ = os.Remove(encPath)
		return nil, err
	}
	if err := os.Rename(tmpMeta, metaPath); err != nil {
		_ = os.Remove(tmpMeta)
		_ = os.Remove(encPath)
		return nil, err
	}

	hasThumb := false
	if len(coverBytes) > 0 {
		if encThumb, tErr := vaultcrypto.EncryptBytesGCM(coverBytes, key); tErr == nil {
			tmpThumb := thumbPath + ".tmp"
			if os.WriteFile(tmpThumb, encThumb, 0o600) == nil && os.Rename(tmpThumb, thumbPath) == nil {
				hasThumb = true
			} else {
				_ = os.Remove(tmpThumb)
			}
		}
	}

	_ = os.Remove(plainCbzPath)

	return &VaultEncryptedFile{
		ID:           id,
		EncSizeBytes: encSize,
		MetaEncB64:   base64.StdEncoding.EncodeToString(encMeta),
		HasThumbnail: hasThumb,
		AddedAt:      now,
	}, nil
}

// UploadEncryptedVaultBlob stores an already client-side AES-256-CTR encrypted NDVLT001 blob
// along with its client-encrypted GCM metadata (and optional GCM thumbnail) directly into
// .nodownload_vault/blobs/ with zero plaintext ever touching network, router RAM, or disk.
func (m *Manager) UploadEncryptedVaultBlob(body io.Reader, metaEnc []byte, thumbEnc []byte) (*VaultEncryptedFile, error) {
	if err := verifyExternalMount(m.cfg.RequireMount); err != nil {
		return nil, err
	}
	if len(metaEnc) < 28 {
		return nil, errors.New("metaEnc is required and must be a valid AES-GCM blob")
	}
	if _, err := m.GetOrCreateVaultSalt(); err != nil {
		return nil, err
	}
	blobsDir := m.vaultBlobsDir()
	if err := os.MkdirAll(blobsDir, 0o700); err != nil {
		return nil, err
	}

	// Validate the 32-byte NDVLT001 header before streaming the remainder to disk
	var hdrBuf [vaultcrypto.HeaderSize]byte
	if _, err := io.ReadFull(body, hdrBuf[:]); err != nil {
		return nil, fmt.Errorf("truncated encrypted vault stream header: %w", err)
	}
	hdr, err := vaultcrypto.ParseHeader(hdrBuf[:])
	if err != nil {
		return nil, err
	}

	id := newID()
	encPath := filepath.Join(blobsDir, id+".enc")
	tmpEnc := encPath + ".tmp"
	metaPath := filepath.Join(blobsDir, id+".meta.enc")
	thumbPath := filepath.Join(blobsDir, id+".tenc")

	f, err := os.OpenFile(tmpEnc, os.O_CREATE|os.O_WRONLY|os.O_TRUNC, 0o600)
	if err != nil {
		return nil, err
	}
	cleanupEnc := func() {
		_ = f.Close()
		_ = os.Remove(tmpEnc)
	}
	if _, err := f.Write(hdrBuf[:]); err != nil {
		cleanupEnc()
		return nil, err
	}
	copied, copyErr := io.Copy(f, io.LimitReader(body, 2*1024*1024*1024))
	if copyErr != nil {
		cleanupEnc()
		return nil, copyErr
	}
	if uint64(copied) != hdr.PlaintextLength {
		cleanupEnc()
		return nil, fmt.Errorf("encrypted vault payload length mismatch: header=%d body=%d", hdr.PlaintextLength, copied)
	}
	if err := f.Sync(); err != nil {
		cleanupEnc()
		return nil, err
	}
	if err := f.Close(); err != nil {
		_ = os.Remove(tmpEnc)
		return nil, err
	}
	if err := os.Rename(tmpEnc, encPath); err != nil {
		_ = os.Remove(tmpEnc)
		return nil, err
	}

	tmpMeta := metaPath + ".tmp"
	if err := os.WriteFile(tmpMeta, metaEnc, 0o600); err != nil {
		_ = os.Remove(encPath)
		return nil, err
	}
	if err := os.Rename(tmpMeta, metaPath); err != nil {
		_ = os.Remove(tmpMeta)
		_ = os.Remove(encPath)
		return nil, err
	}

	hasThumb := false
	if len(thumbEnc) >= 28 {
		tmpThumb := thumbPath + ".tmp"
		if os.WriteFile(tmpThumb, thumbEnc, 0o600) == nil && os.Rename(tmpThumb, thumbPath) == nil {
			hasThumb = true
		} else {
			_ = os.Remove(tmpThumb)
		}
	}

	now := time.Now().UnixMilli()
	return &VaultEncryptedFile{
		ID:           id,
		EncSizeBytes: int64(vaultcrypto.HeaderSize) + copied,
		MetaEncB64:   base64.StdEncoding.EncodeToString(metaEnc),
		HasThumbnail: hasThumb,
		AddedAt:      now,
	}, nil
}

func (m *Manager) GetVaultImportProgress(fileID string) *VaultImportProgress {
	m.mu.RLock()
	defer m.mu.RUnlock()
	p := m.importProgress[fileID]
	if p == nil {
		return nil
	}
	cp := *p
	return &cp
}

// ImportPublicFileToVault encrypts an existing public router video into the encrypted vault
// and removes the plaintext public copy.
func (m *Manager) ImportPublicFileToVault(fileID string, key []byte) (*VaultEncryptedFile, error) {
	if len(key) != 32 {
		return nil, errors.New("vaultKeyB64 must decode to 32 bytes")
	}
	rf := m.GetFile(fileID)
	if rf == nil {
		m.RefreshLibrary()
		rf = m.GetFile(fileID)
	}
	if rf == nil {
		return nil, os.ErrNotExist
	}

	m.mu.Lock()
	if _, active := m.importProgress[fileID]; active {
		m.mu.Unlock()
		return nil, ErrImportInProgress
	}
	m.importProgress[fileID] = &VaultImportProgress{
		FileID:     fileID,
		TotalBytes: rf.SizeBytes,
	}
	m.mu.Unlock()
	defer func() {
		m.mu.Lock()
		delete(m.importProgress, fileID)
		m.mu.Unlock()
	}()

	lastAt := time.Now()
	var lastBytes int64
	progressCb := func(done, total int64) {
		now := time.Now()
		elapsed := now.Sub(lastAt)
		var speed int64
		if elapsed >= 120*time.Millisecond {
			delta := done - lastBytes
			if delta < 0 {
				delta = 0
			}
			speed = int64(float64(delta) / elapsed.Seconds())
			lastAt = now
			lastBytes = done
		}
		m.mu.Lock()
		if p, ok := m.importProgress[fileID]; ok {
			p.BytesProcessed = done
			if total > 0 {
				p.TotalBytes = total
			}
			if speed > 0 {
				p.SpeedBytesPerSec = speed
			}
			p.Done = total > 0 && done >= total
		}
		m.mu.Unlock()
	}

	// Preserve any existing public thumbnail (e.g., custom comic cover or client-backfilled video poster)
	var existingPublicThumb []byte
	if b, rErr := os.ReadFile(m.ThumbnailPath(fileID)); rErr == nil && len(b) > 0 {
		existingPublicThumb = b
	}

	var (
		vf  *VaultEncryptedFile
		err error
	)
	if rf.MediaKind == "comic" || strings.HasSuffix(strings.ToLower(rf.FileName), ".cbz") {
		vf, err = m.encryptCbzToVaultInternal(rf.FilePath, rf.Title, rf.PageCount, key, existingPublicThumb, progressCb)
	} else {
		vf, err = m.encryptMp4ToVaultInternal(rf.FilePath, rf.Title, key, existingPublicThumb, progressCb)
	}
	vaultcrypto.Wipe(existingPublicThumb)
	if err != nil {
		return nil, err
	}

	m.mu.Lock()
	delete(m.files, fileID)
	m.persistFilesLocked()
	m.mu.Unlock()
	_ = os.Remove(m.ThumbnailPath(fileID))
	return vf, nil
}

func decodeVaultKeyB64(raw string) ([]byte, error) {
	trimmed := strings.TrimSpace(raw)
	if trimmed == "" {
		return nil, errors.New("vaultKeyB64 is required for private vault operations")
	}
	key, err := base64.StdEncoding.DecodeString(trimmed)
	if err != nil {
		return nil, fmt.Errorf("invalid vaultKeyB64: %w", err)
	}
	if len(key) != 32 {
		vaultcrypto.Wipe(key)
		return nil, fmt.Errorf("vaultKeyB64 must be 32 bytes, got %d", len(key))
	}
	return key, nil
}
