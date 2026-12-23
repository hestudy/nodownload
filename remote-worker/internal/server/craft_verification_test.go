package server

import (
	"bufio"
	"bytes"
	"crypto/rand"
	"encoding/base64"
	"encoding/json"
	"fmt"
	"io"
	mrand "math/rand"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/nodownload/remote-worker/internal/vaultcrypto"
	"github.com/nodownload/remote-worker/internal/worker"
)

func testSeed(t *testing.T) int64 {
	t.Helper()
	if raw := strings.TrimSpace(os.Getenv("SEED")); raw != "" {
		v, err := strconv.ParseInt(raw, 10, 64)
		if err == nil {
			return v
		}
	}
	return 20261223
}

func newTestServerEnv(t *testing.T, token string) (string, string, *worker.Manager, *httptest.Server) {
	t.Helper()
	tmpDir := t.TempDir()
	outputDir := filepath.Join(tmpDir, "noDownload")
	workDir := filepath.Join(tmpDir, ".nodownload_work")
	mgr, err := worker.NewManager(worker.Config{
		OutputDir:       outputDir,
		WorkDir:         workDir,
		FFmpegPath:      "/nonexistent/ffmpeg",
		AutoRetryDelays: []time.Duration{},
	})
	if err != nil {
		t.Fatalf("NewManager failed: %v", err)
	}
	srv := httptest.NewServer(New(mgr, token))
	t.Cleanup(func() {
		srv.Close()
		mgr.Close()
	})
	return outputDir, workDir, mgr, srv
}

// doAPIReqErr is safe to call from child goroutines (never calls t.Fatalf).
func doAPIReqErr(client *http.Client, baseURL, token, method, path string, body any, extraHeaders map[string]string) (*http.Response, error) {
	var rdr io.Reader
	if body != nil {
		switch v := body.(type) {
		case string:
			rdr = strings.NewReader(v)
		case []byte:
			rdr = bytes.NewReader(v)
		default:
			b, err := json.Marshal(v)
			if err != nil {
				return nil, fmt.Errorf("marshal body: %w", err)
			}
			rdr = bytes.NewReader(b)
		}
	}
	req, err := http.NewRequest(method, baseURL+path, rdr)
	if err != nil {
		return nil, fmt.Errorf("NewRequest(%s %s): %w", method, path, err)
	}
	if token != "" {
		req.Header.Set("Authorization", "Bearer "+token)
	}
	for k, v := range extraHeaders {
		req.Header.Set(k, v)
	}
	return client.Do(req)
}

func doAPIReq(t *testing.T, client *http.Client, baseURL, token, method, path string, body any, extraHeaders map[string]string) *http.Response {
	t.Helper()
	resp, err := doAPIReqErr(client, baseURL, token, method, path, body, extraHeaders)
	if err != nil {
		t.Fatalf("Do(%s %s): %v", method, path, err)
	}
	return resp
}

func mustDecodeJSON(t *testing.T, resp *http.Response, wantStatus int, dst any) {
	t.Helper()
	defer resp.Body.Close()
	raw, err := io.ReadAll(resp.Body)
	if err != nil {
		t.Fatalf("ReadAll: %v", err)
	}
	if resp.StatusCode != wantStatus {
		t.Fatalf("unexpected HTTP status %d (want %d): %s", resp.StatusCode, wantStatus, string(raw))
	}
	if dst != nil {
		if err := json.Unmarshal(raw, dst); err != nil {
			t.Fatalf("json.Unmarshal into %T failed: %v (body=%s)", dst, err, string(raw))
		}
	}
}

