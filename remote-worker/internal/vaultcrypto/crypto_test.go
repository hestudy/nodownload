package vaultcrypto

import (
	"bytes"
	"crypto/rand"
	"encoding/hex"
	"os"
	"path/filepath"
	"testing"
)

func TestVaultFileEncryptAndRandomOffsetDecrypt(t *testing.T) {
	salt := []byte("0123456789abcdef")
	key := DeriveKeyPBKDF2SHA256([]byte("123456"), salt, 100000, 32)
	if len(key) != 32 {
		t.Fatalf("expected 32-byte derived key, got %d", len(key))
	}

	plain := make([]byte, 200*1024+19)
	_, _ = rand.Read(plain)

	tmp := t.TempDir()
	src := filepath.Join(tmp, "plain.mp4")
	dst := filepath.Join(tmp, "secret.enc")
	if err := os.WriteFile(src, plain, 0o644); err != nil {
		t.Fatal(err)
	}

	encLen, err := EncryptFileToVault(src, dst, key)
	if err != nil {
		t.Fatalf("EncryptFileToVault failed: %v", err)
	}
	if encLen != int64(HeaderSize+len(plain)) {
		t.Fatalf("unexpected encrypted size: got %d want %d", encLen, HeaderSize+len(plain))
	}

	rawEnc, err := os.ReadFile(dst)
	if err != nil {
		t.Fatal(err)
	}
	hdr, err := ParseHeader(rawEnc[:HeaderSize])
	if err != nil {
		t.Fatalf("ParseHeader failed: %v", err)
	}
	if hdr.PlaintextLength != uint64(len(plain)) {
		t.Fatalf("header length mismatch: got %d want %d", hdr.PlaintextLength, len(plain))
	}

	// Test full decrypt and arbitrary non-block-aligned random seeks
	offsets := []struct {
		off int
		sz  int
	}{
		{0, len(plain)},
		{7, 1024},
		{16, 4096},
		{12345, 7777},
		{len(plain) - 31, 31},
	}
	for _, tc := range offsets {
		ct := rawEnc[HeaderSize+tc.off : HeaderSize+tc.off+tc.sz]
		got, err := DecryptRangeAt(key, hdr.BaseIV, uint64(tc.off), ct)
		if err != nil {
			t.Fatalf("DecryptRangeAt(%d): %v", tc.off, err)
		}
		if !bytes.Equal(got, plain[tc.off:tc.off+tc.sz]) {
			t.Fatalf("decrypted range mismatch at offset %d len %d", tc.off, tc.sz)
		}
	}
}

func TestVaultGCMMetadataRoundTripAndWrongKeyRejection(t *testing.T) {
	key1 := DeriveKeyPBKDF2SHA256([]byte("654321"), []byte("saltsaltsaltsalt"), 1000, 32)
	key2 := DeriveKeyPBKDF2SHA256([]byte("111111"), []byte("saltsaltsaltsalt"), 1000, 32)

	msg := []byte(`{"id":"abc","title":"机密视频","durationMs":12345}`)
	enc, err := EncryptBytesGCM(msg, key1)
	if err != nil {
		t.Fatal(err)
	}
	dec, err := DecryptBytesGCM(enc, key1)
	if err != nil || !bytes.Equal(dec, msg) {
		t.Fatalf("GCM round-trip mismatch: err=%v dec=%q", err, string(dec))
	}
	if _, err := DecryptBytesGCM(enc, key2); err == nil {
		t.Fatalf("expected wrong PIN key to fail GCM auth tag verification")
	}
}

