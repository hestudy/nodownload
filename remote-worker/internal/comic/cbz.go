package comic

import (
	"archive/zip"
	"bytes"
	"compress/flate"
	"errors"
	"fmt"
	"image"
	"image/draw"
	_ "image/gif"
	"image/jpeg"
	_ "image/png"
	"io"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"sync"
)

type CbzSummary struct {
	PageCount        int
	PageNames        []string
	CoverBytes       []byte
	CoverContentType string
}

// PageEntry caches exact byte location of an image entry inside a CBZ so serving
// individual pages never needs to re-open or re-parse the ZIP Central Directory.
type PageEntry struct {
	Name             string
	DataOffset       int64
	CompressedSize   int64
	UncompressedSize int64
	Method           uint16
	ContentType      string
}

type CbzPageIndex struct {
	FileSize    int64
	ModTimeNano int64
	Pages       []PageEntry
}

type cbzIndexCache struct {
	mu      sync.Mutex
	entries map[string]*CbzPageIndex
	order   []string
	maxSize int
}

var (
	defaultIndexCache = &cbzIndexCache{
		entries: make(map[string]*CbzPageIndex),
		maxSize: 64,
	}
	// Limit concurrent page transcodes to protect low-RAM routers (--mem-limit-mb 64).
	transcodeSem = make(chan struct{}, 2)
)

func (c *cbzIndexCache) get(path string, size, modNano int64) *CbzPageIndex {
	c.mu.Lock()
	defer c.mu.Unlock()
	idx, ok := c.entries[path]
	if !ok || idx.FileSize != size || idx.ModTimeNano != modNano {
		return nil
	}
	return idx
}

func (c *cbzIndexCache) put(path string, idx *CbzPageIndex) {
	c.mu.Lock()
	defer c.mu.Unlock()
	if _, exists := c.entries[path]; !exists {
		if len(c.order) >= c.maxSize && len(c.order) > 0 {
			evict := c.order[0]
			c.order = c.order[1:]
			delete(c.entries, evict)
		}
		c.order = append(c.order, path)
	}
	c.entries[path] = idx
}

// GetCbzPageIndex returns a cached, naturally-sorted index of image entries and their
// exact file offsets inside cbzPath. Automatically invalidates on size or mtime change.
func GetCbzPageIndex(cbzPath string) (*CbzPageIndex, error) {
	fi, err := os.Stat(cbzPath)
	if err != nil {
		return nil, err
	}
	size := fi.Size()
	modNano := fi.ModTime().UnixNano()

	if cached := defaultIndexCache.get(cbzPath, size, modNano); cached != nil {
		return cached, nil
	}

	zr, err := zip.OpenReader(cbzPath)
	if err != nil {
		return nil, err
	}
	defer zr.Close()

	files := make([]*zip.File, 0, len(zr.File))
	for _, zf := range zr.File {
		if IsImageEntryName(zf.Name) {
			files = append(files, zf)
		}
	}
	sort.Slice(files, func(i, j int) bool {
		return NaturalLess(files[i].Name, files[j].Name)
	})

	pages := make([]PageEntry, 0, len(files))
	for _, zf := range files {
		off, oErr := zf.DataOffset()
		if oErr != nil {
			return nil, oErr
		}
		pages = append(pages, PageEntry{
			Name:             zf.Name,
			DataOffset:       off,
			CompressedSize:   int64(zf.CompressedSize64),
			UncompressedSize: int64(zf.UncompressedSize64),
			Method:           zf.Method,
			ContentType:      ContentTypeForName(zf.Name),
		})
	}

	idx := &CbzPageIndex{
		FileSize:    size,
		ModTimeNano: modNano,
		Pages:       pages,
	}
	defaultIndexCache.put(cbzPath, idx)
	return idx, nil
}

type sectionReadCloser struct {
	io.Reader
	closers []io.Closer
}

func (s *sectionReadCloser) Close() error {
	var firstErr error
	for _, c := range s.closers {
		if c != nil {
			if err := c.Close(); err != nil && firstErr == nil {
				firstErr = err
			}
		}
	}
	return firstErr
}

