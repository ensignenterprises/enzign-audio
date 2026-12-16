package main

import (
	"encoding/json"
	"strings"
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/apiclient"
)

func TestDuplicatePathEscapesTerminalControls(t *testing.T) {
	var out strings.Builder
	item := apiclient.DuplicateCandidate{Path: "safe\u202e.wav\u009b\n🎵"}
	if err := writeCandidate(&out, item); err != nil {
		t.Fatal(err)
	}
	if strings.ContainsAny(out.String(), "\u202e\u009b") || strings.Count(out.String(), "\n") != 1 {
		t.Fatal("unsafe output")
	}
	var got apiclient.DuplicateCandidate
	if err := json.Unmarshal([]byte(out.String()), &got); err != nil || got != item {
		t.Fatal("path did not round-trip")
	}
}
