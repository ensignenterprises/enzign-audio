package main

import (
	"cmp"
	"context"
	"encoding/json"
	"errors"
	"flag"
	"fmt"
	"io"
	"net"
	"net/http"
	"path/filepath"
	"strings"
	"text/tabwriter"
	"time"
	"unicode"

	"github.com/ensignenterprises/enzign-audio/server/internal/apiclient"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
)

type adminCommand struct {
	usage string
	run   func(ctx context.Context, c *apiclient.ClientWithResponses, fs *flag.FlagSet, args []string, out io.Writer) error
}

var adminCommands = map[string]adminCommand{
	"pair":           {"pair PROFILE [-home-only | -valid DURATION]", runPair},
	"devices":        {"devices", runDevices},
	"duplicates":     {"duplicates", runDuplicates},
	"approve":        {"approve DEVICE-ID", runApprove},
	"revoke":         {"revoke DEVICE-ID", runRevoke},
	"setup":          {"setup [-open]", runSetup},
	"profiles":       {"profiles", runProfiles},
	"add-profile":    {"add-profile NAME [-admin]", runAddProfile},
	"rename-profile": {"rename-profile PROFILE NEW-NAME", runRenameProfile},
	"delete-profile": {"delete-profile PROFILE -yes", runDeleteProfile},
}

func isAdminCommand(name string) bool {
	_, ok := adminCommands[name]
	return ok
}

// runAdmin runs a subcommand against the server's admin socket (ADR 0012).
func runAdmin(args []string, getenv func(string) string, out io.Writer) error {
	cmd := adminCommands[args[0]]
	fs := flag.NewFlagSet(args[0], flag.ContinueOnError)
	fs.SetOutput(io.Discard)
	dataDir := fs.String("data-dir", cmp.Or(getenv("ENZIGN_AUDIO_DATA_DIR"), config.Defaults().DataDir),
		"the running server's data directory")
	timeout := 2 * time.Minute
	if args[0] == "duplicates" {
		timeout = 30 * time.Minute
	}
	ctx, cancel := context.WithTimeout(context.Background(), timeout)
	defer cancel()
	client, err := apiclient.NewClientWithResponses("http://admin/api/v1", apiclient.WithHTTPClient(&http.Client{
		Transport: &http.Transport{DialContext: func(ctx context.Context, _, _ string) (net.Conn, error) {
			var d net.Dialer
			socket := adminSocket(*dataDir) // read after the subcommand parsed its flags
			if !filepath.IsAbs(socket) {
				return nil, fmt.Errorf("admin socket path %q must be absolute", socket)
			}
			c, err := d.DialContext(ctx, "unix", socket)
			if err != nil {
				return nil, fmt.Errorf("cannot reach the server at %s (is it running with this data directory?): %w", socket, err)
			}
			return c, nil
		}},
	}))
	if err != nil {
		return err
	}
	err = cmd.run(ctx, client, fs, args[1:], out)
	if errors.Is(err, flag.ErrHelp) || errors.Is(err, errUsage) {
		return fmt.Errorf("usage: enzign-audio %s [-data-dir DIR]", cmd.usage)
	}
	return err
}

var errUsage = errors.New("usage")

// parse reads flags before and after positional arguments, so both
// "revoke ID -data-dir DIR" and "revoke -data-dir DIR ID" work, and checks
// the number of positional arguments, unless wantArgs is negative.
func parse(fs *flag.FlagSet, args []string, wantArgs int) ([]string, error) {
	var positional []string
	for {
		if err := fs.Parse(args); err != nil {
			return nil, err
		}
		if fs.NArg() == 0 {
			break
		}
		positional = append(positional, fs.Arg(0))
		args = fs.Args()[1:]
	}
	if wantArgs >= 0 && len(positional) != wantArgs {
		return nil, errUsage
	}
	return positional, nil
}

func runPair(ctx context.Context, c *apiclient.ClientWithResponses, fs *flag.FlagSet, args []string, out io.Writer) error {
	profile := fs.String("profile", "", "display name of the profile the app will act for")
	homeOnly := fs.Bool("home-only", false, "pair the app for home-network access only")
	valid := fs.Duration("valid", 0, "how long a remote invite stays valid, from 5m to 24h (default 5m)")
	rest, err := parse(fs, args, -1)
	if err != nil {
		return err
	}
	// The profile is positional; -profile NAME still works.
	switch {
	case len(rest) == 1 && *profile == "":
		*profile = rest[0]
	case len(rest) != 0:
		return errUsage
	}
	if strings.TrimSpace(*profile) == "" || *valid%time.Minute != 0 || *valid < 0 {
		return errUsage
	}
	body := apiclient.CreatePairingJSONRequestBody{ProfileName: *profile, HomeOnly: homeOnly}
	if *valid != 0 {
		minutes := int(*valid / time.Minute)
		body.ValidMinutes = &minutes
	}
	resp, err := c.CreatePairingWithResponse(ctx, body)
	if err != nil {
		return err
	}
	if resp.JSON201 == nil {
		return problemError(resp.HTTPResponse, resp.Body)
	}
	p := resp.JSON201
	if err := writeQR(out, p.Link); err != nil {
		return err
	}
	if _, err := fmt.Fprintf(out, `
Scan this code with the Enzign Archive app before %s. It works once.
Pairing link: %s
`, p.ExpiresAt.Local().Format(time.DateTime), p.Link); err != nil {
		return err
	}
	if p.HomeOnly != nil && *p.HomeOnly {
		_, err := fmt.Fprintln(out, "\nConnect your app to the server's home network to pair and use it.")
		return err
	}
	_, err = fmt.Fprint(out, `
Send the link privately; the app can paste it instead of scanning. The
phone then waits for you: run "enzign-audio devices", check that the
fingerprint matches the one the phone shows, and run
"enzign-audio approve DEVICE-ID". Revoke a device to dismiss it.

Away from home, the app's traffic may pass through an encrypted relay. The
relay's operator can see that two devices connect and how much data flows,
but not what. Pair with -home-only for home-network access only. Start the
server with -remote=false to turn off remote access for everyone.
`)
	return err
}

