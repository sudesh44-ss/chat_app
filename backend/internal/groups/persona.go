package groups

import (
	"context"
	"errors"
	"strings"
	"sync"
	"time"
	"unicode"

	"github.com/jackc/pgx/v5/pgxpool"
)

// GroupPersona is a member's nickname scoped to one group. It never mutates the
// global NEXA profile and never contains a phone number.
type GroupPersona struct {
	GroupID   string `json:"group_id"`
	UserNxID  string `json:"user_nx_id"`
	Nickname  string `json:"nickname"`
	UpdatedAt int64  `json:"updated_at"`
}

const (
	MaxPersonaNicknameLength = 32
	maxPersonaNicknameRunes  = MaxPersonaNicknameLength
)

var (
	ErrPersonaTooLong       = errors.New("nickname is longer than 32 characters")
	ErrPersonaControlChar   = errors.New("nickname contains control characters")
	ErrPersonaMention       = errors.New("nickname must not look like a mention")
	ErrPersonaPhoneExposure = errors.New("nickname must not expose a phone number")
	ErrPersonaEmptyGroup    = errors.New("group id is required")
	ErrPersonaEmptyUser     = errors.New("user id is required")
)

// ValidatePersonaNickname normalises and validates a per-group nickname.
// An empty result is valid and means "clear the override".
func ValidatePersonaNickname(raw string) (string, error) {
	cleaned := strings.Map(func(r rune) rune {
		switch r {
		case '\u200B', '\u200C', '\u200D', '\uFEFF':
			return -1
		}
		return r
	}, raw)
	cleaned = strings.Join(strings.Fields(cleaned), " ")

	if cleaned == "" {
		return "", nil
	}
	runes := []rune(cleaned)
	if len(runes) > maxPersonaNicknameRunes {
		return "", ErrPersonaTooLong
	}
	for _, r := range runes {
		if unicode.IsControl(r) {
			return "", ErrPersonaControlChar
		}
	}
	if strings.HasPrefix(cleaned, "@") {
		return "", ErrPersonaMention
	}
	digits := 0
	for _, r := range runes {
		if unicode.IsDigit(r) {
			digits++
		}
	}
	onlyDigits := digits == len(runes)
	if digits >= 10 && (strings.HasPrefix(cleaned, "+") || onlyDigits) {
		return "", ErrPersonaPhoneExposure
	}
	return cleaned, nil
}

// PersonaStore keeps per-(group, member) nicknames. It is durable when a PostgreSQL
// pool is supplied and safely in-memory otherwise (dev / tests).
type PersonaStore struct {
	mu       sync.RWMutex
	pool     *pgxpool.Pool
	personas map[string]map[string]GroupPersona
}

func NewPersonaStore(pool *pgxpool.Pool) *PersonaStore {
	return &PersonaStore{
		pool:     pool,
		personas: make(map[string]map[string]GroupPersona),
	}
}

func (s *PersonaStore) EnsureSchema(ctx context.Context) error {
	if s.pool == nil {
		return nil
	}
	_, err := s.pool.Exec(ctx, `
		CREATE TABLE IF NOT EXISTS nexa_group_personas (
			group_id TEXT NOT NULL REFERENCES nexa_groups(group_id) ON DELETE CASCADE,
			user_nx_id TEXT NOT NULL,
			nickname TEXT NOT NULL,
			updated_at BIGINT NOT NULL,
			PRIMARY KEY (group_id, user_nx_id)
		)`)
	return err
}

func (s *PersonaStore) Set(ctx context.Context, groupID, userNxID, rawNickname string) (GroupPersona, error) {
	groupID = strings.TrimSpace(groupID)
	userNxID = strings.TrimSpace(userNxID)
	if groupID == "" {
		return GroupPersona{}, ErrPersonaEmptyGroup
	}
	if userNxID == "" {
		return GroupPersona{}, ErrPersonaEmptyUser
	}
	nickname, err := ValidatePersonaNickname(rawNickname)
	if err != nil {
		return GroupPersona{}, err
	}
	now := time.Now().UnixMilli()

	if s.pool != nil {
		if nickname == "" {
			_, err = s.pool.Exec(ctx,
				`DELETE FROM nexa_group_personas WHERE group_id = $1 AND user_nx_id = $2`,
				groupID, userNxID)
		} else {
			_, err = s.pool.Exec(ctx, `
				INSERT INTO nexa_group_personas (group_id, user_nx_id, nickname, updated_at)
				VALUES ($1, $2, $3, $4)
				ON CONFLICT (group_id, user_nx_id)
				DO UPDATE SET nickname = EXCLUDED.nickname, updated_at = EXCLUDED.updated_at`,
				groupID, userNxID, nickname, now)
		}
		if err != nil {
			return GroupPersona{}, err
		}
	}

	s.mu.Lock()
	defer s.mu.Unlock()
	if nickname == "" {
		if group, ok := s.personas[groupID]; ok {
			delete(group, userNxID)
			if len(group) == 0 {
				delete(s.personas, groupID)
			}
		}
		return GroupPersona{GroupID: groupID, UserNxID: userNxID, UpdatedAt: now}, nil
	}
	record := GroupPersona{GroupID: groupID, UserNxID: userNxID, Nickname: nickname, UpdatedAt: now}
	group, ok := s.personas[groupID]
	if !ok {
		group = make(map[string]GroupPersona)
		s.personas[groupID] = group
	}
	group[userNxID] = record
	return record, nil
}

func (s *PersonaStore) Get(ctx context.Context, groupID, userNxID string) (GroupPersona, bool, error) {
	if s.pool != nil {
		var record GroupPersona
		err := s.pool.QueryRow(ctx, `
			SELECT group_id, user_nx_id, nickname, updated_at
			FROM nexa_group_personas WHERE group_id = $1 AND user_nx_id = $2`,
			groupID, userNxID,
		).Scan(&record.GroupID, &record.UserNxID, &record.Nickname, &record.UpdatedAt)
		if err != nil {
			return GroupPersona{}, false, nil
		}
		return record, true, nil
	}
	s.mu.RLock()
	defer s.mu.RUnlock()
	record, ok := s.personas[groupID][userNxID]
	return record, ok, nil
}

func (s *PersonaStore) List(ctx context.Context, groupID string) ([]GroupPersona, error) {
	if s.pool != nil {
		rows, err := s.pool.Query(ctx, `
			SELECT group_id, user_nx_id, nickname, updated_at
			FROM nexa_group_personas WHERE group_id = $1 ORDER BY user_nx_id`,
			groupID)
		if err != nil {
			return nil, err
		}
		defer rows.Close()
		var out []GroupPersona
		for rows.Next() {
			var record GroupPersona
			if err := rows.Scan(&record.GroupID, &record.UserNxID, &record.Nickname, &record.UpdatedAt); err != nil {
				return nil, err
			}
			out = append(out, record)
		}
		return out, rows.Err()
	}

	s.mu.RLock()
	defer s.mu.RUnlock()
	group := s.personas[groupID]
	out := make([]GroupPersona, 0, len(group))
	for _, record := range group {
		out = append(out, record)
	}
	return out, nil
}
