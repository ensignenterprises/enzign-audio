package updater

import (
	"context"
	"errors"
	"fmt"
	"os/exec"
	"time"
)

// Cosign verifies signatures with the cosign program. Home is a writable
// folder where it keeps Sigstore's signing roots between runs.
type Cosign struct{ Home string }

// Verify fails unless identity, a GitHub Actions workflow at a ref, signed ref.
func (c Cosign) Verify(ctx context.Context, ref, identity string) error {
	ctx, cancel := context.WithTimeout(ctx, 2*time.Minute)
	defer cancel()
	cmd := exec.CommandContext(ctx, "cosign", "verify", //nolint:gosec // a digest we computed and a fixed identity
		"--certificate-oidc-issuer", "https://token.actions.githubusercontent.com",
		"--certificate-identity", identity, ref)
	cmd.Env = []string{"PATH=" + programPath, "HOME=" + c.Home}
	out, err := cmd.CombinedOutput()
	if err == nil {
		return nil
	}
	if ctx.Err() != nil {
		return ctx.Err()
	}
	if _, ran := errors.AsType[*exec.ExitError](err); !ran {
		return fmt.Errorf("run cosign: %w", err)
	}
	return fmt.Errorf("%w: %s", errNotVerified, lastLine(out))
}
