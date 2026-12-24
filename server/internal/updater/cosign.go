package updater

import (
	"bytes"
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
	exit, ran := errors.AsType[*exec.ExitError](err)
	if !ran {
		return fmt.Errorf("run cosign: %w", err)
	}
	// Cosign exits with 10 and up when a signature is missing or wrong, and with
	// 1 for a signature by someone else, but also when it can't reach Sigstore.
	if exit.ExitCode() >= 10 || bytes.Contains(out, []byte("no matching")) {
		return fmt.Errorf("%w: %s", errNotVerified, lastLine(out))
	}
	return fmt.Errorf("check the signature: %s", lastLine(out))
}
