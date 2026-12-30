package main

import (
	"encoding/json"
	"io"
	"net/http"
	"os"
	"strings"
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/app"
)

// The page works against the real API: a code, a key, a change, a backup.
func TestSetupPageReachesTheAPI(t *testing.T) {
	dataDir := t.TempDir()
	stop := serveAdmin(t, dataDir)
	out, err := admin(dataDir, "setup")
	if err != nil {
		t.Fatal(err)
	}
	origin, secret, ok := strings.Cut(out[strings.LastIndex(strings.TrimSpace(out), "\n")+1:], "/#")
	if !ok || !strings.HasPrefix(origin, "http://127.0.0.1:") {
		t.Fatalf("setup = %q", out)
	}
	secret = strings.TrimSpace(secret)
	send := func(method, path, body, key string) (int, []byte) {
		req, err := http.NewRequestWithContext(t.Context(), method, origin+path, strings.NewReader(body))
		if err != nil {
			t.Fatal(err)
		}
		req.Header.Set("Origin", origin)
		req.Header.Set("Content-Type", "application/json")
		if key != "" {
			req.Header.Set("Authorization", "Bearer "+key)
		}
		resp, err := http.DefaultClient.Do(req)
		if err != nil {
			t.Fatal(err)
		}
		defer func() { _ = resp.Body.Close() }()
		raw, err := io.ReadAll(resp.Body)
		if err != nil {
			t.Fatal(err)
		}
		return resp.StatusCode, raw
	}
	_, raw := send(http.MethodPost, "/session", `{"code":"`+secret+`"}`, "")
	var session struct{ Key string }
	if err := json.Unmarshal(raw, &session); err != nil {
		t.Fatal(err)
	}
	if status, _ := send(http.MethodPatch, app.APIBase+"/system/setup", `{"finished":true}`, session.Key); status != http.StatusOK {
		t.Fatalf("change: %d", status)
	}
	status, raw := send(http.MethodPost, app.APIBase+"/system/backups", "", session.Key)
	var backup apigen.ServerBackup
	if err := json.Unmarshal(raw, &backup); err != nil || status != http.StatusCreated {
		t.Fatalf("backup: %d %s", status, raw)
	}
	if info, err := os.Stat(backup.Path); err != nil || info.Size() == 0 {
		t.Fatalf("backup file: %v", err)
	}
	_, raw = send(http.MethodGet, app.APIBase+"/system/setup", "", session.Key)
	var state apigen.ServerSetup
	if err := json.Unmarshal(raw, &state); err != nil || state.Backup == nil || !state.Backup.CreatedAt.Equal(backup.CreatedAt) {
		t.Fatalf("latest backup = %+v", state.Backup)
	}
	stop()
	if resp, err := http.Get(origin); err == nil { //nolint:gosec // the test's own page
		_ = resp.Body.Close()
		t.Fatal("the page outlived the server")
	}
}
