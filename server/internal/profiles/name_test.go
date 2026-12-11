package profiles

import (
	"errors"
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
