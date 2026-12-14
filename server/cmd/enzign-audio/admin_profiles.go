package main

import (
	"context"
	"errors"
	"flag"
	"fmt"
	"io"
	"net/http"
	"strings"
	"text/tabwriter"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/apiclient"
)

func runProfiles(ctx context.Context, c *apiclient.ClientWithResponses, fs *flag.FlagSet, args []string, out io.Writer) error {
	if _, err := parse(fs, args, 0); err != nil {
		return err
	}
	list, err := listProfiles(ctx, c)
	if err != nil {
		return err
	}
	w := tabwriter.NewWriter(out, 0, 0, 2, ' ', 0)
	_, _ = fmt.Fprintln(w, "ID\tNAME\tROLE\tCREATED")
	for _, p := range list {
		_, _ = fmt.Fprintf(w, "%s\t%s\t%s\t%s\n", printable(p.Id), printable(p.DisplayName), printable(string(p.Role)),
			p.CreatedAt.Local().Format(time.DateTime))
	}
	return w.Flush()
}

func runAddProfile(ctx context.Context, c *apiclient.ClientWithResponses, fs *flag.FlagSet, args []string, out io.Writer) error {
	admin := fs.Bool("admin", false, "let the profile pair devices, manage profiles and scan the library")
	rest, err := parse(fs, args, 1)
	if err != nil {
		return err
	}
	role := apiclient.Member
	if *admin {
		role = apiclient.Admin
	}
	resp, err := c.CreateProfileWithResponse(ctx, apiclient.ProfileRequest{DisplayName: rest[0], Role: &role})
	if err != nil {
		return err
	}
	if resp.JSON201 == nil {
		return problemError(resp.HTTPResponse, resp.Body)
	}
	_, err = fmt.Fprintf(out, "Added %s (%s). Pair their app with: enzign-audio pair %q\n",
		printable(resp.JSON201.DisplayName), resp.JSON201.Role, printable(resp.JSON201.DisplayName))
	return err
}

func runRenameProfile(ctx context.Context, c *apiclient.ClientWithResponses, fs *flag.FlagSet, args []string, out io.Writer) error {
	rest, err := parse(fs, args, 2)
	if err != nil {
		return err
	}
	p, err := findProfile(ctx, c, rest[0])
	if err != nil {
		return err
	}
	resp, err := c.RenameProfileWithResponse(ctx, p.Id, apiclient.ProfileRename{DisplayName: rest[1]})
	if err != nil {
		return err
	}
	if resp.JSON200 == nil {
		return problemError(resp.HTTPResponse, resp.Body)
	}
	_, err = fmt.Fprintf(out, "Renamed to %s.\n", printable(resp.JSON200.DisplayName))
	return err
}

func runDeleteProfile(ctx context.Context, c *apiclient.ClientWithResponses, fs *flag.FlagSet, args []string, out io.Writer) error {
	yes := fs.Bool("yes", false, "confirm deleting the profile, its devices and its data")
	rest, err := parse(fs, args, 1)
	if err != nil {
		return err
	}
	p, err := findProfile(ctx, c, rest[0])
	if err != nil {
		return err
	}
	if !*yes {
		return fmt.Errorf("this deletes %s, signs out their devices and deletes their favorites, playlists and progress; "+
			"run again with -yes to confirm", printable(p.DisplayName))
	}
	resp, err := c.DeleteProfileWithResponse(ctx, p.Id)
	if err != nil {
		return err
	}
	if resp.StatusCode() != http.StatusNoContent {
		return problemError(resp.HTTPResponse, resp.Body)
	}
	_, err = fmt.Fprintf(out, "Deleted %s. Their devices were signed out.\n", printable(p.DisplayName))
	return err
}

func listProfiles(ctx context.Context, c *apiclient.ClientWithResponses) ([]apiclient.Profile, error) {
	resp, err := c.ListProfilesWithResponse(ctx)
	if err != nil {
		return nil, err
	}
	if resp.JSON200 == nil {
		return nil, problemError(resp.HTTPResponse, resp.Body)
	}
	return resp.JSON200.Items, nil
}

// findProfile matches a profile by ID, or by display name ignoring case.
func findProfile(ctx context.Context, c *apiclient.ClientWithResponses, ref string) (apiclient.Profile, error) {
	list, err := listProfiles(ctx, c)
	if err != nil {
		return apiclient.Profile{}, err
	}
	for _, p := range list {
		if p.Id == ref {
			return p, nil
		}
	}
	for _, p := range list {
		if strings.EqualFold(p.DisplayName, strings.TrimSpace(ref)) {
			return p, nil
		}
	}
	return apiclient.Profile{}, errors.New("no profile has that name or ID; list them with: enzign-audio profiles")
}