func TestVaultImportEndToEndProgressAtomicityAndRestartDurability(t *testing.T) {
	const token = "verify-craft-token"
	outputDir, workDir, mgr, srv := newTestServerEnv(t, token)

	// 12 MB fixture ensures import encryption spans multiple 256KB blocks + progress intervals
	plainData := make([]byte, 12*1024*1024+37)
	if _, err := rand.Read(plainData); err != nil {
		t.Fatal(err)
	}
	publicPath := filepath.Join(outputDir, "import_subject.mp4")
	if err := os.WriteFile(publicPath, plainData, 0o644); err != nil {
		t.Fatal(err)
	}

	var filesList struct {
		Files []worker.RemoteFile `json:"files"`
	}
	mustDecodeJSON(t, doAPIReq(t, srv.Client(), srv.URL, token, http.MethodGet, "/api/v1/files", nil, nil), http.StatusOK, &filesList)
	if len(filesList.Files) != 1 {
		t.Fatalf("expected 1 public file, got %d", len(filesList.Files))
	}
	pubID := filesList.Files[0].ID

	// Hostile / invalid import requests MUST return 400/404 and leave public file completely intact
	badCases := []struct {
		name     string
		method   string
		path     string
		body     any
		wantCode int
	}{
		{"malformed JSON", http.MethodPost, "/api/v1/vault/import/" + pubID, "{not-json", http.StatusBadRequest},
		{"short key", http.MethodPost, "/api/v1/vault/import/" + pubID, map[string]string{"vaultKeyB64": base64.StdEncoding.EncodeToString(make([]byte, 16))}, http.StatusBadRequest},
		{"empty key", http.MethodPost, "/api/v1/vault/import/" + pubID, map[string]string{"vaultKeyB64": ""}, http.StatusBadRequest},
		{"missing file", http.MethodPost, "/api/v1/vault/import/nonexistentid123", map[string]string{"vaultKeyB64": base64.StdEncoding.EncodeToString(make([]byte, 32))}, http.StatusNotFound},
		{"idle progress", http.MethodGet, "/api/v1/vault/import/" + pubID + "/progress", nil, http.StatusNotFound},
	}
	for _, tc := range badCases {
		resp := doAPIReq(t, srv.Client(), srv.URL, token, tc.method, tc.path, tc.body, nil)
		resp.Body.Close()
		if resp.StatusCode != tc.wantCode {
			t.Fatalf("case %q: got status %d want %d", tc.name, resp.StatusCode, tc.wantCode)
		}
	}

	if _, err := os.Stat(publicPath); err != nil {
		t.Fatalf("public file was mutated/deleted by invalid import request: %v", err)
	}

	var vInfo worker.VaultInfoResponse
	mustDecodeJSON(t, doAPIReq(t, srv.Client(), srv.URL, token, http.MethodGet, "/api/v1/vault/info", nil, nil), http.StatusOK, &vInfo)
	salt, err := base64.StdEncoding.DecodeString(vInfo.SaltBase64)
	if err != nil || len(salt) != 16 {
		t.Fatalf("invalid vault salt: err=%v len=%d", err, len(salt))
	}
	key := vaultcrypto.DeriveKeyPBKDF2SHA256([]byte("654321"), salt, 1000, 32)
	keyB64 := base64.StdEncoding.EncodeToString(key)

	// Fire two synchronized concurrent imports + progress poller (no t.Fatalf inside goroutines)
	startBarrier := make(chan struct{})
	stopPoll := make(chan struct{})
	var progressSeen atomic.Bool
	var lastProgressBytes atomic.Int64
	var pollErrCount atomic.Int32
	var pollWG sync.WaitGroup

	pollWG.Add(1)
	go func() {
		defer pollWG.Done()
		<-startBarrier
		for {
			select {
			case <-stopPoll:
				return
			default:
				pResp, pErr := doAPIReqErr(srv.Client(), srv.URL, token, http.MethodGet, "/api/v1/vault/import/"+pubID+"/progress", nil, nil)
				if pErr != nil {
					pollErrCount.Add(1)
					return
				}
				if pResp.StatusCode == http.StatusOK {
					var prog worker.VaultImportProgress
					if json.NewDecoder(pResp.Body).Decode(&prog) == nil &&
						prog.FileID == pubID &&
						prog.TotalBytes == int64(len(plainData)) {
						prev := lastProgressBytes.Load()
						if prog.BytesProcessed >= prev {
							lastProgressBytes.Store(prog.BytesProcessed)
							progressSeen.Store(true)
						}
					}
				}
				pResp.Body.Close()
				time.Sleep(1 * time.Millisecond)
			}
		}
	}()

	type importResult struct {
		code int
		body string
		err  error
	}
	results := make([]importResult, 2)
	var importWG sync.WaitGroup
	for i := 0; i < 2; i++ {
		importWG.Add(1)
		go func(idx int) {
			defer importWG.Done()
			<-startBarrier
			resp, rErr := doAPIReqErr(srv.Client(), srv.URL, token, http.MethodPost, "/api/v1/vault/import/"+pubID, map[string]string{
				"vaultKeyB64": keyB64,
			}, nil)
			if rErr != nil {
				results[idx] = importResult{err: rErr}
				return
			}
			b, _ := io.ReadAll(resp.Body)
			resp.Body.Close()
			results[idx] = importResult{code: resp.StatusCode, body: string(b)}
		}(i)
	}
	close(startBarrier)
	importWG.Wait()
	close(stopPoll)
	pollWG.Wait()

	if pollErrCount.Load() != 0 {
		t.Fatalf("progress poller encountered %d transport errors", pollErrCount.Load())
	}
	for i, r := range results {
		if r.err != nil {
			t.Fatalf("import goroutine %d transport error: %v", i, r.err)
		}
	}
	codes := []int{results[0].code, results[1].code}
	sort.Ints(codes)
	if codes[0] != http.StatusOK || codes[1] != http.StatusConflict {
		t.Fatalf("concurrent duplicate import MUST return [200 409], got %v (bodies=[%s, %s])", codes, results[0].body, results[1].body)
	}
	if !progressSeen.Load() {
		t.Fatalf("expected live /api/v1/vault/import/%s/progress 200 response during 12MB encryption", pubID)
	}

	// Progress endpoint MUST return 404 once import finishes
	afterProg := doAPIReq(t, srv.Client(), srv.URL, token, http.MethodGet, "/api/v1/vault/import/"+pubID+"/progress", nil, nil)
	afterProg.Body.Close()
	if afterProg.StatusCode != http.StatusNotFound {
		t.Fatalf("expected 404 for progress after completion, got %d", afterProg.StatusCode)
	}

	// Plaintext public file MUST be deleted and absent from /api/v1/files
	if _, err := os.Stat(publicPath); !os.IsNotExist(err) {
		t.Fatalf("plaintext public file still exists after vault import")
	}
	var pubListAfter struct {
		Files []worker.RemoteFile `json:"files"`
	}
	mustDecodeJSON(t, doAPIReq(t, srv.Client(), srv.URL, token, http.MethodGet, "/api/v1/files", nil, nil), http.StatusOK, &pubListAfter)
	if len(pubListAfter.Files) != 0 {
		t.Fatalf("expected 0 public files after import, got %d", len(pubListAfter.Files))
	}

	// Real restart durability: close Manager, create fresh Manager on same dirs, verify vault file intact & byte-exact!
	srv.Close()
	mgr.Close()

	mgr2, err := worker.NewManager(worker.Config{
		OutputDir: outputDir,
		WorkDir:   workDir,
	})
	if err != nil {
		t.Fatalf("restart NewManager failed: %v", err)
	}
	defer mgr2.Close()
	srv2 := httptest.NewServer(New(mgr2, token))
	defer srv2.Close()

	var vfList struct {
		Files []worker.VaultEncryptedFile `json:"files"`
	}
	mustDecodeJSON(t, doAPIReq(t, srv2.Client(), srv2.URL, token, http.MethodGet, "/api/v1/vault/files", nil, nil), http.StatusOK, &vfList)
	if len(vfList.Files) != 1 {
		t.Fatalf("expected strictly 1 vault file after restart (no duplicate from race), got %d", len(vfList.Files))
	}

	// Stream arbitrary Range slice and verify strict HTTP 206 + Content-Range + byte-exact decryption
	vID := vfList.Files[0].ID
	hdrResp := doAPIReq(t, srv2.Client(), srv2.URL, token, http.MethodGet, "/api/v1/vault/files/"+vID+"/stream", nil, map[string]string{
		"Range": "bytes=0-31",
	})
	hdrBytes, err := io.ReadAll(hdrResp.Body)
	hdrResp.Body.Close()
	if err != nil || hdrResp.StatusCode != http.StatusPartialContent || len(hdrBytes) != 32 {
		t.Fatalf("expected 206 with 32-byte header, got status=%d len=%d err=%v", hdrResp.StatusCode, len(hdrBytes), err)
	}
	if !strings.HasPrefix(hdrResp.Header.Get("Content-Range"), "bytes 0-31/") {
		t.Fatalf("unexpected Content-Range header: %q", hdrResp.Header.Get("Content-Range"))
	}
	hdr, err := vaultcrypto.ParseHeader(hdrBytes)
	if err != nil || hdr.PlaintextLength != uint64(len(plainData)) {
		t.Fatalf("vault header mismatch after restart: err=%v hdr=%+v", err, hdr)
	}

	const checkOffset = 3_234_567
	const checkLen = 65_537
	rangeResp := doAPIReq(t, srv2.Client(), srv2.URL, token, http.MethodGet, "/api/v1/vault/files/"+vID+"/stream", nil, map[string]string{
		"Range": fmt.Sprintf("bytes=%d-%d", vaultcrypto.HeaderSize+checkOffset, vaultcrypto.HeaderSize+checkOffset+checkLen-1),
	})
	ctSlice, err := io.ReadAll(rangeResp.Body)
	rangeResp.Body.Close()
	if err != nil || rangeResp.StatusCode != http.StatusPartialContent || len(ctSlice) != checkLen {
		t.Fatalf("expected 206 with %d bytes, got status=%d len=%d err=%v", checkLen, rangeResp.StatusCode, len(ctSlice), err)
	}
	decSlice, err := vaultcrypto.DecryptRangeAt(key, hdr.BaseIV, checkOffset, ctSlice)
	if err != nil {
		t.Fatalf("DecryptRangeAt failed: %v", err)
	}
	if !bytes.Equal(decSlice, plainData[checkOffset:checkOffset+checkLen]) {
		t.Fatalf("decrypted slice after restart does not match original plaintext")
	}
}

