package vaultcrypto

import (
	"bytes"
	"crypto/rand"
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
