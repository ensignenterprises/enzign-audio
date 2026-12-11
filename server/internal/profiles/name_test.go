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

func TestRejectNamesTheNormalizerWouldSplit(t *testing.T) {
	// Past 30 non-starters Go's normalizer inserts U+034F, so canonically
	// equivalent names would get different keys, and a literal U+034F would
	// collide with an inserted one. U+1161 counts as a non-starter there even
	// though its combining class is zero.
	marks, jamo := strings.Repeat("\u0305", 30), strings.Repeat("\u1161", 29)
	service := New(nil)
	for _, name := range []string{
		"x" + marks + "\u0316",
		"x\u0316" + marks,
		jamo + "\u0305\u0316",
		jamo + "\u0316\u0305",
		strings.Repeat("\u1161", 31),
	} {
		if _, err := service.Create(t.Context(), name, Admin); !errors.Is(err, ErrInvalidName) {
			t.Errorf("Create with %q: %v, want ErrInvalidName", name, err)
		}
	}
	// A literal joiner the normalizer didn't add is fine. Its look-alike
	// without the joiner is rejected above, so the two can't collide.
	if _, ok := normalizeName(strings.Repeat("\u1161", 30) + "\u034f\u1161"); !ok {
		t.Error("rejected a name whose joiner is literal")
	}
	if _, ok := normalizeName("x" + strings.Repeat("\u0301", 16)); !ok {
		t.Error("rejected a name with ordinary stacked marks")
	}
}
