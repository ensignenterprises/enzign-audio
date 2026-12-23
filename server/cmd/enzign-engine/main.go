// Command enzign-engine is the on-device library for the desktop app
// (ADR 0020). The app starts it, reads one line of JSON with the loopback
// address, TLS pin and credential from its output, and ends it by closing its
// input, which also happens when the app exits or crashes.
package main

import (
	"encoding/json"
	"flag"
	"fmt"
	"io"
	"os"

	"github.com/ensignenterprises/enzign-audio/server/embedded"
)

type connection struct {
	Address    string `json:"address"`
	Pin        string `json:"pin"`
	Credential string `json:"credential"`
}

func main() {
	dataDir := flag.String("data-dir", "", "app-private folder for the library (absolute)")
	formats := flag.String("formats", "", "container:codec pairs the app plays, comma separated")
	flag.Parse()
	if err := run(*dataDir, *formats, os.Stdin, os.Stdout); err != nil {
		fmt.Fprintln(os.Stderr, "enzign-engine:", err)
		os.Exit(1)
	}
}

func run(dataDir, formats string, in io.Reader, out io.Writer) error {
	engine, err := embedded.Open(dataDir, formats)
	if err != nil {
		return err
	}
	if err := json.NewEncoder(out).Encode(connection{engine.Address(), engine.Pin(), engine.Credential()}); err != nil {
		_ = engine.Close()
		return err
	}
	_, _ = io.Copy(io.Discard, in)
	return engine.Close()
}
