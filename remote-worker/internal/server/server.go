package server

import (
	"bytes"
	"crypto/subtle"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"strconv"
	"strings"

	"github.com/nodownload/remote-worker/internal/comic"
	"github.com/nodownload/remote-worker/internal/worker"
)

type Server struct {
	manager *worker.Manager
	token   string
	mux     *http.ServeMux
}

func New(manager *worker.Manager, token string) *Server {
	s := &Server{
		manager: manager,
		token:   strings.TrimSpace(token),
		mux:     http.NewServeMux(),
	}
	s.routes()
	return s
}

func (s *Server) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	if r.URL.Path == "/" || r.URL.Path == "/index.html" {
		s.handleWebUI(w, r)
		return
	}
	if !s.authorize(r) {
		writeError(w, http.StatusUnauthorized, "unauthorized: invalid or missing bearer token")
		return
	}
	s.mux.ServeHTTP(w, r)
}

func (s *Server) authorize(r *http.Request) bool {
	if s.token == "" {
		return true
	}
	auth := strings.TrimSpace(r.Header.Get("Authorization"))
	const prefix = "Bearer "
	var supplied string
	if len(auth) > len(prefix) && strings.EqualFold(auth[:len(prefix)], prefix) {
		supplied = strings.TrimSpace(auth[len(prefix):])
	}
	if supplied == "" {
		// Optional query fallback for external players that cannot set headers
		supplied = strings.TrimSpace(r.URL.Query().Get("token"))
	}
	if len(supplied) != len(s.token) {
		return false
	}
	return subtle.ConstantTimeCompare([]byte(supplied), []byte(s.token)) == 1
}

func (s *Server) routes() {
	s.mux.HandleFunc("/api/v1/health", s.handleHealth)
	s.mux.HandleFunc("/api/v1/tasks", s.handleTasks)
	s.mux.HandleFunc("/api/v1/tasks/", s.handleTaskByID)
	s.mux.HandleFunc("/api/v1/files", s.handleFiles)
	s.mux.HandleFunc("/api/v1/files/", s.handleFileByID)
	s.mux.HandleFunc("/api/v1/comics/upload", s.handleComicUpload)
	s.mux.HandleFunc("/api/v1/vault/info", s.handleVaultInfo)
	s.mux.HandleFunc("/api/v1/vault/tasks", s.handleVaultTasks)
	s.mux.HandleFunc("/api/v1/vault/files", s.handleVaultFiles)
	s.mux.HandleFunc("/api/v1/vault/files/", s.handleVaultFileByID)
	s.mux.HandleFunc("/api/v1/vault/upload", s.handleVaultUpload)
	s.mux.HandleFunc("/api/v1/vault/import/", s.handleVaultImport)
}

func (s *Server) handleHealth(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		writeError(w, http.StatusMethodNotAllowed, "method not allowed")
		return
	}
	writeJSON(w, http.StatusOK, s.manager.Health(r.Context()))
}

func (s *Server) handleTasks(w http.ResponseWriter, r *http.Request) {
	switch r.Method {
	case http.MethodGet:
		writeJSON(w, http.StatusOK, map[string]any{
			"tasks": s.manager.ListTasks(),
		})
	case http.MethodPost:
		body, err := io.ReadAll(io.LimitReader(r.Body, 16*1024*1024))
		if err != nil {
			writeError(w, http.StatusBadRequest, "failed to read request body")
			return
		}
		var req worker.CreateTaskRequest
		if err := json.Unmarshal(body, &req); err != nil {
			writeError(w, http.StatusBadRequest, "invalid JSON payload: "+err.Error())
			return
		}
		res, err := s.manager.Enqueue(req)
		if err != nil {
			writeError(w, http.StatusBadRequest, err.Error())
			return
		}
		status := http.StatusCreated
		if res.AlreadyActive {
			status = http.StatusOK
		}
		writeJSON(w, status, res)
	default:
		writeError(w, http.StatusMethodNotAllowed, "method not allowed")
	}
}