func TestEncryptFileToVaultWithProgress_ReportsMonotonicCompletion(t *testing.T) {
	key := DeriveKeyPBKDF2SHA256([]byte("123456"), []byte("0123456789abcdef"), 1000, 32)
	plain := make([]byte, 600*1024+13)
	_, _ = rand.Read(plain)

	tmp := t.TempDir()
	src := filepath.Join(tmp, "plain.mp4")
	dst := filepath.Join(tmp, "secret.enc")
	if err := os.WriteFile(src, plain, 0o644); err != nil {
		t.Fatal(err)
	}

	var calls int
	var lastDone, lastTotal int64
	_, err := EncryptFileToVaultWithProgress(src, dst, key, func(done, total int64) {
		if done < lastDone {
			t.Fatalf("progress went backwards: %d < %d", done, lastDone)
		}
		lastDone = done
		lastTotal = total
		calls++
	})
	if err != nil {
		t.Fatalf("EncryptFileToVaultWithProgress failed: %v", err)
	}
	if calls < 2 {
		t.Fatalf("expected at least 2 progress callbacks, got %d", calls)
	}
	if lastDone != int64(len(plain)) || lastTotal != int64(len(plain)) {
		t.Fatalf("expected final progress %d/%d, got %d/%d", len(plain), len(plain), lastDone, lastTotal)
	}
	// Verify encrypted output actually decrypts back to exact plaintext
	rawEnc, err := os.ReadFile(dst)
	if err != nil {
		t.Fatal(err)
	}
	hdr, err := ParseHeader(rawEnc[:HeaderSize])
	if err != nil {
		t.Fatal(err)
	}
	gotPlain, err := DecryptRangeAt(key, hdr.BaseIV, 0, rawEnc[HeaderSize:])
	if err != nil || !bytes.Equal(gotPlain, plain) {
		t.Fatalf("encrypted output did not round-trip to plaintext: err=%v", err)
	}
}

// Cross-language golden vector shared byte-for-byte with Android VaultCryptoTest.
func TestCrossLanguageGoldenVectors_PBKDF2_CTRWraparound_AndNegativeCases(t *testing.T) {
	// 1. Independently generated PBKDF2-HMAC-SHA256 golden key
	const wantKeyHex = "b89f43c55077a79d5eb107eff2b11e2db522ccd42e1c018dd8cd1d4c4942b1bd"
	key := DeriveKeyPBKDF2SHA256([]byte("246810"), []byte("0123456789abcdef"), 100000, 32)
	if hex.EncodeToString(key) != wantKeyHex {
		t.Fatalf("PBKDF2 golden mismatch:\ngot  %s\nwant %s", hex.EncodeToString(key), wantKeyHex)
	}

	// 2. Independently generated OpenSSL AES-256-CTR golden ciphertext with 128-bit counter wraparound
	baseIVBytes, _ := hex.DecodeString("fffffffffffffffffffffffffffffffe")
	var baseIV [16]byte
	copy(baseIV[:], baseIVBytes)
	ct, _ := hex.DecodeString("a73e8fc4ad935da80f1959c5ffe3789c281ee51a07af8f7300dddfe916804b27afb07cf2835cd335948d688bede0099123")
	wantPlain := []byte("NoDownload-CrossLang-CTR-Vector-0123456789ABCDEF!")

	// Full decrypt + unaligned offsets crossing the 128-bit wrap boundary (blocks 0 -> 1 -> 2 -> 3)
	for _, off := range []int{0, 1, 15, 16, 31, 32, 33, 48} {
		dec, err := DecryptRangeAt(key, baseIV, uint64(off), ct[off:])
		if err != nil || !bytes.Equal(dec, wantPlain[off:]) {
			t.Fatalf("golden CTR decrypt mismatch at off=%d: err=%v got=%q want=%q", off, err, string(dec), string(wantPlain[off:]))
		}
	}

	// 3. Explicit 128-bit carry overflow check on ComputeCtrIV
	wrapped := ComputeCtrIV(baseIV, 2)
	if hex.EncodeToString(wrapped[:]) != "00000000000000000000000000000000" {
		t.Fatalf("expected 128-bit wraparound to all-zeros IV, got %x", wrapped)
	}

	// 4. Negative cases & Wipe()
	if _, err := ParseHeader([]byte("short")); err == nil {
		t.Fatalf("expected truncated header error")
	}
	if _, err := ParseHeader(make([]byte, HeaderSize)); err == nil {
		t.Fatalf("expected bad magic error")
	}
	if _, err := DecryptBytesGCM([]byte("short"), key); err == nil {
		t.Fatalf("expected short GCM blob error")
	}
	if _, err := EncryptFileToVault("/nonexistent/file.mp4", filepath.Join(t.TempDir(), "x.enc"), key); err == nil {
		t.Fatalf("expected missing source error")
	}
	if _, err := EncryptFileToVault(filepath.Join(t.TempDir(), "a"), filepath.Join(t.TempDir(), "b"), []byte("shortkey")); err == nil {
		t.Fatalf("expected short key error")
	}

	Wipe(key)
	for i, b := range key {
		if b != 0 {
			t.Fatalf("Wipe failed to zero byte %d", i)
		}
	}
}
