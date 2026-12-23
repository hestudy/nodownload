package vaultcrypto

import (
	"bytes"
	"crypto/aes"
	"crypto/cipher"
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"encoding/binary"
	"errors"
	"fmt"
	"io"
	"os"
	"time"
)

const (
	HeaderSize = 32 // magic(8) + baseIv(16) + plaintextLength(8)
	gcmIVSize  = 12
)

var Magic = []byte("NDVLT001")

type Header struct {
	BaseIV          [16]byte
	PlaintextLength uint64
}

// DeriveKeyPBKDF2SHA256 implements RFC 2898 PBKDF2-HMAC-SHA256 (matching Android VaultCipher).
func DeriveKeyPBKDF2SHA256(password, salt []byte, iter, keyLen int) []byte {
	prf := func(data []byte) []byte {
		mac := hmac.New(sha256.New, password)
		mac.Write(data)
		return mac.Sum(nil)
	}
	hashLen := sha256.Size
	numBlocks := (keyLen + hashLen - 1) / hashLen
	out := make([]byte, 0, numBlocks*hashLen)
	var blockIdx [4]byte

	for block := 1; block <= numBlocks; block++ {
		binary.BigEndian.PutUint32(blockIdx[:], uint32(block))
		mac := hmac.New(sha256.New, password)
		mac.Write(salt)
		mac.Write(blockIdx[:])
		u := mac.Sum(nil)
		t := make([]byte, len(u))
		copy(t, u)
		for i := 1; i < iter; i++ {
			u = prf(u)
			for j := range t {
				t[j] ^= u[j]
			}
		}
		out = append(out, t...)
	}
	return out[:keyLen]
}

// EncryptFileToVault streams srcPath into dstPath using NDVLT001 (AES-256-CTR),
// byte-for-byte compatible with Android VaultCipher.encryptStreamToFile.
func EncryptFileToVault(srcPath, dstPath string, key []byte) (int64, error) {
	return EncryptFileToVaultWithProgress(srcPath, dstPath, key, nil)
}

// EncryptFileToVaultWithProgress encrypts srcPath into dstPath while emitting periodic byte progress.
func EncryptFileToVaultWithProgress(srcPath, dstPath string, key []byte, onProgress func(done, total int64)) (int64, error) {
	if len(key) != 32 {
		return 0, fmt.Errorf("vault key must be 32 bytes, got %d", len(key))
	}
	src, err := os.Open(srcPath)
	if err != nil {
		return 0, err
	}
	defer src.Close()

	fi, err := src.Stat()
	if err != nil {
		return 0, err
	}
	plainLen := uint64(fi.Size())
	totalPlain := fi.Size()

	var baseIV [16]byte
	if _, err := io.ReadFull(rand.Reader, baseIV[:]); err != nil {
		return 0, err
	}

	block, err := aes.NewCipher(key)
	if err != nil {
		return 0, err
	}
	stream := cipher.NewCTR(block, baseIV[:])

	tmpDst := dstPath + ".tmp"
	dst, err := os.Create(tmpDst)
	if err != nil {
		return 0, err
	}
	defer func() {
		dst.Close()
		_ = os.Remove(tmpDst)
	}()

	var hdr [HeaderSize]byte
	copy(hdr[0:8], Magic)
	copy(hdr[8:24], baseIV[:])
	binary.BigEndian.PutUint64(hdr[24:32], plainLen)
	if _, err := dst.Write(hdr[:]); err != nil {
		return 0, err
	}

	inBuf := make([]byte, 256*1024)
	outBuf := make([]byte, 256*1024)
	var totalWritten int64 = HeaderSize
	var processed int64
	lastReport := time.Time{}
	reportedFinal := false
	if onProgress != nil {
		onProgress(0, totalPlain)
		if totalPlain == 0 {
			reportedFinal = true
		}
	}

	for {
		n, rErr := src.Read(inBuf)
		if n > 0 {
			stream.XORKeyStream(outBuf[:n], inBuf[:n])
			if _, wErr := dst.Write(outBuf[:n]); wErr != nil {
				return 0, wErr
			}
			totalWritten += int64(n)
			processed += int64(n)
			if onProgress != nil && (time.Since(lastReport) >= 100*time.Millisecond || processed >= totalPlain) {
				lastReport = time.Now()
				onProgress(processed, totalPlain)
				if processed >= totalPlain {
					reportedFinal = true
				}
			}
		}
		if rErr != nil {
			if errors.Is(rErr, io.EOF) {
				break
			}
			return 0, rErr
		}
	}

	if err := dst.Sync(); err != nil {
		return 0, err
	}
	if err := dst.Close(); err != nil {
		return 0, err
	}
	if err := os.Rename(tmpDst, dstPath); err != nil {
		return 0, err
	}
	if onProgress != nil && !reportedFinal {
		onProgress(totalPlain, totalPlain)
	}
	return totalWritten, nil
}