func (s *Server) handleTaskByID(w http.ResponseWriter, r *http.Request) {
	rest := strings.TrimPrefix(r.URL.Path, "/api/v1/tasks/")
	parts := strings.Split(strings.Trim(rest, "/"), "/")
	if len(parts) == 0 || parts[0] == "" {
		writeError(w, http.StatusNotFound, "task id required")
		return
	}
	id := parts[0]

	if len(parts) == 1 {
		switch r.Method {
		case http.MethodGet:
			t := s.manager.GetTask(id)
			if t == nil {
				writeError(w, http.StatusNotFound, "task not found")
				return
			}
			writeJSON(w, http.StatusOK, t)
		case http.MethodDelete:
			if err := s.manager.DeleteTask(id); err != nil {
				if errors.Is(err, os.ErrNotExist) {
					writeError(w, http.StatusNotFound, "task not found")
					return
				}
				writeError(w, http.StatusInternalServerError, err.Error())
				return
			}
			writeJSON(w, http.StatusOK, map[string]any{"deleted": true})
		default:
			writeError(w, http.StatusMethodNotAllowed, "method not allowed")
		}
		return
	}

	if len(parts) == 2 && r.Method == http.MethodPost {
		action := parts[1]
		var (
			t   *worker.RemoteTask
			err error
		)
		switch action {
		case "pause":
			t, err = s.manager.PauseTask(id)
		case "resume", "retry":
			var req struct {
				VaultKeyB64 string `json:"vaultKeyB64"`
			}
			if r.Body != nil {
				if body, rErr := io.ReadAll(io.LimitReader(r.Body, 16*1024)); rErr == nil && len(bytes.TrimSpace(body)) > 0 {
					_ = json.Unmarshal(body, &req)
				}
			}
			t, err = s.manager.ResumeOrRetryTask(id, req.VaultKeyB64)
		default:
			writeError(w, http.StatusNotFound, "unknown action")
			return
		}
		if err != nil {
			if errors.Is(err, os.ErrNotExist) {
				writeError(w, http.StatusNotFound, "task not found")
				return
			}
			writeError(w, http.StatusBadRequest, err.Error())
			return
		}
		writeJSON(w, http.StatusOK, t)
		return
	}

	writeError(w, http.StatusNotFound, "not found")
}

func (s *Server) handleFiles(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		writeError(w, http.StatusMethodNotAllowed, "method not allowed")
		return
	}
	files := s.manager.RefreshLibrary()
	writeJSON(w, http.StatusOK, map[string]any{
		"files": files,
	})
}

func (s *Server) handleFileByID(w http.ResponseWriter, r *http.Request) {
	rest := strings.TrimPrefix(r.URL.Path, "/api/v1/files/")
	parts := strings.Split(strings.Trim(rest, "/"), "/")
	if len(parts) == 0 || parts[0] == "" {
		writeError(w, http.StatusNotFound, "file id required")
		return
	}
	id := parts[0]

	if len(parts) == 1 {
		switch r.Method {
		case http.MethodGet:
			f := s.manager.GetFile(id)
			if f == nil {
				writeError(w, http.StatusNotFound, "file not found")
				return
			}
			writeJSON(w, http.StatusOK, f)
		case http.MethodDelete:
			if err := s.manager.DeleteFile(id); err != nil {
				if errors.Is(err, os.ErrNotExist) {
					writeError(w, http.StatusNotFound, "file not found")
					return
				}
				if errors.Is(err, worker.ErrImportInProgress) {
					writeError(w, http.StatusConflict, err.Error())
					return
				}
				writeError(w, http.StatusInternalServerError, err.Error())
				return
			}
			writeJSON(w, http.StatusOK, map[string]any{"deleted": true})
		default:
			writeError(w, http.StatusMethodNotAllowed, "method not allowed")
		}
		return
	}

	if len(parts) == 2 && parts[1] == "thumb" && r.Method == http.MethodPut {
		s.handleUploadPublicThumbnail(w, r, id)
		return
	}

	if len(parts) == 2 && (r.Method == http.MethodGet || r.Method == http.MethodHead) {
		switch parts[1] {
		case "stream":
			s.serveFileStream(w, r, id)
			return
		case "thumb":
			s.serveThumbnail(w, r, id)
			return
		case "pages":
			s.serveComicPagesList(w, r, id)
			return
		}
	}

	if len(parts) == 3 && parts[1] == "pages" && (r.Method == http.MethodGet || r.Method == http.MethodHead) {
		idx, err := strconv.Atoi(parts[2])
		if err != nil || idx < 0 {
			writeError(w, http.StatusBadRequest, "invalid page index")
			return
		}
		s.serveComicPage(w, r, id, idx)
		return
	}

	writeError(w, http.StatusNotFound, "not found")
}

