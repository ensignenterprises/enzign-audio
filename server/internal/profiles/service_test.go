package profiles

import (
	"errors"
	"strings"
	"testing"
)

func TestRejectInvalidInput(t *testing.T) {
	// Invalid inputs must be rejected before touching storage.
	service := New(nil)
	ctx := t.Context()
	for _, name := range []string{"", "\t\u3000", strings.Repeat("猫", 65), "test\x00name", "test\xff"} {
		if _, err := service.Create(ctx, name, Admin); !errors.Is(err, ErrInvalidName) {
			t.Errorf("Create with %q: %v, want ErrInvalidName", name, err)
		}
		if _, err := service.Rename(ctx, "fixture", name); !errors.Is(err, ErrInvalidName) {
			t.Errorf("Rename with %q: %v, want ErrInvalidName", name, err)
		}
	}
	for _, role := range []Role{"", "ADMIN", "guest"} {
		if _, err := service.Create(ctx, "Test Profile", role); !errors.Is(err, ErrInvalidRole) {
			t.Errorf("Create with %q: %v, want ErrInvalidRole", role, err)
		}
		if _, err := service.SetRole(ctx, "fixture", role); !errors.Is(err, ErrInvalidRole) {
			t.Errorf("SetRole with %q: %v, want ErrInvalidRole", role, err)
		}
	}
}
