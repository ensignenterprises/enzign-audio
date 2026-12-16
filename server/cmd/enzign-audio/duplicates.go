package main

import (
	"context"
	"encoding/json"
	"errors"
	"flag"
	"fmt"
	"io"
	"strings"
	"unicode"

	"github.com/ensignenterprises/enzign-audio/server/internal/apiclient"
)

// JSON Lines keeps control characters in paths escaped and allows streaming
// results into a private file without holding the entire report in memory.
func runDuplicates(ctx context.Context, c *apiclient.ClientWithResponses, fs *flag.FlagSet, args []string, out io.Writer) error {
	if _, err := parse(fs, args, 0); err != nil {
		return err
	}
	limit, offset := 100, 0
	for {
		resp, err := c.ListDuplicateCandidatesWithResponse(ctx, &apiclient.ListDuplicateCandidatesParams{Limit: &limit, Offset: &offset})
		if err != nil {
			return err
		}
		if resp.JSON200 == nil {
			return problemError(resp.HTTPResponse, resp.Body)
		}
		for _, item := range resp.JSON200.Items {
			if err := writeCandidate(out, item); err != nil {
				return err
			}
		}
		next := resp.JSON200.NextOffset
		if next == nil {
			return nil
		}
		if *next <= offset {
			return errors.New("duplicate report did not advance")
		}
		offset = *next
	}
}

// Preserve the path on JSON decode without letting a filename change the
// reading direction of the surrounding terminal output.
func writeCandidate(out io.Writer, item apiclient.DuplicateCandidate) error {
	data, err := json.Marshal(item)
	if err != nil {
		return err
	}
	var line strings.Builder
	for _, r := range string(data) {
		if unicode.Is(unicode.Bidi_Control, r) || unicode.IsControl(r) {
			fmt.Fprintf(&line, `\u%04x`, r)
		} else {
			line.WriteRune(r)
		}
	}
	line.WriteByte('\n')
	_, err = io.WriteString(out, line.String())
	return err
}
