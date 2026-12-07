package media

import (
	"bytes"
	"crypto/sha256"
	"encoding/hex"
	"testing"
	"time"
)

func TestStoredCipherHashSupportsUrlRefreshWithoutReupload(t *testing.T) {
	store := NewEphemeralBlobStore(1024*1024, []byte("test-signing-key"))
	ciphertext := []byte("encrypted-aes256gcm-payload")
	sum := sha256.Sum256(ciphertext)
	cipherHash := hex.EncodeToString(sum[:])
	key := "ephemeral/NX-ALICE/refresh_1.enc"

	if err := store.Put(key, ciphertext, cipherHash, time.Minute); err != nil {
		t.Fatalf("unexpected put error: %v", err)
	}
	storedHash, err := store.StoredCipherHash(key)
	if err != nil {
		t.Fatalf("unexpected stored hash error: %v", err)
	}
	if storedHash != cipherHash {
		t.Fatalf("expected %s, got %s", cipherHash, storedHash)
	}

	// A refreshed ticket must verify purely by signature/hash, no client address involved.
	exp := time.Now().Add(15 * time.Minute).Unix()
	sig := store.SignTicket(key, exp, storedHash)
	if !store.VerifyTicket(key, exp, storedHash, sig, time.Now()) {
		t.Fatal("expected refreshed ticket to verify after an IP change")
	}

	if _, err := store.StoredCipherHash("ephemeral/NX-ALICE/missing.enc"); err != ErrBlobNotFound {
		t.Fatalf("expected ErrBlobNotFound, got %v", err)
	}
}

func TestEphemeralBlobStoreLifecycle(t *testing.T) {
	store := NewEphemeralBlobStore(1024*1024, []byte("test-signing-key"))
	ciphertext := []byte("encrypted-aes256gcm-payload")
	sum := sha256.Sum256(ciphertext)
	cipherHash := hex.EncodeToString(sum[:])

	key := "ephemeral/NX-ALICE/1_hash.enc"
	exp := time.Now().Add(15 * time.Minute).Unix()
	sig := store.SignTicket(key, exp, cipherHash)

	if !store.VerifyTicket(key, exp, cipherHash, sig, time.Now()) {
		t.Fatal("expected valid ticket signature to verify")
	}
	if store.VerifyTicket(key, exp, cipherHash, "deadbeef", time.Now()) {
		t.Fatal("expected forged ticket signature to fail")
	}

	if err := store.Put(key, ciphertext, cipherHash, time.Minute); err != nil {
		t.Fatalf("unexpected put error: %v", err)
	}
	if store.RetainedBytes() != int64(len(ciphertext)) {
		t.Fatalf("expected retained=%d, got=%d", len(ciphertext), store.RetainedBytes())
	}

	got, err := store.Get(key)
	if err != nil {
		t.Fatalf("unexpected get error: %v", err)
	}
	if !bytes.Equal(got, ciphertext) {
		t.Fatal("downloaded bytes mismatch")
	}

	if !store.Purge(key) {
		t.Fatal("expected purge to report true")
	}
	if store.RetainedBytes() != 0 {
		t.Fatalf("expected 0 retained bytes after purge, got %d", store.RetainedBytes())
	}
	if _, err := store.Get(key); err == nil {
		t.Fatal("expected purged blob lookup to fail")
	}
}
