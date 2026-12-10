package main

import (
	"bytes"
	"encoding/json"
	"errors"
	"net"
	"path/filepath"
	"strings"
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/household"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

func TestLocalAdminSetupAndDeviceIssue(t *testing.T) {
	dir := t.TempDir()
	env := func(key string) string {
		if key == "ENZIGN_AUDIO_DATA_DIR" {
			return dir
		}
		return ""
	}
	listen := func(string, string) (net.Listener, error) {
		t.Fatal("local command tried to listen")
		return nil, nil
	}
	args := []string{"admin", "create", "--name", "Fixture Admin", "--device-name", "Fixture Terminal"}
	var output bytes.Buffer
	if err := runCommand(args, env, listen, &output); err != nil {
		t.Fatal(err)
	}
	adminToken := strings.TrimSpace(output.String())
	output.Reset()
	if err := runCommand(args, env, listen, &output); err == nil || output.Len() != 0 {
		t.Fatal("second bootstrap succeeded or printed a credential")
	}

	dataPath := filepath.Join(dir, databaseFilename)
	database, err := db.Open(dataPath)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = database.Close() })
	profile, err := household.New(database).Authenticate(t.Context(), adminToken)
	if err != nil || profile.DisplayName != "Fixture Admin" || profile.Role != apigen.Admin {
		t.Fatalf("bootstrapped profile = %+v, %v", profile.Profile, err)
	}
	deviceArgs := []string{"device", "issue", "--profile", profile.Id, "--name", "Replacement", "--data-dir", dir}
	if err := runCommand(deviceArgs, func(string) string { return "overridden" }, listen, &output); err == nil ||
		!strings.Contains(err.Error(), "already open") || output.Len() != 0 {
		t.Fatalf("device command with database open: %v", err)
	}
	if err := database.Close(); err != nil {
		t.Fatal(err)
	}
	if err := runCommand(deviceArgs, func(string) string { return "overridden" }, listen, &output); err != nil {
		t.Fatal(err)
	}
	replacement := strings.TrimSpace(output.String())
	if replacement == "" || replacement == adminToken {
		t.Fatal("local issuance did not generate a distinct device credential")
	}
	reopened, err := db.Open(dataPath)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = reopened.Close() })
	if p, err := household.New(reopened).Authenticate(t.Context(), replacement); err != nil || p.Profile != profile.Profile {
		t.Fatalf("replacement device profile = %+v, %v", p.Profile, err)
	}
}

func TestLocalAdminSetupRollsBackOnOutputFailure(t *testing.T) {
	dir := t.TempDir()
	env := func(string) string { return dir }
	args := []string{"admin", "create", "--name", "Fixture Admin"}

	if err := runCommand(args, env, nil, failedOutput{}); err == nil {
		t.Fatal("setup succeeded with closed output")
	}
	var output bytes.Buffer
	if err := runCommand(args, env, nil, &output); err != nil {
		t.Fatalf("retry setup after output failure: %v", err)
	}
	token := strings.TrimSpace(output.String())
	output.Reset()
	if err := runCommand([]string{"household", "list"}, env, nil, &output); err != nil {
		t.Fatal(err)
	}
	var household struct {
		Profiles []apigen.Profile `json:"profiles"`
		Devices  []apigen.Device  `json:"devices"`
	}
	if err := json.Unmarshal(output.Bytes(), &household); err != nil {
		t.Fatal("could not read recovery listing")
	}
	if token == "" || strings.Contains(output.String(), token) || len(household.Profiles) != 1 || len(household.Devices) != 1 {
		t.Fatal("recovery listing must contain exactly one profile and one device, without credentials")
	}
	profile, device := household.Profiles[0], household.Devices[0]
	if profile.Id == "" || profile.DisplayName != "Fixture Admin" || profile.Role != apigen.Admin ||
		device.Id == "" || device.ProfileId != profile.Id || device.Name != "Local setup" {
		t.Fatal("recovery listing is missing administrator or device details")
	}
	output.Reset()
	if err := runCommand([]string{"device", "issue", "--profile", profile.Id, "--name", "Recovery"}, env, nil, &output); err != nil {
		t.Fatalf("issue recovery device using listed profile ID: %v", err)
	}
}

type failedOutput struct{}

func (failedOutput) Write([]byte) (int, error) { return 0, errors.New("output closed") }