func (s *Server) serveFileStream(w http.ResponseWriter, r *http.Request, id string) {
	rf := s.manager.GetFile(id)
	if rf == nil {
		// Refresh once in case file was recently dropped into outputDir
		s.manager.RefreshLibrary()
		rf = s.manager.GetFile(id)
	}
	if rf == nil {
		writeError(w, http.StatusNotFound, "file not found")
		return
	}

	f, err := os.Open(rf.FilePath)
	if err != nil {
		writeError(w, http.StatusNotFound, "file unavailable on disk")
		return
	}
	defer f.Close()

	fi, err := f.Stat()
	if err != nil {
		writeError(w, http.StatusInternalServerError, err.Error())
		return
	}

	ext := strings.ToLower(filepath.Ext(rf.FileName))
	switch ext {
	case ".mp4":
		w.Header().Set("Content-Type", "video/mp4")
	case ".ts":
		w.Header().Set("Content-Type", "video/mp2t")
	case ".cbz":
		w.Header().Set("Content-Type", "application/vnd.comicbook+zip")
	default:
		w.Header().Set("Content-Type", "application/octet-stream")
	}
	w.Header().Set("Accept-Ranges", "bytes")
	w.Header().Set("ETag", fmt.Sprintf(`"%s-%d-%d"`, rf.ID, fi.Size(), fi.ModTime().Unix()))
	w.Header().Set("Content-Disposition", fmt.Sprintf(`inline; filename*=UTF-8''%s`, url.PathEscape(rf.FileName)))

	// http.ServeContent handles Range / 206 Partial Content, If-Range, HEAD, and ETag automatically.
	http.ServeContent(w, r, rf.FileName, fi.ModTime(), f)
}

func (s *Server) serveThumbnail(w http.ResponseWriter, r *http.Request, id string) {
	thumbPath, err := s.manager.EnsurePublicThumbnail(r.Context(), id)
	if err != nil {
		writeError(w, http.StatusNotFound, "thumbnail unavailable")
		return
	}
	f, err := os.Open(thumbPath)
	if err != nil {
		writeError(w, http.StatusNotFound, "thumbnail unavailable")
		return
	}
	defer f.Close()
	fi, err := f.Stat()
	if err != nil {
		writeError(w, http.StatusInternalServerError, err.Error())
		return
	}
	w.Header().Set("Content-Type", detectThumbContentType(f))
	w.Header().Set("ETag", fmt.Sprintf(`"th-%s-%d-%d"`, id, fi.Size(), fi.ModTime().UnixNano()))
	w.Header().Set("Cache-Control", "public, max-age=300, must-revalidate")
	http.ServeContent(w, r, id+".jpg", fi.ModTime(), f)
}

func (s *Server) handleUploadPublicThumbnail(w http.ResponseWriter, r *http.Request, id string) {
	raw, err := io.ReadAll(io.LimitReader(r.Body, 4*1024*1024+1))
	if err != nil {
		writeError(w, http.StatusBadRequest, "failed to read thumbnail body")
		return
	}
	if len(raw) > 4*1024*1024 {
		writeError(w, http.StatusRequestEntityTooLarge, "thumbnail exceeds 4 MiB limit")
		return
	}
	written, err := s.manager.SavePublicThumbnail(id, raw)
	if err != nil {
		if errors.Is(err, os.ErrNotExist) {
			writeError(w, http.StatusNotFound, "file not found")
			return
		}
		writeError(w, http.StatusBadRequest, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"id":           id,
		"hasThumbnail": true,
		"sizeBytes":    written,
	})
}

func detectThumbContentType(f *os.File) string {
	var head [12]byte
	n, _ := f.ReadAt(head[:], 0)
	if n >= 4 && head[0] == 0x89 && head[1] == 0x50 && head[2] == 0x4E && head[3] == 0x47 {
		return "image/png"
	}
	if n >= 12 && string(head[0:4]) == "RIFF" && string(head[8:12]) == "WEBP" {
		return "image/webp"
	}
	return "image/jpeg"
}