// OpenCbzPage opens a zero-ZIP-reparse streaming reader for a single CBZ page.
// For STORED entries (all CBZs packed by noDownload), this streams directly via
// io.NewSectionReader without buffering the entire page in Go heap.
func OpenCbzPage(cbzPath string, index int) (io.ReadCloser, string, int64, string, error) {
	idx, err := GetCbzPageIndex(cbzPath)
	if err != nil {
		return nil, "", 0, "", err
	}
	if index < 0 || index >= len(idx.Pages) {
		return nil, "", 0, "", os.ErrNotExist
	}
	entry := idx.Pages[index]
	etag := fmt.Sprintf(`"cbz-%d-%d-p%d"`, idx.FileSize, idx.ModTimeNano/1e6, index)

	switch entry.Method {
	case zip.Store:
		f, err := os.Open(cbzPath)
		if err != nil {
			return nil, "", 0, "", err
		}
		sr := io.NewSectionReader(f, entry.DataOffset, entry.CompressedSize)
		return &sectionReadCloser{Reader: sr, closers: []io.Closer{f}}, entry.ContentType, entry.CompressedSize, etag, nil
	case zip.Deflate:
		f, err := os.Open(cbzPath)
		if err != nil {
			return nil, "", 0, "", err
		}
		sr := io.NewSectionReader(f, entry.DataOffset, entry.CompressedSize)
		fr := flate.NewReader(sr)
		return &sectionReadCloser{Reader: fr, closers: []io.Closer{fr, f}}, entry.ContentType, entry.UncompressedSize, etag, nil
	default:
		data, ct, err := readCbzPageFallback(cbzPath, index)
		if err != nil {
			return nil, "", 0, "", err
		}
		return io.NopCloser(bytes.NewReader(data)), ct, int64(len(data)), etag, nil
	}
}

var imageExtensions = map[string]bool{
	"jpg":  true,
	"jpeg": true,
	"png":  true,
	"webp": true,
	"gif":  true,
	"bmp":  true,
}

func IsImageEntryName(name string) bool {
	if strings.HasSuffix(name, "/") || strings.HasPrefix(name, "__MACOSX/") {
		return false
	}
	base := name
	if idx := strings.LastIndex(name, "/"); idx >= 0 {
		base = name[idx+1:]
	}
	if strings.HasPrefix(base, ".") {
		return false
	}
	ext := strings.ToLower(strings.TrimPrefix(filepath.Ext(base), "."))
	return imageExtensions[ext]
}

func DetectImageExtension(data []byte, fallbackExt string) string {
	if len(data) >= 12 {
		if data[0] == 0x89 && data[1] == 0x50 && data[2] == 0x4E && data[3] == 0x47 {
			return "png"
		}
		if data[0] == 0xFF && data[1] == 0xD8 && data[2] == 0xFF {
			return "jpg"
		}
		if data[0] == 'G' && data[1] == 'I' && data[2] == 'F' {
			return "gif"
		}
		if string(data[0:4]) == "RIFF" && string(data[8:12]) == "WEBP" {
			return "webp"
		}
	}
	clean := strings.ToLower(strings.TrimPrefix(strings.TrimSpace(fallbackExt), "."))
	if clean == "jpeg" {
		return "jpg"
	}
	if imageExtensions[clean] {
		return clean
	}
	return "jpg"
}

func ContentTypeForName(name string) string {
	ext := strings.ToLower(strings.TrimPrefix(filepath.Ext(name), "."))
	switch ext {
	case "png":
		return "image/png"
	case "webp":
		return "image/webp"
	case "gif":
		return "image/gif"
	case "bmp":
		return "image/bmp"
	default:
		return "image/jpeg"
	}
}

func NaturalLess(a, b string) bool {
	ia, ib := 0, 0
	for ia < len(a) && ib < len(b) {
		ca, cb := a[ia], b[ib]
		if isDigit(ca) && isDigit(cb) {
			ea, eb := ia, ib
			for ea < len(a) && isDigit(a[ea]) {
				ea++
			}
			for eb < len(b) && isDigit(b[eb]) {
				eb++
			}
			na := strings.TrimLeft(a[ia:ea], "0")
			nb := strings.TrimLeft(b[ib:eb], "0")
			if len(na) != len(nb) {
				return len(na) < len(nb)
			}
			if na != nb {
				return na < nb
			}
			ia, ib = ea, eb
		} else {
			la := toLowerASCII(ca)
			lb := toLowerASCII(cb)
			if la != lb {
				return la < lb
			}
			ia++
			ib++
		}
	}
	return len(a) < len(b)
}

