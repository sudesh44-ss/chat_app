package media

import (
	"bytes"
	"crypto/sha256"
	"encoding/hex"
	"testing"
)

func TestChunkedUploadResumesFromExactByteOffset(t *testing.T) {
	store := NewEphemeralBlobStore(8*1024*1024, []byte("test-signing-key"))
	payload := bytes.Repeat([]byte{0x7A}, 400*1024)
	sum := sha256.Sum256(payload)
	cipherHash := hex.EncodeToString(sum[:])
	key := "ephemeral/NX-ALICE/chunked_1.enc"

	first, err := store.BeginChunkedUpload(key, cipherHash, int64(len(payload)))
	if err != nil {
		t.Fatalf("begin failed: %v", err)
	}
	half := len(payload) * 45 / 100
	uploaded, err := store.AppendChunk(first.ID(), 0, payload[:half])
	if err != nil {
		t.Fatalf("append first chunk failed: %v", err)
	}
	if uploaded != int64(half) {
		t.Fatalf("expected uploaded=%d, got=%d", half, uploaded)
	}

	// Simulated network drop: the client reconnects and re-inits the same object.
	resumed, err := store.BeginChunkedUpload(key, cipherHash, int64(len(payload)))
	if err != nil {
		t.Fatalf("resume begin failed: %v", err)
	}
	offset, expected, resumedKey, err := store.UploadProgress(resumed.ID())
	if err != nil {
		t.Fatalf("progress failed: %v", err)
	}
	if offset != int64(half) || expected != int64(len(payload)) || resumedKey != key {
		t.Fatalf("expected resume at %d/%d for %s, got %d/%d for %s", half, len(payload), key, offset, expected, resumedKey)
	}

	// Wrong offset must be rejected instead of corrupting the payload.
	if _, err := store.AppendChunk(resumed.ID(), int64(half)+10, payload[half+10:half+20]); err != ErrChunkOffsetMismatch {
		t.Fatalf("expected ErrChunkOffsetMismatch, got %v", err)
	}

	// Duplicate retry of an already stored chunk is idempotent.
	if n, err := store.AppendChunk(resumed.ID(), 0, payload[:half]); err != nil || n != int64(half) {
		t.Fatalf("expected idempotent duplicate chunk, got n=%d err=%v", n, err)
	}

	// Resume from 45% to 100%.
	if _, err := store.AppendChunk(resumed.ID(), int64(half), payload[half:]); err != nil {
		t.Fatalf("append remainder failed: %v", err)
	}
	objectKey, completedHash, sizeBytes, err := store.CompleteChunkedUpload(resumed.ID())
	if err != nil {
		t.Fatalf("complete failed: %v", err)
	}
	if objectKey != key || sizeBytes != int64(len(payload)) || completedHash != cipherHash {
		t.Fatalf("unexpected completion: %s / %s / %d", objectKey, completedHash, sizeBytes)
	}

	stored, err := store.Get(key)
	if err != nil {
		t.Fatalf("get stored blob failed: %v", err)
	}
	if !bytes.Equal(stored, payload) {
		t.Fatal("assembled ciphertext does not match the original payload")
	}
}

func TestChunkedUploadSessionIsIpAgnostic(t *testing.T) {
	// Sessions are keyed by upload id + cipher hash only; no client IP is stored, so a sender that
	// switches Wi-Fi -> cellular mid-upload keeps appending from its last confirmed offset.
	store := NewEphemeralBlobStore(4*1024*1024, []byte("test-signing-key"))
	payload := bytes.Repeat([]byte{0x42}, 64*1024)
	sum := sha256.Sum256(payload)
	cipherHash := hex.EncodeToString(sum[:])
	key := "ephemeral/NX-CARA/handoff_upload.enc"

	sess, err := store.BeginChunkedUpload(key, cipherHash, int64(len(payload)))
	if err != nil {
		t.Fatalf("begin failed: %v", err)
	}
	twoFifths := len(payload) * 42 / 100
	if _, err := store.AppendChunk(sess.ID(), 0, payload[:twoFifths]); err != nil {
		t.Fatalf("append before handover failed: %v", err)
	}

	// Same session id submitted from the new client IP: no re-auth, no reset.
	offset, expected, resumedKey, err := store.UploadProgress(sess.ID())
	if err != nil {
		t.Fatalf("progress after handover failed: %v", err)
	}
	if offset != int64(twoFifths) || expected != int64(len(payload)) || resumedKey != key {
		t.Fatalf("expected resume at %d/%d, got %d/%d", twoFifths, len(payload), offset, expected)
	}

	if _, err := store.AppendChunk(sess.ID(), offset, payload[offset:]); err != nil {
		t.Fatalf("append after handover failed: %v", err)
	}
	if _, _, _, err := store.CompleteChunkedUpload(sess.ID()); err != nil {
		t.Fatalf("complete after handover failed: %v", err)
	}
	stored, err := store.Get(key)
	if err != nil || !bytes.Equal(stored, payload) {
		t.Fatalf("payload corrupted across IP handover: %v", err)
	}
}

func TestChunkedUploadRejectsIncompleteAndHashMismatch(t *testing.T) {
	store := NewEphemeralBlobStore(4*1024*1024, []byte("test-signing-key"))
	payload := []byte("encrypted-ciphertext-for-chunked-upload")
	sum := sha256.Sum256(payload)
	cipherHash := hex.EncodeToString(sum[:])
	// Declare a deliberately tampered hash so completion must fail verification.
	if cipherHash[len(cipherHash)-1] == '0' {
		cipherHash = cipherHash[:len(cipherHash)-1] + "1"
	} else {
		cipherHash = cipherHash[:len(cipherHash)-1] + "0"
	}

	key := "ephemeral/NX-BOB/chunked_2.enc"
	sess, err := store.BeginChunkedUpload(key, cipherHash, int64(len(payload)))
	if err != nil {
		t.Fatalf("begin failed: %v", err)
	}
	if _, _, _, err := store.CompleteChunkedUpload(sess.ID()); err != ErrUploadIncomplete {
		t.Fatalf("expected ErrUploadIncomplete, got %v", err)
	}

	if _, err := store.AppendChunk(sess.ID(), 0, payload); err != nil {
		t.Fatalf("append failed: %v", err)
	}
	if _, _, _, err := store.CompleteChunkedUpload(sess.ID()); err != ErrCipherHashWrong {
		t.Fatalf("expected ErrCipherHashWrong for tampered hash, got %v", err)
	}

	if _, err := store.AppendChunk("missing-session", 0, payload); err != ErrUploadNotFound {
		t.Fatalf("expected ErrUploadNotFound, got %v", err)
	}
}
