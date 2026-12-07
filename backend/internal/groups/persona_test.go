package groups

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"net/http"
	"net/http/httptest"
	"testing"

	"nexa/wire/internal/identity"
)

func patchJSON(t *testing.T, mux *http.ServeMux, token, path string, payload interface{}) *httptest.ResponseRecorder {
	t.Helper()
	body, _ := json.Marshal(payload)
	req := httptest.NewRequest(http.MethodPatch, path, bytes.NewReader(body))
	req.Header.Set("Authorization", "Bearer "+token)
	w := httptest.NewRecorder()
	mux.ServeHTTP(w, req)
	return w
}

func getWithAuth(t *testing.T, mux *http.ServeMux, token, path string) *httptest.ResponseRecorder {
	t.Helper()
	req := httptest.NewRequest(http.MethodGet, path, nil)
	req.Header.Set("Authorization", "Bearer "+token)
	w := httptest.NewRecorder()
	mux.ServeHTTP(w, req)
	return w
}

func TestValidatePersonaNickname(t *testing.T) {
	cases := []struct {
		name    string
		raw     string
		want    string
		wantErr error
	}{
		{name: "trims and collapses", raw: "  Sudesh \u200B \u00B7  Android   Dev ", want: "Sudesh \u00B7 Android Dev"},
		{name: "empty clears", raw: "   ", want: ""},
		{name: "too long", raw: "123456789012345678901234567890123", wantErr: ErrPersonaTooLong},
		{name: "control char", raw: "bad\x07name", wantErr: ErrPersonaControlChar},
		{name: "mention", raw: "@someone", wantErr: ErrPersonaMention},
		{name: "phone with plus", raw: "+91 98765 43210", wantErr: ErrPersonaPhoneExposure},
		{name: "phone digits only", raw: "9876543210", wantErr: ErrPersonaPhoneExposure},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			got, err := ValidatePersonaNickname(tc.raw)
			if tc.wantErr != nil {
				if !errors.Is(err, tc.wantErr) {
					t.Fatalf("expected %v, got %v (value %q)", tc.wantErr, err, got)
				}
				return
			}
			if err != nil {
				t.Fatalf("unexpected error: %v", err)
			}
			if got != tc.want {
				t.Fatalf("expected %q, got %q", tc.want, got)
			}
		})
	}
}

func TestPersonaStoreSetGetListAndClear(t *testing.T) {
	ctx := context.Background()
	store := NewPersonaStore(nil)

	record, err := store.Set(ctx, "GRP-P-1", "NX-ALICE", "  Sudesh \u00B7 Android Dev  ")
	if err != nil {
		t.Fatalf("set persona failed: %v", err)
	}
	if record.Nickname != "Sudesh \u00B7 Android Dev" {
		t.Fatalf("unexpected nickname %q", record.Nickname)
	}

	got, ok, err := store.Get(ctx, "GRP-P-1", "NX-ALICE")
	if err != nil || !ok {
		t.Fatalf("get persona failed: ok=%v err=%v", ok, err)
	}
	if got.Nickname != record.Nickname {
		t.Fatalf("expected %q, got %q", record.Nickname, got.Nickname)
	}

	if _, err := store.Set(ctx, "GRP-P-1", "NX-BOB", "Bob"); err != nil {
		t.Fatalf("set bob persona failed: %v", err)
	}
	personas, err := store.List(ctx, "GRP-P-1")
	if err != nil {
		t.Fatalf("list personas failed: %v", err)
	}
	if len(personas) != 2 {
		t.Fatalf("expected 2 personas, got %d", len(personas))
	}

	if _, err := store.Set(ctx, "GRP-P-1", "NX-ALICE", ""); err != nil {
		t.Fatalf("clear persona failed: %v", err)
	}
	if _, ok, _ := store.Get(ctx, "GRP-P-1", "NX-ALICE"); ok {
		t.Fatalf("cleared persona is still present")
	}

	if _, err := store.Set(ctx, "GRP-P-1", "NX-ALICE", "+91 98765 43210"); err == nil {
		t.Fatalf("expected phone-like persona to be rejected")
	}
	if _, err := store.Set(ctx, "", "NX-ALICE", "Name"); err == nil {
		t.Fatalf("expected empty group id to be rejected")
	}
}