func PackToCbz(imagePaths []string, outputCbz, title string, onProgress func(packed, total int)) error {
	if len(imagePaths) == 0 {
		return errors.New("at least 1 image is required to pack CBZ")
	}
	if err := os.MkdirAll(filepath.Dir(outputCbz), 0o755); err != nil {
		return err
	}
	tmpPath := outputCbz + ".tmp"
	f, err := os.Create(tmpPath)
	if err != nil {
		return err
	}
	cleanup := func() {
		_ = f.Close()
		_ = os.Remove(tmpPath)
	}

	zw := zip.NewWriter(f)
	total := len(imagePaths)
	padWidth := 4
	if d := len(fmt.Sprintf("%d", total)); d > padWidth {
		padWidth = d
	}

	for i, imgPath := range imagePaths {
		data, err := os.ReadFile(imgPath)
		if err != nil {
			_ = zw.Close()
			cleanup()
			return err
		}
		ext := DetectImageExtension(data, filepath.Ext(imgPath))
		entryName := fmt.Sprintf("%0*d.%s", padWidth, i+1, ext)
		hdr := &zip.FileHeader{
			Name:   entryName,
			Method: zip.Store,
		}
		w, err := zw.CreateHeader(hdr)
		if err != nil {
			_ = zw.Close()
			cleanup()
			return err
		}
		if _, err := w.Write(data); err != nil {
			_ = zw.Close()
			cleanup()
			return err
		}
		if onProgress != nil {
			onProgress(i+1, total)
		}
	}

	if strings.TrimSpace(title) != "" {
		xml := buildComicInfoXML(title, total)
		hdr := &zip.FileHeader{
			Name:   "ComicInfo.xml",
			Method: zip.Store,
		}
		w, err := zw.CreateHeader(hdr)
		if err != nil {
			_ = zw.Close()
			cleanup()
			return err
		}
		if _, err := w.Write([]byte(xml)); err != nil {
			_ = zw.Close()
			cleanup()
			return err
		}
	}

	if err := zw.Close(); err != nil {
		cleanup()
		return err
	}
	if err := f.Close(); err != nil {
		_ = os.Remove(tmpPath)
		return err
	}
	if err := os.Rename(tmpPath, outputCbz); err != nil {
		_ = os.Remove(tmpPath)
		return err
	}
	return nil
}

func InspectCbz(cbzPath string, readCover bool) (*CbzSummary, error) {
	zr, err := zip.OpenReader(cbzPath)
	if err != nil {
		return nil, err
	}
	defer zr.Close()

	files := make([]*zip.File, 0, len(zr.File))
	for _, zf := range zr.File {
		if IsImageEntryName(zf.Name) {
			files = append(files, zf)
		}
	}
	sort.Slice(files, func(i, j int) bool {
		return NaturalLess(files[i].Name, files[j].Name)
	})

	names := make([]string, len(files))
	for i, zf := range files {
		names[i] = zf.Name
	}

	summary := &CbzSummary{
		PageCount: len(files),
		PageNames: names,
	}
	if readCover && len(files) > 0 {
		rc, err := files[0].Open()
		if err == nil {
			cover, rErr := io.ReadAll(io.LimitReader(rc, 25*1024*1024))
			_ = rc.Close()
			if rErr == nil && len(cover) > 0 {
				summary.CoverBytes = cover
				summary.CoverContentType = ContentTypeForName(files[0].Name)
			}
		}
	}
	return summary, nil
}

func ReadCbzPage(cbzPath string, index int) ([]byte, string, error) {
	rc, ct, _, _, err := OpenCbzPage(cbzPath, index)
	if err != nil {
		return nil, "", err
	}
	defer rc.Close()

	data, err := io.ReadAll(io.LimitReader(rc, 40*1024*1024))
	if err != nil {
		return nil, "", err
	}
	return data, ct, nil
}