func TestConcurrencyDoubleDeleteAndDeduplicationRaces(t *testing.T) {
	const token = "race-token"
	outputDir, workDir, mgr, srv := newTestServerEnv(t, token)

	// 1. Double DELETE on public file -> strictly [200 404] + removed from disk
	pubFile := filepath.Join(outputDir, "race_pub.mp4")
	if err := os.WriteFile(pubFile, []byte("0123456789abcdef"), 0o644); err != nil {
		t.Fatal(err)
	}
	files := mgr.RefreshLibrary()
	if len(files) != 1 {
		t.Fatalf("expected 1 public file, got %d", len(files))
	}
	pubID := files[0].ID

	pubCodes := fireConcurrentDeletes(t, srv, token, "/api/v1/files/"+pubID)
	if pubCodes[0] != http.StatusOK || pubCodes[1] != http.StatusNotFound {
		t.Fatalf("public file double DELETE expected [200 404], got %v", pubCodes)
	}
	if _, err := os.Stat(pubFile); !os.IsNotExist(err) {
		t.Fatalf("public file still present on disk after DELETE")
	}

	// 2. Double DELETE on vault file -> strictly [200 404] + .enc/.meta.enc removed from disk
	tmpPlain := filepath.Join(t.TempDir(), "vault_src.mp4")
	if err := os.WriteFile(tmpPlain, []byte("vault-delete-race-payload"), 0o644); err != nil {
		t.Fatal(err)
	}
	key := make([]byte, 32)
	_, _ = rand.Read(key)
	vf, err := mgr.EncryptMp4ToVault(tmpPlain, "Race Vault Video", key)
	if err != nil {
		t.Fatalf("EncryptMp4ToVault failed: %v", err)
	}
	vaultCodes := fireConcurrentDeletes(t, srv, token, "/api/v1/vault/files/"+vf.ID)
	if vaultCodes[0] != http.StatusOK || vaultCodes[1] != http.StatusNotFound {
		t.Fatalf("vault file double DELETE expected [200 404], got %v", vaultCodes)
	}
	if _, err := mgr.GetVaultBlobPath(vf.ID); !os.IsNotExist(err) {
		t.Fatalf("vault blob still exists on disk after DELETE")
	}

	// 3. Concurrent duplicate task enqueue over HTTP + direct Manager.Enqueue TOCTOU stress
	gate := make(chan struct{})
	upstream := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		select {
		case <-gate:
		case <-r.Context().Done():
		}
		w.WriteHeader(http.StatusNotFound)
	}))
	defer func() {
		close(gate)
		upstream.Close()
	}()

	const racers = 12
	enqueueStart := make(chan struct{})
	var wg sync.WaitGroup
	var createdCount atomic.Int32
	var dedupCount atomic.Int32
	var unexpectedCount atomic.Int32
	rawPl := fmt.Sprintf("#EXTM3U\n#EXTINF:2.0,\n%s/seg0.ts\n#EXT-X-ENDLIST\n", upstream.URL)
	for i := 0; i < racers; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			<-enqueueStart
			resp, rErr := doAPIReqErr(srv.Client(), srv.URL, token, http.MethodPost, "/api/v1/tasks", worker.CreateTaskRequest{
				Title:       "Dup Race",
				URL:         upstream.URL + "/movie.m3u8?token=1",
				Type:        worker.MediaTypeM3U8,
				RawM3u8Text: rawPl,
			}, nil)
			if rErr != nil {
				unexpectedCount.Add(1)
				return
			}
			defer resp.Body.Close()
			var res worker.CreateTaskResponse
			if err := json.NewDecoder(resp.Body).Decode(&res); err != nil {
				unexpectedCount.Add(1)
				return
			}
			if res.AlreadyActive && resp.StatusCode == http.StatusOK {
				dedupCount.Add(1)
			} else if !res.AlreadyActive && resp.StatusCode == http.StatusCreated {
				createdCount.Add(1)
			} else {
				unexpectedCount.Add(1)
			}
		}()
	}
	close(enqueueStart)
	wg.Wait()
	if unexpectedCount.Load() != 0 || createdCount.Load() != 1 || dedupCount.Load() != racers-1 {
		t.Fatalf("HTTP enqueue dedup failed: created=%d dedup=%d unexpected=%d", createdCount.Load(), dedupCount.Load(), unexpectedCount.Load())
	}

	for round := 0; round < 3; round++ {
		var directCreated atomic.Int32
		var directDedup atomic.Int32
		var dWG sync.WaitGroup
		barrier := make(chan struct{})
		url := fmt.Sprintf("%s/direct_race_%d.m3u8?k=1", upstream.URL, round)
		for i := 0; i < 16; i++ {
			dWG.Add(1)
			go func() {
				defer dWG.Done()
				<-barrier
				res, err := mgr.Enqueue(worker.CreateTaskRequest{
					Title:       "Direct Race",
					URL:         url,
					Type:        worker.MediaTypeM3U8,
					RawM3u8Text: rawPl,
				})
				if err != nil {
					t.Errorf("direct Enqueue error: %v", err)
					return
				}
				if res.AlreadyActive {
					directDedup.Add(1)
				} else {
					directCreated.Add(1)
				}
			}()
		}
		close(barrier)
		dWG.Wait()
		if directCreated.Load() != 1 || directDedup.Load() != 15 {
			t.Fatalf("round %d direct Enqueue race violated: created=%d dedup=%d", round, directCreated.Load(), directDedup.Load())
		}
	}

	// 4. Double DELETE on task -> strictly [200 404] + task workDir removed from disk
	tasks := mgr.ListTasks()
	if len(tasks) != 4 {
		t.Fatalf("expected 4 tasks in queue (1 HTTP + 3 direct rounds), got %d", len(tasks))
	}
	targetTaskID := tasks[0].ID
	taskCodes := fireConcurrentDeletes(t, srv, token, "/api/v1/tasks/"+targetTaskID)
	if taskCodes[0] != http.StatusOK || taskCodes[1] != http.StatusNotFound {
		t.Fatalf("task double DELETE expected [200 404], got %v", taskCodes)
	}
	if _, err := os.Stat(filepath.Join(workDir, targetTaskID)); !os.IsNotExist(err) {
		t.Fatalf("task workDir still exists on disk after DELETE")
	}
}

