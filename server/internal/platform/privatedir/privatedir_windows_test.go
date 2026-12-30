package privatedir

import (
	"errors"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"

	"golang.org/x/sys/windows"
)

func access(t *testing.T, path string) string {
	t.Helper()
	descriptor, err := windows.GetNamedSecurityInfo(path, windows.SE_FILE_OBJECT, windows.DACL_SECURITY_INFORMATION)
	if err != nil {
		t.Fatal(err)
	}
	return descriptor.String()
}

func TestOnlyThisUserCanOpenTheFolder(t *testing.T) {
	path := filepath.Join(t.TempDir(), "server", "data")
	if err := Make(path); err != nil {
		t.Fatal(err)
	}
	user, err := windows.GetCurrentProcessToken().GetTokenUser()
	if err != nil {
		t.Fatal(err)
	}
	inside := filepath.Join(path, "backups", "test.db")
	if err := os.MkdirAll(filepath.Dir(inside), 0o700); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(inside, []byte("synthetic"), 0o600); err != nil {
		t.Fatal(err)
	}
	for _, p := range []string{path, inside} {
		list := access(t, p)
		// The test user can be an administrator, whom SDDL may abbreviate.
		if !strings.Contains(list, user.User.Sid.String()) && !strings.Contains(list, ";;;LA)") {
			t.Errorf("%s: this user has no entry in %s", p, list)
		}
		if n := strings.Count(list, "("); n != 3 {
			t.Errorf("%s: %d entries, want 3: %s", p, n, list)
		}
		for _, other := range []string{";;;WD)", ";;;BU)", ";;;AU)", ";;;IU)"} { // everyone, users, authenticated, interactive
			if strings.Contains(list, other) {
				t.Errorf("%s: open to others: %s", p, list)
			}
		}
	}
	if err := Make(path); err != nil {
		t.Fatalf("second start: %v", err)
	}
}

func TestEmptyFolderIsMadePrivateOnlyIfItIsOurs(t *testing.T) {
	path := t.TempDir()
	if err := Make(path); err != nil {
		t.Fatal(err)
	}
	if list := access(t, path); strings.Count(list, "(") != 3 || !strings.HasPrefix(list, "D:P") {
		t.Fatalf("access to an existing empty folder: %s", list)
	}

	foreign := t.TempDir()
	// Only an administrator can give a folder away, as on the CI runner.
	if out, err := exec.CommandContext(t.Context(), "icacls", foreign, "/setowner", "*S-1-5-19").CombinedOutput(); err != nil {
		t.Skipf("cannot give the folder to another account: %v: %s", err, out)
	}
	before := access(t, foreign)
	if err := Make(foreign); !errors.Is(err, errForeign) {
		t.Fatalf("another user's folder: %v", err)
	}
	if after := access(t, foreign); after != before {
		t.Fatalf("access changed from %s to %s", before, after)
	}
}

func TestFolderWithOtherFilesKeepsItsAccess(t *testing.T) {
	path := t.TempDir()
	if err := os.WriteFile(filepath.Join(path, "shared.txt"), nil, 0o600); err != nil {
		t.Fatal(err)
	}
	before := access(t, path)
	if err := Make(path); err != nil {
		t.Fatal(err)
	}
	if after := access(t, path); after != before {
		t.Fatalf("access changed from %s to %s", before, after)
	}
}
