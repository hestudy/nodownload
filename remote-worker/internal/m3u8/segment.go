package m3u8

import (
	"bytes"
	"crypto/aes"
	"crypto/cipher"
	"encoding/binary"
	"encoding/hex"
	"fmt"
	"strings"
)

const (
	tsSyncByte   = 0x47
	tsPacketSize = 188
)

var (
	pngMagic = []byte{0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A}
	pngIEND  = []byte{0x49, 0x45, 0x4E, 0x44}
	gifMagic = []byte{0x47, 0x49, 0x46, 0x38}
)

// StripOuterImageWrapperForAes mirrors TsSegmentUtils.stripOuterImageWrapperForAes.
func StripOuterImageWrapperForAes(data []byte) []byte {
	if len(data) <= 16 {
		return data
	}

	// 1. PNG
	if bytes.HasPrefix(data, pngMagic) {
		limit := len(data)
		if limit > 65536 {
			limit = 65536
		}
		if idx := bytes.Index(data[8:limit], pngIEND); idx >= 0 {
			payloadStart := 8 + idx + 4 + 4
			if payloadStart < len(data) && (len(data)-payloadStart)%16 == 0 {
				return data[payloadStart:]
			}
		}
		rem := len(data) % 16
		if rem != 0 && len(data) > rem+16 && (len(data)-8)%16 == 0 {
			return data[8:]
		}
	}

	// 2. JPEG
	if len(data) >= 3 && data[0] == 0xFF && data[1] == 0xD8 && data[2] == 0xFF {
		scanLimit := len(data) - 2
		if scanLimit > 65536 {
			scanLimit = 65536
		}
		for i := 3; i <= scanLimit; i++ {
			if data[i] == 0xFF && data[i+1] == 0xD9 {
				payloadStart := i + 2
				if payloadStart < len(data) && (len(data)-payloadStart)%16 == 0 {
					return data[payloadStart:]
				}
			}
		}
	}

	// 3. GIF
	if bytes.HasPrefix(data, gifMagic) {
		scanLimit := len(data) - 16
		if scanLimit > 65536 {
			scanLimit = 65536
		}
		for i := 6; i <= scanLimit; i++ {
			if data[i] == 0x3B && (len(data)-(i+1))%16 == 0 {
				return data[i+1:]
			}
		}
	}

	return data
}

// StripDisguisedHeader mirrors TsSegmentUtils.stripDisguisedHeader.
func StripDisguisedHeader(data []byte, maxScanBytes int) []byte {
	if maxScanBytes <= 0 {
		maxScanBytes = 32768
	}
	if len(data) < tsPacketSize*3 {
		return data
	}
	if data[0] == tsSyncByte && data[tsPacketSize] == tsSyncByte && data[tsPacketSize*2] == tsSyncByte {
		return data
	}
	scanLimit := len(data) - tsPacketSize*2 - 1
	if scanLimit > maxScanBytes {
		scanLimit = maxScanBytes
	}
	for i := 1; i <= scanLimit; i++ {
		if data[i] == tsSyncByte && data[i+tsPacketSize] == tsSyncByte && data[i+tsPacketSize*2] == tsSyncByte {
			return data[i:]
		}
	}
	return data
}

// ResolveAesIv mirrors TsSegmentUtils.resolveAesIv.
func ResolveAesIv(ivHex string, sequence int64) []byte {
	clean := strings.TrimSpace(ivHex)
	if clean != "" {
		clean = strings.TrimPrefix(strings.TrimPrefix(clean, "0x"), "0X")
		if len(clean) < 32 {
			clean = strings.Repeat("0", 32-len(clean)) + clean
		} else if len(clean) > 32 {
			clean = clean[len(clean)-32:]
		}
		if b, err := hex.DecodeString(clean); err == nil && len(b) == 16 {
			return b
		}
	}
	iv := make([]byte, 16)
	binary.BigEndian.PutUint64(iv[8:], uint64(sequence))
	return iv
}

// DecryptAes128Cbc decrypts AES-128-CBC with PKCS#7 unpadding after stripping any outer fake image header.
func DecryptAes128Cbc(data, key, iv []byte) ([]byte, error) {
	if len(key) != 16 {
		return nil, fmt.Errorf("invalid AES-128 key length: expected 16, got %d", len(key))
	}
	if len(iv) != 16 {
		return nil, fmt.Errorf("invalid AES-128 IV length: expected 16, got %d", len(iv))
	}
	cleanCipher := StripOuterImageWrapperForAes(data)
	if len(cleanCipher) == 0 || len(cleanCipher)%aes.BlockSize != 0 {
		return nil, fmt.Errorf("invalid AES-128 ciphertext length: %d", len(cleanCipher))
	}
	block, err := aes.NewCipher(key)
	if err != nil {
		return nil, err
	}
	out := make([]byte, len(cleanCipher))
	cipher.NewCBCDecrypter(block, iv).CryptBlocks(out, cleanCipher)

	// PKCS#7 / PKCS#5 unpadding
	pad := int(out[len(out)-1])
	if pad <= 0 || pad > aes.BlockSize || pad > len(out) {
		return nil, fmt.Errorf("invalid PKCS7 padding: %d", pad)
	}
	for i := len(out) - pad; i < len(out); i++ {
		if int(out[i]) != pad {
			return nil, fmt.Errorf("corrupt PKCS7 padding")
		}
	}
	return out[:len(out)-pad], nil
}