func readCbzPageFallback(cbzPath string, index int) ([]byte, string, error) {
	zr, err := zip.OpenReader(cbzPath)
	if err != nil {
		return nil, "", err
	}
	defer zr.Close()

	files := make([]*zip.File, 0, len(zr.File))
	for _, zf := range zr.File {
		if IsImageEntryName(zf.Name) {
			files = append(files, zf)
		}
	}
	sort.Slice(files, func(i, j int) bool {
		return NaturalLess(files[i].Name, files[j].Name)
	})
	if index < 0 || index >= len(files) {
		return nil, "", os.ErrNotExist
	}

	target := files[index]
	rc, err := target.Open()
	if err != nil {
		return nil, "", err
	}
	defer rc.Close()

	data, err := io.ReadAll(io.LimitReader(rc, 40*1024*1024))
	if err != nil {
		return nil, "", err
	}
	return data, ContentTypeForName(target.Name), nil
}

// IsValidImageHeader reports whether data starts with a recognized JPEG, PNG, GIF, WebP, or BMP signature.
func IsValidImageHeader(data []byte) bool {
	if len(data) < 4 {
		return false
	}
	if data[0] == 0xFF && data[1] == 0xD8 && data[2] == 0xFF {
		return true
	}
	if data[0] == 0x89 && data[1] == 0x50 && data[2] == 0x4E && data[3] == 0x47 {
		return true
	}
	if data[0] == 'G' && data[1] == 'I' && data[2] == 'F' {
		return true
	}
	if data[0] == 'B' && data[1] == 'M' {
		return true
	}
	if len(data) >= 12 && string(data[0:4]) == "RIFF" && string(data[8:12]) == "WEBP" {
		return true
	}
	return false
}

// MakeCoverThumbnail scales down a cover image to JPEG within maxWidth x maxHeight.
// If Go stdlib decoding fails (e.g. WebP or synthetic test fixtures), returns raw unchanged
// when <= 2 MiB so Android/browsers can still decode WebP covers seamlessly.
func MakeCoverThumbnail(raw []byte, maxWidth, maxHeight, quality int) []byte {
	if len(raw) == 0 {
		return nil
	}
	if quality <= 0 || quality > 100 {
		quality = 80
	}
	img, _, err := image.Decode(bytes.NewReader(raw))
	if err != nil {
		if len(raw) <= 2*1024*1024 && IsValidImageHeader(raw) {
			return raw
		}
		if len(raw) <= 256*1024 {
			return raw
		}
		return nil
	}
	b := img.Bounds()
	w, h := b.Dx(), b.Dy()
	if w <= 0 || h <= 0 {
		return nil
	}
	targetW, targetH := w, h
	if maxWidth > 0 && targetW > maxWidth {
		targetH = targetH * maxWidth / targetW
		targetW = maxWidth
	}
	if maxHeight > 0 && targetH > maxHeight {
		targetW = targetW * maxHeight / targetH
		targetH = maxHeight
	}
	if targetW < 1 {
		targetW = 1
	}
	if targetH < 1 {
		targetH = 1
	}
	dst := img
	if targetW != w || targetH != h {
		dst = downscaleImageBilinear(img, targetW, targetH)
	}
	var out bytes.Buffer
	if err := jpeg.Encode(&out, dst, &jpeg.Options{Quality: quality}); err != nil {
		if len(raw) <= 256*1024 {
			return raw
		}
		return nil
	}
	return out.Bytes()
}

// TranscodePageIfNeeded downscales oversized pages or heavy PNGs to JPEG when smooth mode
// (?maxWidth=...) is explicitly requested. Protects router RAM with a bounded semaphore.
func TranscodePageIfNeeded(raw []byte, contentType string, maxWidth int, quality int) ([]byte, string) {
	if maxWidth <= 0 || len(raw) == 0 {
		return raw, contentType
	}
	isPng := strings.Contains(strings.ToLower(contentType), "png")
	// Skip already-compact non-PNG pages to avoid wasted CPU & quality loss
	if !isPng && len(raw) < 256*1024 {
		return raw, contentType
	}

	// Quick header-only check before acquiring transcode semaphore or full decode
	cfg, _, err := image.DecodeConfig(bytes.NewReader(raw))
	if err != nil || cfg.Width <= 0 || cfg.Height <= 0 {
		return raw, contentType
	}
	needsResize := cfg.Width > maxWidth
	needsPngReencode := isPng && len(raw) > 512*1024
	if !needsResize && !needsPngReencode {
		return raw, contentType
	}

	transcodeSem <- struct{}{}
	defer func() { <-transcodeSem }()

	img, _, err := image.Decode(bytes.NewReader(raw))
	if err != nil {
		return raw, contentType
	}
	targetW, targetH := cfg.Width, cfg.Height
	if needsResize {
		targetW = maxWidth
		targetH = cfg.Height * maxWidth / cfg.Width
		if targetH < 1 {
			targetH = 1
		}
	}
	dst := img
	if targetW != cfg.Width || targetH != cfg.Height {
		dst = downscaleImageBilinear(img, targetW, targetH)
	}
	var out bytes.Buffer
	if err := jpeg.Encode(&out, dst, &jpeg.Options{Quality: quality}); err != nil {
		return raw, contentType
	}
	if out.Len() >= len(raw) {
		return raw, contentType
	}
	return out.Bytes(), "image/jpeg"
}

