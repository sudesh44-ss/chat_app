package auth

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"testing"
	"time"

	"nexa/wire/internal/identity"
)

func TestHandleUserLookupByNxIDAndPhone(t *testing.T) {
	tmpDir := t.TempDir()
	store, err := identity.NewStore(filepath.Join(tmpDir, "identity.json"))
	if err != nil {
		t.Fatalf("failed to create identity store: %v", err)
	}

	callerAccount := &identity.UserAccount{
		ID:           "acc_caller",
		NxID:         "NX-CALLER01",
		ProfileName:  "Caller One",
		PhoneNumber:  "+919111111111",
		PhoneVerified: true,
		PublicKeyHex: "aa",
		CreatedAt:    time.Now().UnixMilli(),
		UpdatedAt:    time.Now().UnixMilli(),
	}
	targetAccount := &identity.UserAccount{
		ID:           "acc_target",
		NxID:         "NX-29AB731Q",
		ProfileName:  "Ravi",
		PhoneNumber:  "+919876543210",
		PhoneVerified: false, // Also supports non-phone / Google accounts via NX-ID
		PublicKeyHex: "bb1122",
		DhKeyHex:     "cc3344",
		Bio:          "Zero-knowledge engineer",
		CreatedAt:    time.Now().UnixMilli(),
		UpdatedAt:    time.Now().UnixMilli(),
	}
	if err := store.CreateAccount(callerAccount); err != nil {
		t.Fatalf("create caller failed: %v", err)
	}
	if err := store.CreateAccount(targetAccount); err != nil {
		t.Fatalf("create target failed: %v", err)
	}
	_ = store.CreateSession(&identity.Session{
		Token:     "tok_caller_lookup",
		AccountID: callerAccount.ID,
		NxID:      callerAccount.NxID,
		ExpiresAt: time.Now().Add(time.Hour).UnixMilli(),
	})

	handler := NewAuthHandler(store, nil, nil)
	mux := http.NewServeMux()
	handler.RegisterRoutes(mux)

	t.Run("Valid NX-ID lookup returns profile without phone leakage", func(t *testing.T) {
		req := httptest.NewRequest(http.MethodGet, "/api/v1/users/lookup?nx_id=nx-29ab731q", nil)
		req.Header.Set("Authorization", "Bearer tok_caller_lookup")
		rec := httptest.NewRecorder()
		mux.ServeHTTP(rec, req)

		if rec.Code != http.StatusOK {
			t.Fatalf("expected 200 OK, got %d: %s", rec.Code, rec.Body.String())
		}
		var payload map[string]interface{}
		if err := json.Unmarshal(rec.Body.Bytes(), &payload); err != nil {
			t.Fatalf("invalid json: %v", err)
		}
		if payload["exists"] != true || payload["nx_id"] != "NX-29AB731Q" || payload["display_name"] != "Ravi" {
			t.Fatalf("unexpected lookup response: %v", payload)
		}
		if payload["is_self"] == true {
			t.Fatalf("expected is_self false for peer lookup")
		}
		if _, leaked := payload["phone_number"]; leaked {
			t.Fatalf("phone_number must never be exposed in lookup response")
		}
	})

	t.Run("Valid phone lookup resolves NX-ID", func(t *testing.T) {
		req := httptest.NewRequest(http.MethodGet, "/api/v1/users/lookup?phone=%2B919876543210", nil)
		req.Header.Set("Authorization", "Bearer tok_caller_lookup")
		rec := httptest.NewRecorder()
		mux.ServeHTTP(rec, req)

		if rec.Code != http.StatusOK {
			t.Fatalf("expected 200 OK, got %d: %s", rec.Code, rec.Body.String())
		}
		var resp UserResolveResponse
		if err := json.Unmarshal(rec.Body.Bytes(), &resp); err != nil {
			t.Fatalf("invalid json: %v", err)
		}
		if !resp.Exists || resp.NxID != "NX-29AB731Q" || resp.DisplayName != "Ravi" {
			t.Fatalf("unexpected phone lookup response: %+v", resp)
		}
	})

	t.Run("Unknown user returns 404 exists false", func(t *testing.T) {
		req := httptest.NewRequest(http.MethodGet, "/api/v1/users/lookup?nx_id=NX-NOTFOUND", nil)
		req.Header.Set("Authorization", "Bearer tok_caller_lookup")
		rec := httptest.NewRecorder()
		mux.ServeHTTP(rec, req)

		if rec.Code != http.StatusNotFound {
			t.Fatalf("expected 404 NotFound, got %d: %s", rec.Code, rec.Body.String())
		}
		var payload map[string]interface{}
		_ = json.Unmarshal(rec.Body.Bytes(), &payload)
		if payload["exists"] != false {
			t.Fatalf("expected exists=false, got %v", payload)
		}
	})

	t.Run("Self lookup flags is_self true", func(t *testing.T) {
		req := httptest.NewRequest(http.MethodGet, "/api/v1/users/lookup?nx_id=NX-CALLER01", nil)
		req.Header.Set("Authorization", "Bearer tok_caller_lookup")
		rec := httptest.NewRecorder()
		mux.ServeHTTP(rec, req)

		if rec.Code != http.StatusOK {
			t.Fatalf("expected 200 OK, got %d", rec.Code)
		}
		var resp UserResolveResponse
		if err := json.Unmarshal(rec.Body.Bytes(), &resp); err != nil {
			t.Fatalf("invalid json: %v", err)
		}
		if !resp.IsSelf {
			t.Fatalf("expected is_self=true when looking up own NX-ID")
		}
	})
}