func runDevices(ctx context.Context, c *apiclient.ClientWithResponses, fs *flag.FlagSet, args []string, out io.Writer) error {
	if _, err := parse(fs, args, 0); err != nil {
		return err
	}
	resp, err := c.ListDevicesWithResponse(ctx)
	if err != nil {
		return err
	}
	if resp.JSON200 == nil {
		return problemError(resp.HTTPResponse, resp.Body)
	}
	if len(resp.JSON200.Items) == 0 {
		_, err := fmt.Fprintln(out, "No paired devices. Pair one with: enzign-audio pair PROFILE")
		return err
	}
	w := tabwriter.NewWriter(out, 0, 0, 2, ' ', 0)
	_, _ = fmt.Fprintln(w, "ID\tNAME\tPROFILE ID\tPAIRED\tSTATUS\tAWAY\tFINGERPRINT")
	for _, d := range resp.JSON200.Items {
		// Only devices paired over tailcat have a key, and so a fingerprint,
		// and can reach the server away from home (ADR 0015).
		fingerprint, status, away := "-", apiclient.Approved, "no (home only)"
		if d.Fingerprint != nil {
			fingerprint, away = *d.Fingerprint, "yes"
		}
		if d.Status != nil {
			status = *d.Status
		}
		_, _ = fmt.Fprintf(w, "%s\t%s\t%s\t%s\t%s\t%s\t%s\n", printable(d.Id), printable(d.Name), printable(d.ProfileId),
			d.PairedAt.Local().Format(time.DateTime), printable(string(status)), away, printable(fingerprint))
	}
	return w.Flush()
}

func runApprove(ctx context.Context, c *apiclient.ClientWithResponses, fs *flag.FlagSet, args []string, out io.Writer) error {
	rest, err := parse(fs, args, 1)
	if err != nil {
		return err
	}
	resp, err := c.ApproveDeviceWithResponse(ctx, rest[0])
	if err != nil {
		return err
	}
	if resp.StatusCode() != http.StatusNoContent {
		return problemError(resp.HTTPResponse, resp.Body)
	}
	_, err = fmt.Fprintln(out, "Approved. The device can now use the server.")
	return err
}

func runRevoke(ctx context.Context, c *apiclient.ClientWithResponses, fs *flag.FlagSet, args []string, out io.Writer) error {
	rest, err := parse(fs, args, 1)
	if err != nil {
		return err
	}
	resp, err := c.RevokeDeviceWithResponse(ctx, rest[0])
	if err != nil {
		return err
	}
	if resp.StatusCode() != http.StatusNoContent {
		return problemError(resp.HTTPResponse, resp.Body)
	}
	_, err = fmt.Fprintln(out, "Revoked. The device was disconnected and can no longer connect.")
	return err
}

// runSetup prints where to open the setup page (ADR 0030), or opens it on
// Windows. Elsewhere it doesn't start the browser: other people on the computer
// could read the code from its command line.
func runSetup(ctx context.Context, c *apiclient.ClientWithResponses, fs *flag.FlagSet, args []string, out io.Writer) error {
	open := fs.Bool("open", false, "open the page in the browser (Windows)")
	if _, err := parse(fs, args, 0); err != nil {
		return err
	}
	resp, err := c.CreateSetupCodeWithResponse(ctx)
	if err != nil {
		return err
	}
	if resp.JSON201 == nil {
		return problemError(resp.HTTPResponse, resp.Body)
	}
	if *open {
		return openBrowser(resp.JSON201.Url)
	}
	_, err = fmt.Fprintf(out, "Open this address in a browser on this computer before %s. It works once.\n%s\n",
		resp.JSON201.ExpiresAt.Local().Format(time.TimeOnly), resp.JSON201.Url)
	return err
}

// problemError turns an RFC 9457 response into an error message.
func problemError(resp *http.Response, body []byte) error {
	var p apiclient.Problem
	if json.Unmarshal(body, &p) == nil && p.Detail != nil {
		return errors.New(printable(*p.Detail))
	}
	if json.Unmarshal(body, &p) == nil && p.Title != "" {
		return errors.New(printable(p.Title))
	}
	return fmt.Errorf("server answered %s", resp.Status)
}

// printable keeps server-supplied text from moving the cursor or
// reordering the terminal's output.
func printable(s string) string {
	return strings.Map(func(r rune) rune {
		if unicode.IsPrint(r) {
			return r
		}
		return '?'
	}, s)
}