func (s *Server) serveComicPagesList(w http.ResponseWriter, r *http.Request, id string) {
	summary, err := s.manager.InspectComicPages(id)
	if err != nil {
		if errors.Is(err, os.ErrNotExist) {
			writeError(w, http.StatusNotFound, "comic not found")
			return
		}
		writeError(w, http.StatusBadRequest, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"pageCount": summary.PageCount,
		"pages":     summary.PageNames,
	})
}

func (s *Server) serveComicPage(w http.ResponseWriter, r *http.Request, id string, index int) {
	maxWidth, _ := strconv.Atoi(strings.TrimSpace(r.URL.Query().Get("maxWidth")))
	quality, _ := strconv.Atoi(strings.TrimSpace(r.URL.Query().Get("q")))
	if maxWidth < 0 {
		maxWidth = 0
	}
	if quality <= 0 || quality > 100 {
		quality = 82
	}

	rc, contentType, contentLength, baseEtag, err := s.manager.OpenComicPageStream(id, index)
	if err != nil {
		if errors.Is(err, os.ErrNotExist) {
			writeError(w, http.StatusNotFound, "comic page not found")
			return
		}
		writeError(w, http.StatusBadRequest, err.Error())
		return
	}
	defer rc.Close()

	etag := baseEtag
	if maxWidth > 0 {
		etag = fmt.Sprintf(`"%s-w%d-q%d"`, strings.Trim(baseEtag, `"`), maxWidth, quality)
	}
	if inm := strings.TrimSpace(r.Header.Get("If-None-Match")); inm != "" && inm == etag {
		w.Header().Set("ETag", etag)
		w.Header().Set("Cache-Control", "public, max-age=86400, immutable")
		w.WriteHeader(http.StatusNotModified)
		return
	}

	// Fast zero-copy streaming path (default original quality): avoids buffering whole pages in router RAM
	if maxWidth == 0 {
		w.Header().Set("Content-Type", contentType)
		w.Header().Set("ETag", etag)
		w.Header().Set("Cache-Control", "public, max-age=86400, immutable")
		if contentLength > 0 {
			w.Header().Set("Content-Length", strconv.FormatInt(contentLength, 10))
		}
		w.WriteHeader(http.StatusOK)
		if r.Method != http.MethodHead {
			_, _ = io.Copy(w, rc)
		}
		return
	}

	// Optional smooth-mode server transcode for slow remote links (public comics only)
	raw, err := io.ReadAll(io.LimitReader(rc, 40*1024*1024))
	if err != nil {
		writeError(w, http.StatusInternalServerError, err.Error())
		return
	}
	outBytes, outCT := comic.TranscodePageIfNeeded(raw, contentType, maxWidth, quality)
	w.Header().Set("Content-Type", outCT)
	w.Header().Set("ETag", etag)
	w.Header().Set("Cache-Control", "public, max-age=86400, immutable")
	w.Header().Set("Content-Length", strconv.Itoa(len(outBytes)))
	w.WriteHeader(http.StatusOK)
	if r.Method != http.MethodHead {
		_, _ = w.Write(outBytes)
	}
}

func (s *Server) handleComicUpload(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeError(w, http.StatusMethodNotAllowed, "method not allowed")
		return
	}
	rawTitle := strings.TrimSpace(r.Header.Get("X-Comic-Title"))
	if decoded, err := url.PathUnescape(rawTitle); err == nil && decoded != "" {
		rawTitle = decoded
	}
	isPrivate := strings.EqualFold(strings.TrimSpace(r.Header.Get("X-Comic-Private")), "true")
	var key []byte
	if isPrivate {
		k, err := decodeBase64Key32(r.Header.Get("X-Vault-Key-B64"))
		if err != nil {
			writeError(w, http.StatusBadRequest, err.Error())
			return
		}
		key = k
		defer func() {
			for i := range key {
				key[i] = 0
			}
		}()
	}

	rf, vf, err := s.manager.UploadComicCbz(rawTitle, r.Body, isPrivate, key)
	if err != nil {
		writeError(w, http.StatusBadRequest, err.Error())
		return
	}
	if isPrivate {
		writeJSON(w, http.StatusCreated, map[string]any{
			"vaultFile": vf,
		})
		return
	}
	writeJSON(w, http.StatusCreated, map[string]any{
		"file": rf,
	})
}

