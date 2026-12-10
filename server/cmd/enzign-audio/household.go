package main

import (
	"context"
	"encoding/json"
	"errors"
	"flag"
	"fmt"
	"io"
	"path/filepath"
	"strings"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/household"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

func runLocalHouseholdCommand(ctx context.Context, args []string, getenv func(string) string, stdout io.Writer) (retErr error) {
	dataDir := getenv("ENZIGN_AUDIO_DATA_DIR")
	if dataDir == "" {
		dataDir = config.Defaults().DataDir
	}
	fs := flag.NewFlagSet(args[0], flag.ContinueOnError)
	fs.SetOutput(io.Discard)
	fs.StringVar(&dataDir, "data-dir", dataDir, "directory for the database and server state")
	var name, profileID, deviceName, command, usage string
	switch args[0] {
	case "admin":
		command = "create"
		usage = "enzign-audio admin create --name NAME [--device-name NAME] [--data-dir DIR]"
		fs.StringVar(&name, "name", "", "profile display name")
		fs.StringVar(&deviceName, "device-name", "Local setup", "name of the initial administrator device")
	case "device":
		command = "issue"
		usage = "enzign-audio device issue --profile ID --name NAME [--data-dir DIR]"
		fs.StringVar(&name, "name", "", "device display name")
		fs.StringVar(&profileID, "profile", "", "ID of an existing profile")
	case "household":
		command = "list"
		usage = "enzign-audio household list [--data-dir DIR]"
	}
	if len(args) < 2 || args[1] != command {
		return errors.New("usage: " + usage)
	}
	if err := fs.Parse(args[2:]); errors.Is(err, flag.ErrHelp) {
		_, err := fmt.Fprintln(stdout, usage)
		return err
	} else if err != nil || fs.NArg() != 0 || strings.TrimSpace(dataDir) == "" ||
		(command != "list" && strings.TrimSpace(name) == "") ||
		(args[0] == "device" && strings.TrimSpace(profileID) == "") {
		return errors.New("usage: " + usage)
	}

	openDatabase := db.Open
	if command == "list" {
		openDatabase = db.OpenReadOnly
	}
	database, err := openDatabase(filepath.Join(dataDir, databaseFilename))
	if err != nil {
		return err
	}
	defer func() { retErr = errors.Join(retErr, database.Close()) }()
	svc := household.New(database)
	switch command {
	case "create":
		return svc.CreateFirstAdmin(ctx, name, deviceName, func(token string) error {
			return printCredential(stdout, token)
		})
	case "list":
		return listHousehold(ctx, svc, stdout)
	}
	return svc.IssueDevice(ctx, profileID, name, func(token string) error {
		return printCredential(stdout, token)
	})
}

func printCredential(stdout io.Writer, token string) error {
	line := token + "\n"
	if n, err := io.WriteString(stdout, line); err != nil || n != len(line) {
		return errors.New("the device credential could not be printed")
	}
	return nil
}

func listHousehold(ctx context.Context, svc *household.Service, stdout io.Writer) error {
	profiles, err := svc.ListProfiles(ctx)
	if err != nil {
		return err
	}
	devices, err := svc.ListDevices(ctx)
	if err != nil {
		return err
	}
	list := struct {
		Profiles []apigen.Profile `json:"profiles"`
		Devices  []apigen.Device  `json:"devices"`
	}{Profiles: profiles, Devices: devices}
	encoder := json.NewEncoder(stdout)
	encoder.SetIndent("", "  ")
	return encoder.Encode(list)
}
