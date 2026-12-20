package preview

import "testing"

func TestManagerStartStopAndFrameReplacement(t *testing.T) {
	m := NewManager()
	s := m.StartSession("sn1", StartOptions{IntervalMS: 1000, MaxWidth: 480, Quality: 45})
	if s.ID == "" {
		t.Fatal("session id missing")
	}
	if err := m.SetFrame("sn1", s.ID, []byte("a")); err != nil {
		t.Fatal(err)
	}
	if err := m.SetFrame("sn1", s.ID, []byte("b")); err != nil {
		t.Fatal(err)
	}
	frame, ok := m.GetFrame("sn1")
	if !ok || string(frame) != "b" {
		t.Fatalf("expected latest frame b, got %q ok=%v", frame, ok)
	}
	if !m.StopSession("sn1") {
		t.Fatal("expected session stopped")
	}
	if _, ok := m.GetFrame("sn1"); ok {
		t.Fatal("frame should be cleared after stop")
	}
}

func TestManagerRejectsUnknownSessionFrame(t *testing.T) {
	m := NewManager()
	if err := m.SetFrame("sn1", "bad", []byte("x")); err == nil {
		t.Fatal("expected error")
	}
}

func TestManagerRejectsEmptySessionID(t *testing.T) {
	m := NewManager()
	if err := m.SetFrame("sn1", "", []byte("x")); err == nil {
		t.Fatal("expected error for empty session id")
	}
}

func TestManagerAcceptsStaleSessionIDForActiveSession(t *testing.T) {
	m := NewManager()
	m.StartSession("sn1", StartOptions{})
	if err := m.SetFrame("sn1", "stale-id", []byte("x")); err != nil {
		t.Fatalf("expected stale session id to be accepted while session is active, got %v", err)
	}
	frame, ok := m.GetFrame("sn1")
	if !ok || string(frame) != "x" {
		t.Fatalf("expected frame x to be stored")
	}
}

func TestManagerRejectsOversizedFrame(t *testing.T) {
	m := NewManager()
	s := m.StartSession("sn1", StartOptions{})
	big := make([]byte, 60*1024+1)
	if err := m.SetFrame("sn1", s.ID, big); err == nil {
		t.Fatal("expected error for oversized frame")
	}
}

func TestManagerAcceptsFrameAtLimit(t *testing.T) {
	m := NewManager()
	s := m.StartSession("sn1", StartOptions{})
	atLimit := make([]byte, 60*1024)
	if err := m.SetFrame("sn1", s.ID, atLimit); err != nil {
		t.Fatalf("expected frame at limit to be accepted, got %v", err)
	}
}

func TestManagerDefaultsWhenZero(t *testing.T) {
	m := NewManager()
	s := m.StartSession("sn1", StartOptions{})
	if s.IntervalMS != 1000 {
		t.Fatalf("expected default interval 1000, got %d", s.IntervalMS)
	}
	if s.MaxWidth != 480 {
		t.Fatalf("expected default width 480, got %d", s.MaxWidth)
	}
	if s.Quality != 45 {
		t.Fatalf("expected default quality 45, got %d", s.Quality)
	}
}

func TestManagerClampsOptionsToBounds(t *testing.T) {
	m := NewManager()
	s := m.StartSession("sn1", StartOptions{IntervalMS: 50, MaxWidth: 5000, Quality: 5})
	if s.IntervalMS != 250 {
		t.Fatalf("expected interval clamped to 250, got %d", s.IntervalMS)
	}
	if s.MaxWidth != 1280 {
		t.Fatalf("expected width clamped to 1280, got %d", s.MaxWidth)
	}
	if s.Quality != 20 {
		t.Fatalf("expected quality clamped to 20, got %d", s.Quality)
	}
}

func TestManagerStartSessionReplacesExistingAndClearsFrame(t *testing.T) {
	m := NewManager()
	s1 := m.StartSession("sn1", StartOptions{})
	if err := m.SetFrame("sn1", s1.ID, []byte("a")); err != nil {
		t.Fatal(err)
	}
	s2 := m.StartSession("sn1", StartOptions{})
	if s2.ID == "" {
		t.Fatal("new session id missing")
	}
	if s2.ID == s1.ID {
		t.Fatal("expected a new session id on replace")
	}
	if _, ok := m.GetFrame("sn1"); ok {
		t.Fatal("frame should be cleared after session replace")
	}
	if m.SessionCount() != 1 {
		t.Fatalf("expected 1 session after replace, got %d", m.SessionCount())
	}
}

func TestManagerSessionCount(t *testing.T) {
	m := NewManager()
	if m.SessionCount() != 0 {
		t.Fatalf("expected 0 sessions initially, got %d", m.SessionCount())
	}
	m.StartSession("sn1", StartOptions{})
	m.StartSession("sn2", StartOptions{})
	if m.SessionCount() != 2 {
		t.Fatalf("expected 2 sessions, got %d", m.SessionCount())
	}
	m.StopSession("sn1")
	if m.SessionCount() != 1 {
		t.Fatalf("expected 1 session after stop, got %d", m.SessionCount())
	}
}

func TestManagerStopSessionIfIDDoesNotDeleteReplacement(t *testing.T) {
	m := NewManager()
	s1 := m.StartSession("sn1", StartOptions{})
	s2 := m.StartSession("sn1", StartOptions{})
	if m.StopSessionIfID("sn1", s1.ID) {
		t.Fatal("stale session cleanup must not stop replacement session")
	}
	if got := m.GetSessionID("sn1"); got != s2.ID {
		t.Fatalf("replacement session was deleted, got %q want %q", got, s2.ID)
	}
	if !m.StopSessionIfID("sn1", s2.ID) {
		t.Fatal("current session should be stopped")
	}
}
func TestManagerStopUnknownSession(t *testing.T) {
	m := NewManager()
	if m.StopSession("missing") {
		t.Fatal("expected false when stopping unknown session")
	}
}
