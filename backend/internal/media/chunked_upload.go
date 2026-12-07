package media

import (
	"crypto/rand"
	"encoding/hex"
	"errors"
	"time"
)

var (
	ErrUploadNotFound      = errors.New("chunked upload session not found or expired")
	ErrChunkOffsetMismatch = errors.New("chunk offset does not match server-confirmed uploaded bytes")
	ErrEmptyChunk          = errors.New("empty chunk")
	ErrUploadIncomplete    = errors.New("chunked upload is incomplete")
	ErrUploadUnknownTarget = errors.New("chunked upload session has no target object")
)

// ChunkedUploadSession tracks a resumable sender upload. A drop at 45% keeps the bytes already
// stored, and a reconnect continues from UploadedBytes instead of re-sending from zero.
type ChunkedUploadSession struct {
	id            string
	objectKey     string
	cipherHash    string
	expectedBytes int64
	uploadedBytes int64
	buf           []byte
	expiresAt     time.Time
}

// ID returns the opaque upload session id given to the client.
func (u *ChunkedUploadSession) ID() string { return u.id }

// BeginChunkedUpload opens (or returns the still-live) chunked upload for an object.
func (s *EphemeralBlobStore) BeginChunkedUpload(objectKey, cipherHash string, totalBytes int64) (*ChunkedUploadSession, error) {
	if totalBytes <= 0 || totalBytes > MaxCloudFallbackBytes {
		return nil, ErrBlobTooLarge
	}
	now := time.Now()
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.uploads == nil {
		s.uploads = make(map[string]*ChunkedUploadSession)
	}
	for id, up := range s.uploads {
		if now.After(up.expiresAt) {
			delete(s.uploads, id)
		}
	}
	// Reconnect for the same object resumes at its confirmed byte offset.
	for _, up := range s.uploads {
		if up.objectKey == objectKey && up.cipherHash == cipherHash && up.expectedBytes == totalBytes {
			return up, nil
		}
	}
	rawID := make([]byte, 16)
	if _, err := rand.Read(rawID); err != nil {
		return nil, err
	}
	sess := &ChunkedUploadSession{
		id:            hex.EncodeToString(rawID),
		objectKey:     objectKey,
		cipherHash:    cipherHash,
		expectedBytes: totalBytes,
		buf:           make([]byte, totalBytes),
		expiresAt:     now.Add(DefaultBlobTTL),
	}
	s.uploads[sess.id] = sess
	return sess, nil
}

func (s *EphemeralBlobStore) liveUploadLocked(uploadID string, now time.Time) (*ChunkedUploadSession, error) {
	up, ok := s.uploads[uploadID]
	if !ok || now.After(up.expiresAt) {
		if ok {
			delete(s.uploads, uploadID)
		}
		return nil, ErrUploadNotFound
	}
	return up, nil
}

// UploadProgress returns the server-confirmed byte offset for an upload session.
func (s *EphemeralBlobStore) UploadProgress(uploadID string) (uploadedBytes int64, expectedBytes int64, objectKey string, err error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	up, err := s.liveUploadLocked(uploadID, time.Now())
	if err != nil {
		return 0, 0, "", err
	}
	return up.uploadedBytes, up.expectedBytes, up.objectKey, nil
}

// AppendChunk stores a chunk at the exact confirmed offset and returns the new uploaded byte count.
// Re-sending the same chunk (a retry) is idempotent instead of corrupting the payload.
func (s *EphemeralBlobStore) AppendChunk(uploadID string, offset int64, chunk []byte) (int64, error) {
	if len(chunk) == 0 {
		return 0, ErrEmptyChunk
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	up, err := s.liveUploadLocked(uploadID, time.Now())
	if err != nil {
		return 0, err
	}
	if offset < up.uploadedBytes && offset+int64(len(chunk)) <= up.uploadedBytes {
		return up.uploadedBytes, nil
	}
	if offset != up.uploadedBytes {
		return up.uploadedBytes, ErrChunkOffsetMismatch
	}
	if offset+int64(len(chunk)) > up.expectedBytes {
		return up.uploadedBytes, ErrBlobTooLarge
	}
	copy(up.buf[offset:], chunk)
	up.uploadedBytes = offset + int64(len(chunk))
	up.expiresAt = time.Now().Add(DefaultBlobTTL)
	return up.uploadedBytes, nil
}

// CompleteChunkedUpload assembles the verified ciphertext and stores it as an ephemeral blob.
func (s *EphemeralBlobStore) CompleteChunkedUpload(uploadID string) (objectKey string, cipherHash string, sizeBytes int64, err error) {
	s.mu.Lock()
	up, err := s.liveUploadLocked(uploadID, time.Now())
	if err != nil {
		s.mu.Unlock()
		return "", "", 0, err
	}
	if up.uploadedBytes < up.expectedBytes {
		s.mu.Unlock()
		return "", "", up.uploadedBytes, ErrUploadIncomplete
	}
	objectKey = up.objectKey
	cipherHash = up.cipherHash
	sizeBytes = up.expectedBytes
	assembled := make([]byte, len(up.buf))
	copy(assembled, up.buf)
	delete(s.uploads, uploadID)
	s.mu.Unlock()

	if err := s.Put(objectKey, assembled, cipherHash, DefaultBlobTTL); err != nil {
		return "", "", 0, err
	}
	return objectKey, cipherHash, sizeBytes, nil
}

func (s *EphemeralBlobStore) pruneUploadsLocked(now time.Time) {
	for id, up := range s.uploads {
		if now.After(up.expiresAt) {
			delete(s.uploads, id)
		}
	}
}
