package main

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"os"
	"time"

	"github.com/tailscale/tailcat"
	"tailscale.com/types/logger"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
)

func play(ctx context.Context, stateFile, wavFile, expected string) error {
	data, err := os.ReadFile(stateFile) //nolint:gosec // lab-generated state
	if err != nil {
		return err
	}
	var state deviceState
	if err := json.Unmarshal(data, &state); err != nil {
		return err
	}
	wav, err := os.ReadFile(wavFile) //nolint:gosec // lab-generated fixture
	if err != nil {
		return err
	}

	node := &tailcat.Client{Server: state.Address, Key: state.Key, Logf: logger.Discard}
	defer func() { _ = node.Close() }()
	client := tunnelHTTP(node)
	defer client.CloseIdleConnections()
	mediaURL, err := findTrack(ctx, client)
	if err != nil {
		return err
	}
	before, err := waitForPath(ctx, node, expected)
	if err != nil {
		return err
	}
	if err := checkAudio(ctx, client, mediaURL, "", wav, http.StatusOK, ""); err != nil {
		return fmt.Errorf("stream original: %w", err)
	}

	const seekSize = 4096
	offsets := []int{len(wav) / 4, len(wav) / 2, len(wav) * 9 / 10, len(wav) / 10}
	for _, off := range offsets {
		end := off + seekSize - 1
		rangeHeader := fmt.Sprintf("bytes=%d-%d", off, end)
		contentRange := fmt.Sprintf("bytes %d-%d/%d", off, end, len(wav))
		if err := checkAudio(ctx, client, mediaURL, rangeHeader, wav[off:end+1], http.StatusPartialContent, contentRange); err != nil {
			return fmt.Errorf("seek to byte %d: %w", off, err)
		}
	}
	after, err := waitForPath(ctx, node, expected)
	if err != nil {
		return err
	}
	fmt.Printf("DiscoPing %s before and %s after playback; streamed %d bytes and verified %d seeks\n",
		before, after, len(wav), len(offsets))
	return nil
}

func findTrack(ctx context.Context, client *http.Client) (string, error) {
	ctx, cancel := context.WithTimeout(ctx, 25*time.Second)
	defer cancel()
	tick := time.NewTicker(250 * time.Millisecond)
	defer tick.Stop()
	for {
		page, err := searchTrack(ctx, client)
		if err != nil {
			return "", err
		}
		if len(page.Items) == 1 && page.Items[0].Title == "Netlab" {
			return "http://server" + page.Items[0].MediaUrl, nil
		}
		select {
		case <-ctx.Done():
			return "", fmt.Errorf("waiting for the library scan: %w", ctx.Err())
		case <-tick.C:
		}
	}
}

func searchTrack(ctx context.Context, client *http.Client) (apigen.LibrarySearchPage, error) {
	var page apigen.LibrarySearchPage
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, apiBase+"/library/search?q=Netlab", nil)
	if err != nil {
		return page, err
	}
	resp, err := client.Do(req)
	if err != nil {
		return page, fmt.Errorf("search library: %w", err)
	}
	defer func() { _ = resp.Body.Close() }()
	if resp.StatusCode != http.StatusOK {
		return page, fmt.Errorf("search library: %s", resp.Status)
	}
	err = json.NewDecoder(resp.Body).Decode(&page)
	return page, err
}

func waitForPath(ctx context.Context, node *tailcat.Client, expected string) (string, error) {
	ctx, cancel := context.WithTimeout(ctx, 15*time.Second)
	defer cancel()
	tick := time.NewTicker(250 * time.Millisecond)
	defer tick.Stop()
	var last string
	for {
		pingCtx, endPing := context.WithTimeout(ctx, 2*time.Second)
		pong, err := node.DiscoPing(pingCtx)
		endPing()
		switch {
		case err != nil:
			last = err.Error()
		case pong.Endpoint != "":
			if expected == "relay" {
				return "", fmt.Errorf("UDP-blocked network returned a direct pong via %s", pong.Endpoint)
			}
			return "direct (" + pong.Endpoint + ")", nil
		case pong.DERPRegionID != 0:
			last = "relay (" + pong.DERPRegionID.String() + ")"
			if expected != "direct" {
				return last, nil
			}
		default:
			last = "pong with no endpoint or DERP region"
		}
		select {
		case <-ctx.Done():
			return "", fmt.Errorf("DiscoPing expected %s, last result: %s", expected, last)
		case <-tick.C:
		}
	}
}

func checkAudio(ctx context.Context, client *http.Client, mediaURL, byteRange string, want []byte, status int, contentRange string) error {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, mediaURL, nil)
	if err != nil {
		return err
	}
	if byteRange != "" {
		req.Header.Set("Range", byteRange)
	}
	resp, err := client.Do(req)
	if err != nil {
		return err
	}
	defer func() { _ = resp.Body.Close() }()
	if resp.StatusCode != status || resp.Header.Get("Content-Range") != contentRange {
		return fmt.Errorf("status = %s, Content-Range = %q", resp.Status, resp.Header.Get("Content-Range"))
	}
	got, err := io.ReadAll(io.LimitReader(resp.Body, int64(len(want))+1))
	if err != nil {
		return err
	}
	if !bytes.Equal(got, want) {
		return errors.New("audio bytes differ from the fixture")
	}
	return nil
}
