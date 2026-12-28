package comic

import (
	"archive/zip"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"sort"
	"strings"
)

type CbzSummary struct {
	PageCount        int
	PageNames        []string
	CoverBytes       []byte
	CoverContentType string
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
