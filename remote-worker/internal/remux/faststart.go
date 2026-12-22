package remux

import (
	"encoding/binary"
	"errors"
	"fmt"
	"io"
	"os"

	"github.com/yapingcat/gomedia/go-mp4"
)

type topBox struct {
	typ    string
	offset int64
	size   int64
}

// MakeFaststart relocates the MP4 `moov` box ahead of `mdat` (if it currently appears after `mdat`)
// and shifts all `stco` / `co64` chunk offsets by +len(moov).
// This enables instant remote HTTP Range seeking without requiring ffmpeg.
func MakeFaststart(srcPath, dstPath string) error {
	src, err := os.Open(srcPath)
	if err != nil {
		return err
	}
	defer src.Close()

	fi, err := src.Stat()
	if err != nil {
		return err
	}
	fileSize := fi.Size()

	boxes, err := readTopLevelBoxes(src, fileSize)
	if err != nil {
		return err
	}

	moovIdx := -1
	mdatIdx := -1
	for i, b := range boxes {
		if b.typ == "moov" && moovIdx == -1 {
			moovIdx = i
		}
		if b.typ == "mdat" && mdatIdx == -1 {
			mdatIdx = i
		}
	}

	// Already faststart (or fragmented / no moov-after-mdat) -> just rename/copy
	if moovIdx == -1 || mdatIdx == -1 || moovIdx < mdatIdx {
		src.Close()
		if srcPath == dstPath {
			return nil
		}
		return moveOrCopy(srcPath, dstPath)
	}

	moovBox := boxes[moovIdx]
	if moovBox.size > 64*1024*1024 {
		// Guard memory on low-RAM routers
		src.Close()
		if srcPath == dstPath {
			return nil
		}
		return moveOrCopy(srcPath, dstPath)
	}

	moovBytes := make([]byte, moovBox.size)
	if _, err := src.ReadAt(moovBytes, moovBox.offset); err != nil {
		return fmt.Errorf("read moov: %w", err)
	}

	// Patch all stco / co64 chunk offsets inside moov by +moovBox.size
	if err := patchChunkOffsets(moovBytes, moovBox.size); err != nil {
		return fmt.Errorf("patch moov offsets: %w", err)
	}

	tmpDst := dstPath + ".faststart.tmp"
	dst, err := os.Create(tmpDst)
	if err != nil {
		return err
	}
	defer func() {
		dst.Close()
		_ = os.Remove(tmpDst)
	}()

	// Write ftyp (and any boxes before mdat), then patched moov, then remaining boxes (excluding original moov)
	wroteMoov := false
	buf := make([]byte, 64*1024)
	for i, b := range boxes {
		if i == moovIdx {
			continue
		}
		if i == mdatIdx && !wroteMoov {
			if _, err := dst.Write(moovBytes); err != nil {
				return err
			}
			wroteMoov = true
		}
		if _, err := src.Seek(b.offset, io.SeekStart); err != nil {
			return err
		}
		if _, err := io.CopyBuffer(dst, io.LimitReader(src, b.size), buf); err != nil {
			return err
		}
	}
	if !wroteMoov {
		if _, err := dst.Write(moovBytes); err != nil {
			return err
		}
	}
	if err := dst.Sync(); err != nil {
		return err
	}
	if err := dst.Close(); err != nil {
		return err
	}
	src.Close()
	if err := os.Rename(tmpDst, dstPath); err != nil {
		return err
	}
	if srcPath != dstPath {
		_ = os.Remove(srcPath)
	}
	return nil
}

func readTopLevelBoxes(r io.ReadSeeker, fileSize int64) ([]topBox, error) {
	var boxes []topBox
	var offset int64
	header := make([]byte, 16)

	for offset+8 <= fileSize {
		if _, err := r.Seek(offset, io.SeekStart); err != nil {
			return nil, err
		}
		if _, err := io.ReadFull(r, header[:8]); err != nil {
			return nil, err
		}
		size32 := binary.BigEndian.Uint32(header[:4])
		typ := string(header[4:8])
		var size int64
		switch size32 {
		case 0:
			size = fileSize - offset
		case 1:
			if offset+16 > fileSize {
				return nil, errors.New("truncated 64-bit box header")
			}
			if _, err := io.ReadFull(r, header[8:16]); err != nil {
				return nil, err
			}
			size = int64(binary.BigEndian.Uint64(header[8:16]))
		default:
			size = int64(size32)
		}
		if size < 8 || offset+size > fileSize {
			return nil, fmt.Errorf("invalid MP4 box %q size %d at offset %d", typ, size, offset)
		}
		boxes = append(boxes, topBox{typ: typ, offset: offset, size: size})
		offset += size
	}
	return boxes, nil
}

// patchChunkOffsets recursively traverses container boxes inside moov and shifts
// every stco/co64 chunk offset by delta.
func patchChunkOffsets(data []byte, delta int64) error {
	return walkAndPatch(data, 0, len(data), delta)
}