// ParseHeader parses a 32-byte NDVLT001 header.
func ParseHeader(b []byte) (Header, error) {
	if len(b) < HeaderSize {
		return Header{}, errors.New("truncated vault header")
	}
	if !bytes.Equal(b[:8], Magic) {
		return Header{}, errors.New("invalid vault file magic")
	}
	var h Header
	copy(h.BaseIV[:], b[8:24])
	h.PlaintextLength = binary.BigEndian.Uint64(b[24:32])
	return h, nil
}

// ComputeCtrIV adds blockIndex to a 128-bit big-endian IV (matching Android VaultCipher.computeCtrIv).
func ComputeCtrIV(baseIV [16]byte, blockIndex uint64) [16]byte {
	out := baseIV
	carry := blockIndex
	for idx := 15; idx >= 0 && carry != 0; idx-- {
		sum := uint64(out[idx]) + (carry & 0xFF)
		out[idx] = byte(sum & 0xFF)
		carry = (carry >> 8) + (sum >> 8)
	}
	return out
}

// DecryptRangeAt decrypts a slice of ciphertext at arbitrary plaintext byteOffset.
func DecryptRangeAt(key []byte, baseIV [16]byte, byteOffset uint64, ciphertext []byte) ([]byte, error) {
	if len(key) != 32 {
		return nil, fmt.Errorf("vault key must be 32 bytes, got %d", len(key))
	}
	block, err := aes.NewCipher(key)
	if err != nil {
		return nil, err
	}
	blockIndex := byteOffset / 16
	intraOffset := int(byteOffset % 16)
	iv := ComputeCtrIV(baseIV, blockIndex)
	stream := cipher.NewCTR(block, iv[:])
	if intraOffset > 0 {
		discard := make([]byte, intraOffset)
		stream.XORKeyStream(discard, discard)
	}
	plain := make([]byte, len(ciphertext))
	stream.XORKeyStream(plain, ciphertext)
	return plain, nil
}

// EncryptBytesGCM encrypts small payloads (metadata JSON, title) using AES-256-GCM:
// output format = 12-byte random IV + ciphertext + 16-byte GCM tag (matching Android VaultCipher.encryptBytes).
func EncryptBytesGCM(plaintext, key []byte) ([]byte, error) {
	if len(key) != 32 {
		return nil, fmt.Errorf("vault key must be 32 bytes, got %d", len(key))
	}
	block, err := aes.NewCipher(key)
	if err != nil {
		return nil, err
	}
	gcm, err := cipher.NewGCM(block)
	if err != nil {
		return nil, err
	}
	iv := make([]byte, gcmIVSize)
	if _, err := io.ReadFull(rand.Reader, iv); err != nil {
		return nil, err
	}
	return gcm.Seal(iv, iv, plaintext, nil), nil
}

// DecryptBytesGCM reverses EncryptBytesGCM.
func DecryptBytesGCM(blob, key []byte) ([]byte, error) {
	if len(key) != 32 {
		return nil, fmt.Errorf("vault key must be 32 bytes, got %d", len(key))
	}
	if len(blob) <= gcmIVSize {
		return nil, errors.New("vault GCM payload too short")
	}
	block, err := aes.NewCipher(key)
	if err != nil {
		return nil, err
	}
	gcm, err := cipher.NewGCM(block)
	if err != nil {
		return nil, err
	}
	return gcm.Open(nil, blob[:gcmIVSize], blob[gcmIVSize:], nil)
}

// Wipe overwrites sensitive key material in memory.
func Wipe(b []byte) {
	for i := range b {
		b[i] = 0
	}
}