func (s *Server) handleVaultInfo(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		writeError(w, http.StatusMethodNotAllowed, "method not allowed")
		return
	}
	info, err := s.manager.VaultInfo()
	if err != nil {
		writeError(w, http.StatusInternalServerError, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, info)
}

func (s *Server) handleVaultTasks(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		writeError(w, http.StatusMethodNotAllowed, "method not allowed")
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"tasks": s.manager.ListVaultTasks(),
	})
}

func (s *Server) handleVaultFiles(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		writeError(w, http.StatusMethodNotAllowed, "method not allowed")
		return
	}
	files, err := s.manager.ListVaultFiles()
	if err != nil {
		writeError(w, http.StatusInternalServerError, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"files": files,
	})
}

func (s *Server) handleVaultFileByID(w http.ResponseWriter, r *http.Request) {
	rest := strings.TrimPrefix(r.URL.Path, "/api/v1/vault/files/")
	parts := strings.Split(strings.Trim(rest, "/"), "/")
	if len(parts) == 0 || parts[0] == "" {
		writeError(w, http.StatusNotFound, "vault file id required")
		return
	}
	id := parts[0]

	if len(parts) == 1 && r.Method == http.MethodDelete {
		if err := s.manager.DeleteVaultFile(id); err != nil {
			if errors.Is(err, os.ErrNotExist) {
				writeError(w, http.StatusNotFound, "vault file not found")
				return
			}
			writeError(w, http.StatusInternalServerError, err.Error())
			return
		}
		writeJSON(w, http.StatusOK, map[string]any{"deleted": true})
		return
	}

	if len(parts) == 2 && parts[1] == "stream" && (r.Method == http.MethodGet || r.Method == http.MethodHead) {
		blobPath, err := s.manager.GetVaultBlobPath(id)
		if err != nil {
			writeError(w, http.StatusNotFound, "vault file not found")
			return
		}
		f, err := os.Open(blobPath)
		if err != nil {
			writeError(w, http.StatusNotFound, "vault file unavailable")
			return
		}
		defer f.Close()
		fi, err := f.Stat()
		if err != nil {
			writeError(w, http.StatusInternalServerError, err.Error())
			return
		}
		w.Header().Set("Content-Type", "application/octet-stream")
		w.Header().Set("Accept-Ranges", "bytes")
		w.Header().Set("Cache-Control", "no-store")
		w.Header().Set("ETag", fmt.Sprintf(`"v-%s-%d"`, id, fi.Size()))
		http.ServeContent(w, r, id+".enc", fi.ModTime(), f)
		return
	}

	if len(parts) == 2 && parts[1] == "thumb" && r.Method == http.MethodPut {
		s.handleUploadVaultThumbnail(w, r, id)
		return
	}

	if len(parts) == 2 && parts[1] == "thumb" && (r.Method == http.MethodGet || r.Method == http.MethodHead) {
		thumbPath, err := s.manager.GetVaultThumbPath(id)
		if err != nil {
			writeError(w, http.StatusNotFound, "vault thumbnail not found")
			return
		}
		f, err := os.Open(thumbPath)
		if err != nil {
			writeError(w, http.StatusNotFound, "vault thumbnail unavailable")
			return
		}
		defer f.Close()
		fi, err := f.Stat()
		if err != nil {
			writeError(w, http.StatusInternalServerError, err.Error())
			return
		}
		w.Header().Set("Content-Type", "application/octet-stream")
		w.Header().Set("Cache-Control", "no-store")
		w.Header().Set("ETag", fmt.Sprintf(`"vt-%s-%d-%d"`, id, fi.Size(), fi.ModTime().UnixNano()))
		http.ServeContent(w, r, id+".tenc", fi.ModTime(), f)
		return
	}

	writeError(w, http.StatusNotFound, "not found")
}

func (s *Server) handleUploadVaultThumbnail(w http.ResponseWriter, r *http.Request, id string) {
	encBytes, err := io.ReadAll(io.LimitReader(r.Body, 4*1024*1024+1))
	if err != nil {
		writeError(w, http.StatusBadRequest, "failed to read encrypted thumbnail body")
		return
	}
	if len(encBytes) > 4*1024*1024 {
		writeError(w, http.StatusRequestEntityTooLarge, "encrypted thumbnail exceeds 4 MiB limit")
		return
	}
	if err := s.manager.SaveVaultThumbnail(id, encBytes); err != nil {
		if errors.Is(err, os.ErrNotExist) {
			writeError(w, http.StatusNotFound, "vault file not found")
			return
		}
		writeError(w, http.StatusBadRequest, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"id":           id,
		"hasThumbnail": true,
		"encSizeBytes": len(encBytes),
	})
}