func walkAndPatch(data []byte, start, end int, delta int64) error {
	pos := start
	for pos+8 <= end {
		size32 := binary.BigEndian.Uint32(data[pos : pos+4])
		typ := string(data[pos+4 : pos+8])
		hdrLen := 8
		var size int
		if size32 == 0 {
			size = end - pos
		} else if size32 == 1 {
			if pos+16 > end {
				return errors.New("truncated extended box in moov")
			}
			size = int(binary.BigEndian.Uint64(data[pos+8 : pos+16]))
			hdrLen = 16
		} else {
			size = int(size32)
		}
		if size < hdrLen || pos+size > end {
			return fmt.Errorf("invalid box %q in moov", typ)
		}

		bodyStart := pos + hdrLen
		bodyEnd := pos + size

		switch typ {
		case "moov", "trak", "mdia", "minf", "stbl", "edts", "dinf", "udta":
			if err := walkAndPatch(data, bodyStart, bodyEnd, delta); err != nil {
				return err
			}
		case "stco":
			if bodyStart+8 > bodyEnd {
				return errors.New("truncated stco box")
			}
			count := int(binary.BigEndian.Uint32(data[bodyStart+4 : bodyStart+8]))
			entryPos := bodyStart + 8
			if entryPos+count*4 > bodyEnd {
				return errors.New("stco count exceeds box")
			}
			for i := 0; i < count; i++ {
				off := int64(binary.BigEndian.Uint32(data[entryPos : entryPos+4]))
				newOff := off + delta
				if newOff > 0xFFFFFFFF {
					return errors.New("stco 32-bit overflow after faststart shift")
				}
				binary.BigEndian.PutUint32(data[entryPos:entryPos+4], uint32(newOff))
				entryPos += 4
			}
		case "co64":
			if bodyStart+8 > bodyEnd {
				return errors.New("truncated co64 box")
			}
			count := int(binary.BigEndian.Uint32(data[bodyStart+4 : bodyStart+8]))
			entryPos := bodyStart + 8
			if entryPos+count*8 > bodyEnd {
				return errors.New("co64 count exceeds box")
			}
			for i := 0; i < count; i++ {
				off := binary.BigEndian.Uint64(data[entryPos : entryPos+8])
				binary.BigEndian.PutUint64(data[entryPos:entryPos+8], off+uint64(delta))
				entryPos += 8
			}
		}

		pos += size
	}
	return nil
}

// HasFaststart returns true if `moov` appears before `mdat` in the MP4 file.
func HasFaststart(path string) bool {
	f, err := os.Open(path)
	if err != nil {
		return false
	}
	defer f.Close()
	fi, err := f.Stat()
	if err != nil {
		return false
	}
	boxes, err := readTopLevelBoxes(f, fi.Size())
	if err != nil {
		return false
	}
	moovIdx, mdatIdx := -1, -1
	for i, b := range boxes {
		if b.typ == "moov" && moovIdx == -1 {
			moovIdx = i
		}
		if b.typ == "mdat" && mdatIdx == -1 {
			mdatIdx = i
		}
	}
	return moovIdx >= 0 && mdatIdx >= 0 && moovIdx < mdatIdx
}

type MediaMetadata struct {
	DurationMs      int64  `json:"durationMs"`
	Width           int    `json:"width"`
	Height          int    `json:"height"`
	ResolutionLabel string `json:"resolutionLabel"`
}

// ProbeMP4 extracts duration and video resolution in pure Go (no ffprobe required).
func ProbeMP4(path string) MediaMetadata {
	f, err := os.Open(path)
	if err != nil {
		return MediaMetadata{}
	}
	defer f.Close()

	var meta MediaMetadata
	func() {
		defer func() {
			_ = recover()
		}()
		demuxer := mp4.CreateMp4Demuxer(f)
		tracks, err := demuxer.ReadHead()
		if err != nil {
			return
		}
		info := demuxer.GetMp4Info()
		if info.Timescale > 0 && info.Duration > 0 {
			meta.DurationMs = int64(info.Duration) * 1000 / int64(info.Timescale)
		}
		for _, t := range tracks {
			if t.Width > 0 && t.Height > 0 {
				meta.Width = int(t.Width)
				meta.Height = int(t.Height)
			}
			if meta.DurationMs == 0 && t.Timescale > 0 && t.Duration > 0 {
				meta.DurationMs = int64(t.Duration) * 1000 / int64(t.Timescale)
			}
		}
	}()

	meta.ResolutionLabel = formatResolutionLabel(meta.Height)
	return meta
}

func formatResolutionLabel(height int) string {
	switch {
	case height >= 2160:
		return "4K"
	case height >= 1440:
		return "1440p"
	case height >= 1080:
		return "1080p"
	case height >= 720:
		return "720p"
	case height >= 480:
		return "480p"
	case height > 0:
		return fmt.Sprintf("%dp", height)
	default:
		return ""
	}
}

func moveOrCopy(srcPath, dstPath string) error {
	if err := os.Rename(srcPath, dstPath); err == nil {
		return nil
	}
	src, err := os.Open(srcPath)
	if err != nil {
		return err
	}
	defer src.Close()
	dst, err := os.Create(dstPath)
	if err != nil {
		return err
	}
	if _, err := io.Copy(dst, src); err != nil {
		dst.Close()
		_ = os.Remove(dstPath)
		return err
	}
	if err := dst.Close(); err != nil {
		return err
	}
	_ = os.Remove(srcPath)
	return nil
}
