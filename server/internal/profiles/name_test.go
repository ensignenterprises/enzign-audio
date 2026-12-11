package profiles

import (
	"errors"
	"strings"
	"testing"
)

func TestCanonicallyEquivalentNamesCollide(t *testing.T) {
	// U+1F80 folds to U+1F00 U+03B9. Folding before decomposing would leave the
	// circumflex on the iota and make these two spellings of one name distinct.
	const precomposed, decomposed = "ᾀ̂", "ἀ̂ι"
	if a, b := nameKey(precomposed), nameKey(decomposed); a != b {
		t.Fatalf("name keys differ: %q and %q", a, b)
	}
	service, _ := openService(t)
	createProfile(t, service, precomposed, Admin)
	if _, err := service.Create(t.Context(), decomposed, Member); !errors.Is(err, ErrDuplicateName) {
		t.Fatalf("canonically equivalent create: %v, want ErrDuplicateName", err)
	}
}

func TestRejectLongCombiningRuns(t *testing.T) {
	// Past 30 non-starters Go's normalizer inserts U+034F, so these canonically
	// equivalent names would get different keys, and a literal U+034F would
	// collide with the inserted one.
	marks := strings.Repeat("\u0305", 30)
	service := New(nil)
	for _, name := range []string{
		"x" + marks + "\u0316",
		"x\u0316" + marks,
		"x" + marks + "\u034f\u0316",
		"x" + strings.Repeat("\u0301", maxCombiningRun+1),
	} {
		if _, err := service.Create(t.Context(), name, Admin); !errors.Is(err, ErrInvalidName) {
			t.Errorf("Create with %d combining marks: %v, want ErrInvalidName", len([]rune(name))-1, err)
		}
	}
	if _, ok := normalizeName("x" + strings.Repeat("\u0301", maxCombiningRun)); !ok {
		t.Errorf("rejected a name with %d combining marks", maxCombiningRun)
	}
}
