package groups

import "testing"

func TestNormalizeSlowMode(t *testing.T) {
	cases := map[int64]int64{
		-5: 0, 0: 0, 1: 30, 29: 30, 30: 30, 45: 60, 60: 60,
		61: 300, 300: 300, 301: 900, 900: 900, 901: 3600, 7200: 3600,
	}
	for input, want := range cases {
		if got := NormalizeSlowMode(input); got != want {
			t.Fatalf("NormalizeSlowMode(%d) = %d, want %d", input, got, want)
		}
	}
}

func TestGovernanceSlowModeSurvivesPersistRoundTrip(t *testing.T) {
	store := NewGovernanceStore()
	store.SetSlowMode("grp_1", 60)
	if got := store.SlowMode("grp_1"); got != 60 {
		t.Fatalf("SlowMode = %d, want 60", got)
	}

	state := store.Snapshot("grp_1")
	if state.SlowModeSeconds != 60 {
		t.Fatalf("snapshot slow mode = %d, want 60", state.SlowModeSeconds)
	}

	restored := NewGovernanceStore()
	restored.Hydrate("grp_1", state)
	if got := restored.SlowMode("grp_1"); got != 60 {
		t.Fatalf("hydrated slow mode = %d, want 60", got)
	}
}
