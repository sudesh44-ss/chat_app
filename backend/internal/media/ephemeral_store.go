package media

import (
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"fmt"
	"sync"
	"time"
)

const (
	MaxCloudFallbackBytes = 100 * 1024 * 1024 // 100 MB per object
	MaxStatusMediaBytes   = 15 * 1024 * 1024  // 15 MB locally compressed E2EE status blob cap
	DefaultTotalRamCap    = 512 * 1024 * 1024 // 512 MB bounded RAM budget
	// 20-day (480h) retention lets late recipients download without ever asking for a re-send.
	// Blobs are still purged the moment a 100% verified download ACK arrives (never at a partial 45%).
	DefaultBlobTTL   = 20 * 24 * time.Hour
	DefaultStatusTTL = 24 * time.Hour // Zero permanent cloud storage for 24h Personal & Group Status
)

var (
	ErrBlobNotFound    = errors.New("ephemeral blob not found or expired")
	ErrBlobTooLarge    = errors.New("blob exceeds max allowed size")
	ErrCipherHashWrong = errors.New("ciphertext SHA-256 does not match ticket hash")
	ErrRamCapExceeded  = errors.New("ephemeral media RAM budget exhausted")
)

type blobEntry struct {
	data       []byte
	cipherHash string
	expiresAt  time.Time
}

// EphemeralBlobStore stores encrypted-only media blobs purely in RAM (Zero-Disk)
// when no external Cloudflare R2 bucket base URL is configured.
// Every entry is bounded by TTL and purged immediately upon Purge ACK.
type EphemeralBlobStore struct {
	mu          sync.RWMutex
	entries     map[string]blobEntry
	uploads     map[string]*ChunkedUploadSession
	totalBytes  int64
	maxTotalRam int64
	ticketKey   []byte
}

func NewEphemeralBlobStore(maxTotalRam int64, ticketKey []byte) *EphemeralBlobStore {
	if maxTotalRam <= 0 {
		maxTotalRam = DefaultTotalRamCap
	}
	keyCopy := make([]byte, len(ticketKey))
	copy(keyCopy, ticketKey)
	if len(keyCopy) == 0 {
		keyCopy = make([]byte, 32)
		_, _ = rand.Read(keyCopy)
	}
	return &EphemeralBlobStore{
		entries:     make(map[string]blobEntry),
		uploads:     make(map[string]*ChunkedUploadSession),
		maxTotalRam: maxTotalRam,
		ticketKey:   keyCopy,
	}
}

func (s *EphemeralBlobStore) SignTicket(objectKey string, expiresUnix int64, cipherHash string) string {
	mac := hmac.New(sha256.New, s.ticketKey)
	mac.Write([]byte(fmt.Sprintf("%s|%d|%s", objectKey, expiresUnix, cipherHash)))
	return hex.EncodeToString(mac.Sum(nil))
}

func (s *EphemeralBlobStore) VerifyTicket(objectKey string, expiresUnix int64, cipherHash string, sigHex string, now time.Time) bool {
	if objectKey == "" || cipherHash == "" || sigHex == "" || now.Unix() > expiresUnix {
		return false
	}
	expected := s.SignTicket(objectKey, expiresUnix, cipherHash)
	expectedBytes, err1 := hex.DecodeString(expected)
	gotBytes, err2 := hex.DecodeString(sigHex)
	if err1 != nil || err2 != nil {
		return false
	}
	return hmac.Equal(expectedBytes, gotBytes)
}

func (s *EphemeralBlobStore) Put(objectKey string, cipherBytes []byte, expectedHash string, ttl time.Duration) error {
	if int64(len(cipherBytes)) > MaxCloudFallbackBytes {
		return ErrBlobTooLarge
	}
	sum := sha256.Sum256(cipherBytes)
	actualHash := hex.EncodeToString(sum[:])
	if expectedHash != "" && !hmac.Equal([]byte(actualHash), []byte(expectedHash)) {
		return ErrCipherHashWrong
	}
	if ttl <= 0 {
		ttl = DefaultBlobTTL
	}

	now := time.Now()
	s.mu.Lock()
	defer s.mu.Unlock()
	s.pruneExpiredLocked(now)

	if prev, ok := s.entries[objectKey]; ok {
		s.totalBytes -= int64(len(prev.data))
		delete(s.entries, objectKey)
	}
	if s.totalBytes+int64(len(cipherBytes)) > s.maxTotalRam {
		return ErrRamCapExceeded
	}

	copied := make([]byte, len(cipherBytes))
	copy(copied, cipherBytes)
	s.entries[objectKey] = blobEntry{
		data:       copied,
		cipherHash: actualHash,
		expiresAt:  now.Add(ttl),
	}
	s.totalBytes += int64(len(copied))
	return nil
}

func (s *EphemeralBlobStore) Get(objectKey string) ([]byte, error) {
	now := time.Now()
	s.mu.RLock()
	entry, ok := s.entries[objectKey]
	s.mu.RUnlock()
	if !ok || now.After(entry.expiresAt) {
		if ok {
			s.Purge(objectKey)
		}
		return nil, ErrBlobNotFound
	}
	out := make([]byte, len(entry.data))
	copy(out, entry.data)
	return out, nil
}

// StoredCipherHash returns the ciphertext hash a stored blob was accepted with, so a client can be
// handed a freshly signed download URL (after a 403 / new IP) without re-uploading anything.
func (s *EphemeralBlobStore) StoredCipherHash(objectKey string) (string, error) {
	now := time.Now()
	s.mu.RLock()
	entry, ok := s.entries[objectKey]
	s.mu.RUnlock()
	if !ok || now.After(entry.expiresAt) {
		return "", ErrBlobNotFound
	}
	return entry.cipherHash, nil
}

func (s *EphemeralBlobStore) Purge(objectKey string) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	entry, ok := s.entries[objectKey]
	if !ok {
		return false
	}
	s.totalBytes -= int64(len(entry.data))
	if s.totalBytes < 0 {
		s.totalBytes = 0
	}
	delete(s.entries, objectKey)
	return true
}

func (s *EphemeralBlobStore) RetainedBytes() int64 {
	s.mu.RLock()
	defer s.mu.RUnlock()
	return s.totalBytes
}

func (s *EphemeralBlobStore) pruneExpiredLocked(now time.Time) {
	s.pruneUploadsLocked(now)
	for k, v := range s.entries {
		if now.After(v.expiresAt) {
			s.totalBytes -= int64(len(v.data))
			delete(s.entries, k)
		}
	}
	if s.totalBytes < 0 {
		s.totalBytes = 0
	}
}