func fireConcurrentDeletes(t *testing.T, srv *httptest.Server, token, path string) []int {
	t.Helper()
	start := make(chan struct{})
	codes := make([]int, 2)
	errs := make([]error, 2)
	var wg sync.WaitGroup
	for i := 0; i < 2; i++ {
		wg.Add(1)
		go func(idx int) {
			defer wg.Done()
			<-start
			resp, err := doAPIReqErr(srv.Client(), srv.URL, token, http.MethodDelete, path, nil, nil)
			if err != nil {
				errs[idx] = err
				return
			}
			codes[idx] = resp.StatusCode
			resp.Body.Close()
		}(i)
	}
	close(start)
	wg.Wait()
	for i, err := range errs {
		if err != nil {
			t.Fatalf("concurrent DELETE %d transport error: %v", i, err)
		}
	}
	sort.Ints(codes)
	return codes
}

func TestSecurityBoundariesRawPathTraversalAndAuthIsolation(t *testing.T) {
	const token = "sec-token-xyz"
	_, workDir, _, srv := newTestServerEnv(t, token)

	decoySecret := filepath.Join(workDir, "outside_secret.jpg")
	if err := os.WriteFile(decoySecret, []byte("SECRET_OUTSIDE_THUMBS"), 0o600); err != nil {
		t.Fatal(err)
	}
	thumbsDir := filepath.Join(workDir, "thumbs")
	if err := os.MkdirAll(thumbsDir, 0o755); err != nil {
		t.Fatal(err)
	}
	orphanThumb := filepath.Join(thumbsDir, "unregistered_orphan.jpg")
	if err := os.WriteFile(orphanThumb, []byte("SECRET_ORPHAN_THUMB"), 0o600); err != nil {
		t.Fatal(err)
	}

	addr := strings.TrimPrefix(srv.URL, "http://")
	traversalTargets := []string{
		"/api/v1/files/unregistered_orphan/thumb",
		"/api/v1/files/..%2Foutside_secret/thumb",
		"/api/v1/files/../outside_secret/thumb",
		"/api/v1/files/../../etc/passwd/stream",
		"/api/v1/vault/files/..%2Fvault_salt.bin/stream",
		"/api/v1/vault/files/../../etc/passwd",
		"/api/v1/vault/import/..%2Foutside_secret/progress",
	}

	for _, rawPath := range traversalTargets {
		status, body, location := rawHTTPGet(t, addr, rawPath, "Bearer "+token)
		if status == http.StatusOK || strings.Contains(body, "SECRET_OUTSIDE_THUMBS") || strings.Contains(body, "SECRET_ORPHAN_THUMB") {
			t.Fatalf("SECURITY VIOLATION: raw path %q returned status=%d body=%q", rawPath, status, body)
		}
		if status == http.StatusMovedPermanently || status == http.StatusTemporaryRedirect {
			if location == "" {
				t.Fatalf("redirect %d without Location for %q", status, rawPath)
			}
			fStatus, fBody, _ := rawHTTPGet(t, addr, location, "Bearer "+token)
			if fStatus != http.StatusNotFound || strings.Contains(fBody, "SECRET_OUTSIDE_THUMBS") || strings.Contains(fBody, "SECRET_ORPHAN_THUMB") {
				t.Fatalf("SECURITY VIOLATION: redirect target %q from %q returned status=%d body=%q", location, rawPath, fStatus, fBody)
			}
		} else if status != http.StatusNotFound && status != http.StatusBadRequest {
			t.Fatalf("unexpected status %d for traversal path %q", status, rawPath)
		}

		unauthStatus, _, _ := rawHTTPGet(t, addr, rawPath, "")
		if unauthStatus != http.StatusUnauthorized {
			t.Fatalf("expected 401 without token on %q, got %d", rawPath, unauthStatus)
		}
	}
}