func (s *Server) handleVaultUpload(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeError(w, http.StatusMethodNotAllowed, "method not allowed")
		return
	}
	metaB64 := strings.TrimSpace(r.Header.Get("X-Vault-Meta-Enc-B64"))
	if metaB64 == "" {
		writeError(w, http.StatusBadRequest, "X-Vault-Meta-Enc-B64 header is required")
		return
	}
	metaEnc, err := base64.StdEncoding.DecodeString(metaB64)
	if err != nil || len(metaEnc) < 28 {
		writeError(w, http.StatusBadRequest, "invalid X-Vault-Meta-Enc-B64")
		return
	}
	var thumbEnc []byte
	if rawThumb := strings.TrimSpace(r.Header.Get("X-Vault-Thumb-Enc-B64")); rawThumb != "" {
		decoded, tErr := base64.StdEncoding.DecodeString(rawThumb)
		if tErr != nil || len(decoded) < 28 {
			writeError(w, http.StatusBadRequest, "invalid X-Vault-Thumb-Enc-B64")
			return
		}
		thumbEnc = decoded
	}

	vf, err := s.manager.UploadEncryptedVaultBlob(r.Body, metaEnc, thumbEnc)
	if err != nil {
		writeError(w, http.StatusBadRequest, err.Error())
		return
	}
	writeJSON(w, http.StatusCreated, map[string]any{
		"vaultFile": vf,
	})
}

func (s *Server) handleVaultImport(w http.ResponseWriter, r *http.Request) {
	rest := strings.Trim(strings.TrimPrefix(r.URL.Path, "/api/v1/vault/import/"), "/")
	if rest == "" {
		writeError(w, http.StatusNotFound, "file id required")
		return
	}
	parts := strings.Split(rest, "/")
	if len(parts) == 2 && parts[1] == "progress" {
		if r.Method != http.MethodGet {
			writeError(w, http.StatusMethodNotAllowed, "method not allowed")
			return
		}
		p := s.manager.GetVaultImportProgress(parts[0])
		if p == nil {
			writeError(w, http.StatusNotFound, "no active import progress")
			return
		}
		writeJSON(w, http.StatusOK, p)
		return
	}
	if len(parts) != 1 {
		writeError(w, http.StatusNotFound, "not found")
		return
	}
	if r.Method != http.MethodPost {
		writeError(w, http.StatusMethodNotAllowed, "method not allowed")
		return
	}
	fileID := parts[0]
	body, err := io.ReadAll(io.LimitReader(r.Body, 16*1024))
	if err != nil {
		writeError(w, http.StatusBadRequest, "failed to read body")
		return
	}
	var req worker.VaultImportRequest
	if err := json.Unmarshal(body, &req); err != nil {
		writeError(w, http.StatusBadRequest, "invalid JSON")
		return
	}
	key, err := decodeBase64Key32(req.VaultKeyB64)
	if err != nil {
		writeError(w, http.StatusBadRequest, err.Error())
		return
	}
	defer func() {
		for i := range key {
			key[i] = 0
		}
	}()

	vf, err := s.manager.ImportPublicFileToVault(fileID, key)
	if err != nil {
		if errors.Is(err, os.ErrNotExist) {
			writeError(w, http.StatusNotFound, "file not found")
			return
		}
		if errors.Is(err, worker.ErrImportInProgress) {
			writeError(w, http.StatusConflict, err.Error())
			return
		}
		writeError(w, http.StatusInternalServerError, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, vf)
}

func decodeBase64Key32(raw string) ([]byte, error) {
	b, err := base64.StdEncoding.DecodeString(strings.TrimSpace(raw))
	if err != nil || len(b) != 32 {
		return nil, errors.New("vaultKeyB64 must decode to 32 bytes")
	}
	return b, nil
}

func writeJSON(w http.ResponseWriter, status int, payload any) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(payload)
}

func writeError(w http.ResponseWriter, status int, msg string) {
	writeJSON(w, status, map[string]any{
		"error": msg,
	})
}
