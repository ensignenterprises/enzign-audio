package system

import (
	"slices"
	"testing"
)

func TestInfoNormalizesCapabilities(t *testing.T) {
	s := New("Enzign Archive", "1.2.3", []string{"lyrics", "books", "lyrics"}, nil)
	got := s.Info()
	if want := []string{"books", "lyrics"}; !slices.Equal(got.Capabilities, want) {
		t.Fatalf("capabilities = %v, want %v", got.Capabilities, want)
	}
	if got.APIRevision < 1 {
		t.Fatalf("api revision = %d, want at least 1", got.APIRevision)
	}
	if !slices.Equal(got.APIVersions, []string{"v1"}) {
		t.Fatalf("api versions = %v", got.APIVersions)
	}
}

func TestInfoReturnsCopies(t *testing.T) {
	s := New("Enzign Archive", "dev", []string{"books"}, nil)
	i := s.Info()
	i.Capabilities[0] = "changed"
	if s.Info().Capabilities[0] != "books" {
		t.Fatal("Info leaked internal state")
	}
}