func rawHTTPGet(t *testing.T, addr, rawPath, authHeader string) (int, string, string) {
	t.Helper()
	conn, err := net.DialTimeout("tcp", addr, 3*time.Second)
	if err != nil {
		t.Fatalf("raw tcp dial %s: %v", addr, err)
	}
	defer conn.Close()
	_ = conn.SetDeadline(time.Now().Add(3 * time.Second))

	var reqBuf strings.Builder
	reqBuf.WriteString("GET " + rawPath + " HTTP/1.1\r\n")
	reqBuf.WriteString("Host: " + addr + "\r\n")
	if authHeader != "" {
		reqBuf.WriteString("Authorization: " + authHeader + "\r\n")
	}
	reqBuf.WriteString("Connection: close\r\n\r\n")

	if _, err := conn.Write([]byte(reqBuf.String())); err != nil {
		t.Fatalf("raw tcp write: %v", err)
	}
	resp, err := http.ReadResponse(bufio.NewReader(conn), nil)
	if err != nil {
		t.Fatalf("raw http ReadResponse(%s): %v", rawPath, err)
	}
	defer resp.Body.Close()
	body, _ := io.ReadAll(resp.Body)
	return resp.StatusCode, string(body), resp.Header.Get("Location")
}

func TestStatefulReferenceModelAcrossMutationsFaultsAndRestarts(t *testing.T) {
	seed := testSeed(t)
	rng := mrand.New(mrand.NewSource(seed))
	const token = "model-token"

	tmpDir := t.TempDir()
	outputDir := filepath.Join(tmpDir, "noDownload")
	workDir := filepath.Join(tmpDir, ".nodownload_work")

	startEnv := func() (*worker.Manager, *httptest.Server) {
		mgr, err := worker.NewManager(worker.Config{
			OutputDir:       outputDir,
			WorkDir:         workDir,
			FFmpegPath:      "/nonexistent/ffmpeg",
			AutoRetryDelays: []time.Duration{},
		})
		if err != nil {
			t.Fatalf("SEED=%d NewManager: %v", seed, err)
		}
		return mgr, httptest.NewServer(New(mgr, token))
	}

	mgr, srv := startEnv()
	defer func() {
		srv.Close()
		mgr.Close()
	}()

	var initInfo worker.VaultInfoResponse
	mustDecodeJSON(t, doAPIReq(t, srv.Client(), srv.URL, token, http.MethodGet, "/api/v1/vault/info", nil, nil), http.StatusOK, &initInfo)
	salt, err := base64.StdEncoding.DecodeString(initInfo.SaltBase64)
	if err != nil || len(salt) != 16 {
		t.Fatalf("SEED=%d invalid init salt", seed)
	}
	pinKey := vaultcrypto.DeriveKeyPBKDF2SHA256([]byte("246810"), salt, 1000, 32)
	keyB64 := base64.StdEncoding.EncodeToString(pinKey)

	type vaultModelEntry struct {
		title string
		data  []byte
	}

	// Independent abstract Reference Model
	publicModel := make(map[string][]byte)           // fileName -> plaintext bytes
	vaultModel := make(map[string]vaultModelEntry)   // vaultID -> {title, plaintext bytes}
	var history []string
	fileCounter := 0

	failWithReplay := func(format string, args ...any) {
		t.Helper()
		t.Fatalf("SEED=%d replay: SEED=%d go test -race -run TestStatefulReferenceModelAcrossMutationsFaultsAndRestarts ./internal/server\nrecent ops: %v\nfailure: %s",
			seed, seed, history[max(0, len(history)-12):], fmt.Sprintf(format, args...))
	}

	verifyModelInvariants := func(stepLabel string) {
		// 1. Public library matches publicModel (strict HTTP 200 + JSON decode)
		var fBody struct {
			Files []worker.RemoteFile `json:"files"`
		}
		mustDecodeJSON(t, doAPIReq(t, srv.Client(), srv.URL, token, http.MethodGet, "/api/v1/files", nil, nil), http.StatusOK, &fBody)
		if len(fBody.Files) != len(publicModel) {
			failWithReplay("[%s] public file count mismatch: live=%d model=%d", stepLabel, len(fBody.Files), len(publicModel))
		}
		seenIDs := make(map[string]struct{})
		for _, f := range fBody.Files {
			if _, dup := seenIDs[f.ID]; dup {
				failWithReplay("[%s] duplicate public file ID %s", stepLabel, f.ID)
			}
			seenIDs[f.ID] = struct{}{}
			expected, ok := publicModel[f.FileName]
			if !ok {
				failWithReplay("[%s] unexpected public file %q not in model", stepLabel, f.FileName)
			}
			if f.SizeBytes != int64(len(expected)) {
				failWithReplay("[%s] public file %q size mismatch: live=%d model=%d", stepLabel, f.FileName, f.SizeBytes, len(expected))
			}
		}

		// 2. Vault files AND decrypted GCM metadata match vaultModel
		var vBody struct {
			Files []worker.VaultEncryptedFile `json:"files"`
		}
		mustDecodeJSON(t, doAPIReq(t, srv.Client(), srv.URL, token, http.MethodGet, "/api/v1/vault/files", nil, nil), http.StatusOK, &vBody)
		if len(vBody.Files) != len(vaultModel) {
			failWithReplay("[%s] vault file count mismatch: live=%d model=%d", stepLabel, len(vBody.Files), len(vaultModel))
		}
		seenVault := make(map[string]struct{})
		for _, vf := range vBody.Files {
			if _, dup := seenVault[vf.ID]; dup {
				failWithReplay("[%s] duplicate vault ID %s", stepLabel, vf.ID)
			}
			seenVault[vf.ID] = struct{}{}
			expected, ok := vaultModel[vf.ID]
			if !ok {
				failWithReplay("[%s] unexpected vault ID %s not in model", stepLabel, vf.ID)
			}
			if vf.EncSizeBytes != int64(vaultcrypto.HeaderSize+len(expected.data)) {
				failWithReplay("[%s] vault ID %s enc size mismatch: live=%d model=%d", stepLabel, vf.ID, vf.EncSizeBytes, vaultcrypto.HeaderSize+len(expected.data))
			}
			encMeta, decErr := base64.StdEncoding.DecodeString(vf.MetaEncB64)
			if decErr != nil {
				failWithReplay("[%s] invalid metaEncB64 for %s: %v", stepLabel, vf.ID, decErr)
			}
			plainMetaBytes, gcmErr := vaultcrypto.DecryptBytesGCM(encMeta, pinKey)
			if gcmErr != nil {
				failWithReplay("[%s] GCM decrypt failed for %s: %v", stepLabel, vf.ID, gcmErr)
			}
			var meta struct {
				ID        string `json:"id"`
				Title     string `json:"title"`
				SizeBytes int64  `json:"sizeBytes"`
			}
			if jErr := json.Unmarshal(plainMetaBytes, &meta); jErr != nil {
				failWithReplay("[%s] meta JSON invalid for %s: %v", stepLabel, vf.ID, jErr)
			}
			if meta.ID != vf.ID || meta.Title != expected.title || meta.SizeBytes != int64(len(expected.data)) {
				failWithReplay("[%s] meta mismatch for %s: got=%+v wantTitle=%q wantSize=%d", stepLabel, vf.ID, meta, expected.title, len(expected.data))
			}
		}

		// 3. Derived aggregates in /health & /vault/info match raw counts
		var health worker.HealthResponse
		mustDecodeJSON(t, doAPIReq(t, srv.Client(), srv.URL, token, http.MethodGet, "/api/v1/health", nil, nil), http.StatusOK, &health)
		if health.LibraryCount != len(publicModel) {
			failWithReplay("[%s] health.LibraryCount=%d != model=%d", stepLabel, health.LibraryCount, len(publicModel))
		}

		var vi worker.VaultInfoResponse
		mustDecodeJSON(t, doAPIReq(t, srv.Client(), srv.URL, token, http.MethodGet, "/api/v1/vault/info", nil, nil), http.StatusOK, &vi)
		if vi.FileCount != len(vaultModel) {
			failWithReplay("[%s] vaultInfo.FileCount=%d != model=%d", stepLabel, vi.FileCount, len(vaultModel))
		}

		// 4. Zero leftover .tmp files across ALL storage directories
		for _, dir := range []string{
			outputDir,
			workDir,
			filepath.Join(tmpDir, ".nodownload_vault"),
			filepath.Join(tmpDir, ".nodownload_vault", "blobs"),
		} {
			entries, _ := os.ReadDir(dir)
			for _, e := range entries {
				if strings.HasSuffix(e.Name(), ".tmp") {
					failWithReplay("[%s] leftover temp file %s in %s", stepLabel, e.Name(), dir)
				}
			}
		}
	}

	const rounds = 3
	const stepsPerRound = 20
	for round := 0; round < rounds; round++ {
		for step := 0; step < stepsPerRound; step++ {
			op := rng.Intn(7)
			stepLabel := fmt.Sprintf("r%d-s%d-op%d", round, step, op)

			switch op {
			case 0, 1: // Create new public file
				fileCounter++
				name := fmt.Sprintf("clip_%d.mp4", fileCounter)
				size := 512 + rng.Intn(48*1024)
				payload := make([]byte, size)
				for i := range payload {
					payload[i] = byte(rng.Intn(256))
				}
				if err := os.WriteFile(filepath.Join(outputDir, name), payload, 0o644); err != nil {
					failWithReplay("write public file: %v", err)
				}
				publicModel[name] = payload
				history = append(history, "add_public("+name+")")

			case 2: // Import random public file into vault
				if len(publicModel) == 0 {
					continue
				}
				var fBody struct {
					Files []worker.RemoteFile `json:"files"`
				}
				mustDecodeJSON(t, doAPIReq(t, srv.Client(), srv.URL, token, http.MethodGet, "/api/v1/files", nil, nil), http.StatusOK, &fBody)
				pick := fBody.Files[rng.Intn(len(fBody.Files))]
				var vf worker.VaultEncryptedFile
				mustDecodeJSON(t, doAPIReq(t, srv.Client(), srv.URL, token, http.MethodPost, "/api/v1/vault/import/"+pick.ID, map[string]string{
					"vaultKeyB64": keyB64,
				}, nil), http.StatusOK, &vf)
				if vf.ID == "" {
					failWithReplay("import %s returned empty vault ID", pick.FileName)
				}
				vaultModel[vf.ID] = vaultModelEntry{
					title: strings.TrimSuffix(pick.FileName, filepath.Ext(pick.FileName)),
					data:  publicModel[pick.FileName],
				}
				delete(publicModel, pick.FileName)
				history = append(history, fmt.Sprintf("import(%s->%s)", pick.FileName, vf.ID))

			case 3: // Random-offset Range read & decrypt check on existing vault file (strict 206 check)
				if len(vaultModel) == 0 {
					continue
				}
				ids := make([]string, 0, len(vaultModel))
				for id := range vaultModel {
					ids = append(ids, id)
				}
				sort.Strings(ids)
				pickID := ids[rng.Intn(len(ids))]
				expected := vaultModel[pickID].data

				hdrResp := doAPIReq(t, srv.Client(), srv.URL, token, http.MethodGet, "/api/v1/vault/files/"+pickID+"/stream", nil, map[string]string{
					"Range": "bytes=0-31",
				})
				hdrBytes, rErr := io.ReadAll(hdrResp.Body)
				hdrResp.Body.Close()
				if rErr != nil || hdrResp.StatusCode != http.StatusPartialContent || len(hdrBytes) != 32 {
					failWithReplay("vault header Range(%s): status=%d len=%d err=%v", pickID, hdrResp.StatusCode, len(hdrBytes), rErr)
				}
				hdr, err := vaultcrypto.ParseHeader(hdrBytes)
				if err != nil {
					failWithReplay("ParseHeader(%s): %v", pickID, err)
				}
				off := rng.Intn(len(expected))
				length := 1 + rng.Intn(min(4096, len(expected)-off))
				ctResp := doAPIReq(t, srv.Client(), srv.URL, token, http.MethodGet, "/api/v1/vault/files/"+pickID+"/stream", nil, map[string]string{
					"Range": fmt.Sprintf("bytes=%d-%d", vaultcrypto.HeaderSize+off, vaultcrypto.HeaderSize+off+length-1),
				})
				ct, rErr := io.ReadAll(ctResp.Body)
				ctResp.Body.Close()
				if rErr != nil || ctResp.StatusCode != http.StatusPartialContent || len(ct) != length {
					failWithReplay("vault slice Range(%s): status=%d len=%d want=%d err=%v", pickID, ctResp.StatusCode, len(ct), length, rErr)
				}
				dec, err := vaultcrypto.DecryptRangeAt(pinKey, hdr.BaseIV, uint64(off), ct)
				if err != nil || !bytes.Equal(dec, expected[off:off+length]) {
					failWithReplay("vault range decrypt mismatch id=%s off=%d len=%d err=%v", pickID, off, length, err)
				}
				history = append(history, fmt.Sprintf("verify_vault_range(%s@%d+%d)", pickID, off, length))

			case 4: // Delete a random public file or vault file
				if rng.Intn(2) == 0 && len(publicModel) > 0 {
					var fBody struct {
						Files []worker.RemoteFile `json:"files"`
					}
					mustDecodeJSON(t, doAPIReq(t, srv.Client(), srv.URL, token, http.MethodGet, "/api/v1/files", nil, nil), http.StatusOK, &fBody)
					pick := fBody.Files[rng.Intn(len(fBody.Files))]
					mustDecodeJSON(t, doAPIReq(t, srv.Client(), srv.URL, token, http.MethodDelete, "/api/v1/files/"+pick.ID, nil, nil), http.StatusOK, nil)
					delete(publicModel, pick.FileName)
					history = append(history, "del_public("+pick.FileName+")")
				} else if len(vaultModel) > 0 {
					ids := make([]string, 0, len(vaultModel))
					for id := range vaultModel {
						ids = append(ids, id)
					}
					sort.Strings(ids)
					pickID := ids[rng.Intn(len(ids))]
					mustDecodeJSON(t, doAPIReq(t, srv.Client(), srv.URL, token, http.MethodDelete, "/api/v1/vault/files/"+pickID, nil, nil), http.StatusOK, nil)
					delete(vaultModel, pickID)
					history = append(history, "del_vault("+pickID+")")
				}

			case 5: // Inject hostile mutation against a LIVE public file ID (when present) -> MUST reject atomically with zero drift
				targetID := "deadbeef0000"
				if len(publicModel) > 0 {
					var fBody struct {
						Files []worker.RemoteFile `json:"files"`
					}
					mustDecodeJSON(t, doAPIReq(t, srv.Client(), srv.URL, token, http.MethodGet, "/api/v1/files", nil, nil), http.StatusOK, &fBody)
					if len(fBody.Files) > 0 {
						targetID = fBody.Files[0].ID
					}
				}
				badResp := doAPIReq(t, srv.Client(), srv.URL, token, http.MethodPost, "/api/v1/vault/import/"+targetID, map[string]string{
					"vaultKeyB64": "not-valid-base64!!!",
				}, nil)
				badCode := badResp.StatusCode
				badResp.Body.Close()
				if badCode != http.StatusBadRequest {
					failWithReplay("expected 400 on bad key against %s, got %d", targetID, badCode)
				}
				history = append(history, "fault_bad_import("+targetID+")")

			case 6: // Real process restart mid-sequence!
				srv.Close()
				mgr.Close()
				mgr, srv = startEnv()
				history = append(history, "RESTART")
			}

			verifyModelInvariants(stepLabel)
		}
	}
}
