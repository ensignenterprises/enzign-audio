package main

import (
	"encoding/json"
	"io"
	"strings"
	"testing"
	"time"
)

func TestEngineEndsWithItsApp(t *testing.T) {
	in, app := io.Pipe()
	out, printed := io.Pipe()
	done := make(chan error, 1)
	go func() { done <- run(t.TempDir(), "mp3:mp3", in, printed) }()

	var got connection
	if err := json.NewDecoder(out).Decode(&got); err != nil {
		t.Fatal(err)
	}
	if !strings.HasPrefix(got.Address, "https://127.0.0.1:") || got.Pin == "" || got.Credential == "" {
		t.Fatalf("connection got %+v", got)
	}
	_ = app.Close()
	select {
	case err := <-done:
		if err != nil {
			t.Fatal(err)
		}
	case <-time.After(10 * time.Second):
		t.Fatal("the engine outlived its app")
	}
}

func TestEngineNeedsAnAbsoluteFolder(t *testing.T) {
	if err := run("relative", "", strings.NewReader(""), io.Discard); err == nil {
		t.Fatal("a relative folder was accepted")
	}
}