func downscaleImageBilinear(src image.Image, dstW, dstH int) *image.RGBA {
	sb := src.Bounds()
	srcW := sb.Dx()
	srcH := sb.Dy()
	// Normalize into RGBA once for fast direct Pix access
	var rgba *image.RGBA
	if r, ok := src.(*image.RGBA); ok && sb.Min.X == 0 && sb.Min.Y == 0 {
		rgba = r
	} else {
		rgba = image.NewRGBA(image.Rect(0, 0, srcW, srcH))
		draw.Draw(rgba, rgba.Bounds(), src, sb.Min, draw.Src)
	}

	dst := image.NewRGBA(image.Rect(0, 0, dstW, dstH))
	xRatio := float64(srcW) / float64(dstW)
	yRatio := float64(srcH) / float64(dstH)

	for y := 0; y < dstH; y++ {
		sy := (float64(y)+0.5)*yRatio - 0.5
		if sy < 0 {
			sy = 0
		}
		y0 := int(sy)
		y1 := y0 + 1
		if y1 >= srcH {
			y1 = srcH - 1
		}
		fy := sy - float64(y0)
		wy0 := 1.0 - fy

		row0 := y0 * rgba.Stride
		row1 := y1 * rgba.Stride
		dstRow := y * dst.Stride

		for x := 0; x < dstW; x++ {
			sx := (float64(x)+0.5)*xRatio - 0.5
			if sx < 0 {
				sx = 0
			}
			x0 := int(sx)
			x1 := x0 + 1
			if x1 >= srcW {
				x1 = srcW - 1
			}
			fx := sx - float64(x0)
			wx0 := 1.0 - fx

			w00 := wx0 * wy0
			w10 := fx * wy0
			w01 := wx0 * fy
			w11 := fx * fy

			i00 := row0 + x0*4
			i10 := row0 + x1*4
			i01 := row1 + x0*4
			i11 := row1 + x1*4
			di := dstRow + x*4

			dst.Pix[di] = uint8(float64(rgba.Pix[i00])*w00 + float64(rgba.Pix[i10])*w10 + float64(rgba.Pix[i01])*w01 + float64(rgba.Pix[i11])*w11 + 0.5)
			dst.Pix[di+1] = uint8(float64(rgba.Pix[i00+1])*w00 + float64(rgba.Pix[i10+1])*w10 + float64(rgba.Pix[i01+1])*w01 + float64(rgba.Pix[i11+1])*w11 + 0.5)
			dst.Pix[di+2] = uint8(float64(rgba.Pix[i00+2])*w00 + float64(rgba.Pix[i10+2])*w10 + float64(rgba.Pix[i01+2])*w01 + float64(rgba.Pix[i11+2])*w11 + 0.5)
			dst.Pix[di+3] = 255
		}
	}
	return dst
}

func buildComicInfoXML(title string, pageCount int) string {
	esc := strings.NewReplacer(
		"&", "&amp;",
		"<", "&lt;",
		">", "&gt;",
		`"`, "&quot;",
	).Replace(title)
	return fmt.Sprintf("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<ComicInfo>\n  <Title>%s</Title>\n  <PageCount>%d</PageCount>\n</ComicInfo>\n", esc, pageCount)
}

func isDigit(b byte) bool {
	return b >= '0' && b <= '9'
}

func toLowerASCII(b byte) byte {
	if b >= 'A' && b <= 'Z' {
		return b + ('a' - 'A')
	}
	return b
}