func TestPersonaEndpointEnforcesMembershipAndBroadcasts(t *testing.T) {
	store, err := identity.NewStore(t.TempDir() + "/ident.json")
	if err != nil {
		t.Fatalf("identity store error: %v", err)
	}
	tokAlice := createUserSession(t, store, "NX-ALICE-01", "Alice")
	tokBob := createUserSession(t, store, "NX-BOB-02", "Bob")
	tokMallory := createUserSession(t, store, "NX-MALLORY-03", "Mallory")

	repo := NewMemoryRepository(store)
	hub := &spyHub{}
	handler := NewHandler(repo, store, hub)
	handler.SetPersonaStore(NewPersonaStore(nil))
	mux := http.NewServeMux()
	handler.RegisterRoutes(mux)
	createTestGroup(t, mux, tokAlice, "GRP-PERSONA-1", "NX-BOB-02")

	path := "/api/v1/groups/GRP-PERSONA-1/persona"
	startEvents := len(hub.events)

	resp := patchJSON(t, mux, tokAlice, path, map[string]string{
		"nickname": "Sudesh \u00B7 Android Dev",
	})
	if resp.Code != http.StatusOK {
		t.Fatalf("expected 200, got %d (%s)", resp.Code, resp.Body.String())
	}
	var saved GroupPersona
	if err := json.NewDecoder(resp.Body).Decode(&saved); err != nil {
		t.Fatalf("decode response: %v", err)
	}
	if saved.Nickname != "Sudesh \u00B7 Android Dev" || saved.UserNxID != "NX-ALICE-01" {
		t.Fatalf("unexpected persona response: %+v", saved)
	}

	var aliceNotified, bobNotified bool
	for _, event := range hub.events[startEvents:] {
		if event["type"] != "GROUP_PERSONA_UPDATED" {
			continue
		}
		payload, _ := event["payload"].(map[string]interface{})
		if payload == nil {
			t.Fatalf("persona event missing payload: %+v", event)
		}
		if payload["nickname"] != "Sudesh \u00B7 Android Dev" {
			t.Fatalf("unexpected broadcast nickname: %+v", payload)
		}
		if event["nx_id"] == "NX-ALICE-01" {
			aliceNotified = true
		}
		if event["nx_id"] == "NX-BOB-02" {
			bobNotified = true
		}
	}
	if !aliceNotified || !bobNotified {
		t.Fatalf("expected persona broadcast to both members, got %+v", hub.events[startEvents:])
	}

	// Another member can read the group's persona map.
	getResp := getWithAuth(t, mux, tokBob, path)
	if getResp.Code != http.StatusOK {
		t.Fatalf("expected 200 on GET, got %d (%s)", getResp.Code, getResp.Body.String())
	}
	var listing struct {
		GroupID  string         `json:"group_id"`
		Personas []GroupPersona `json:"personas"`
	}
	if err := json.NewDecoder(getResp.Body).Decode(&listing); err != nil {
		t.Fatalf("decode listing: %v", err)
	}
	if listing.GroupID != "GRP-PERSONA-1" || len(listing.Personas) != 1 {
		t.Fatalf("unexpected listing: %+v", listing)
	}

	// Non-members cannot read or write personas.
	if resp := patchJSON(t, mux, tokMallory, path, map[string]string{"nickname": "Mallory"}); resp.Code != http.StatusForbidden {
		t.Fatalf("expected 403 for non-member, got %d", resp.Code)
	}
	if resp := getWithAuth(t, mux, tokMallory, path); resp.Code != http.StatusForbidden {
		t.Fatalf("expected 403 for non-member GET, got %d", resp.Code)
	}

	// Invalid nicknames and unauthenticated calls are rejected before touching storage.
	if resp := patchJSON(t, mux, tokAlice, path, map[string]string{"nickname": "9876543210"}); resp.Code != http.StatusBadRequest {
		t.Fatalf("expected 400 for phone-like nickname, got %d", resp.Code)
	}
	unauthReq := httptest.NewRequest(http.MethodGet, path, nil)
	unauthRec := httptest.NewRecorder()
	mux.ServeHTTP(unauthRec, unauthReq)
	if unauthRec.Code != http.StatusUnauthorized {
		t.Fatalf("expected 401 without auth, got %d", unauthRec.Code)
	}
}
