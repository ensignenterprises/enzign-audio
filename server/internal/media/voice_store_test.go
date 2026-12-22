package media

import (
	"bytes"
	"os"
	"path/filepath"
	"testing"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/voiceclean"
)

func TestVoiceStoreSurvivesRestart(t *testing.T) {
	dir := t.TempDir()
	store, err := openVoiceStore(dir, 1<<30)
	if err != nil {
		t.Fatal(err)
	}
	// The last section is shorter than the others.
	recording := &voiceRecording{key: "recording", voiceDetails: voiceDetails{Samples: voiceSection + 100, Recipe: voiceclean.Recipe{Level: 0.5}}}
	last := bytes.Repeat([]byte{1, 2}, 100)
	store.saveDetails(recording.key, recording.voiceDetails)
	store.save(recording, 1, last)
	leftover := filepath.Join(dir, recording.key, "crash.tmp")
	if err := os.WriteFile(leftover, last, 0o600); err != nil {
		t.Fatal(err)
	}
	used := store.used

	if store, err = openVoiceStore(dir, 1<<30); err != nil {
		t.Fatal(err)
	}
	if details, ok := store.details(recording.key); !ok || details.Samples != recording.Samples || details.Recipe.Level != 0.5 {
		t.Fatalf("details are %+v, %t", details, ok)
	}
	if audio, ok := store.load(recording, 1); !ok || !bytes.Equal(audio, last) {
		t.Fatal("a stored section was lost")
	}
	if store.has(recording, 0) {
		t.Fatal("a section that was never cleaned is there")
	}
	if store.used != used {
		t.Fatalf("restart counted %d bytes, want %d", store.used, used)
	}
	if _, err := os.Stat(leftover); !os.IsNotExist(err) {
		t.Fatal("an unfinished file was kept")
	}
	// A damaged section is cleaned again instead of being played.
	if err := os.Truncate(store.path(recording, 1), 10); err != nil {
		t.Fatal(err)
	}
	if _, ok := store.load(recording, 1); ok || store.has(recording, 1) {
		t.Fatal("a truncated section was accepted")
	}
}

func TestVoiceStoreDropsWhatWasPlayedLongestAgo(t *testing.T) {
	store, err := openVoiceStore(t.TempDir(), 10*voiceSectionBytes)
	if err != nil {
		t.Fatal(err)
	}
	recording := &voiceRecording{key: "recording", voiceDetails: voiceDetails{Samples: 100 * voiceSection}}
	audio := make([]byte, voiceSectionBytes)
	for section := range 10 {
		store.save(recording, section, audio)
		old := time.Now().Add(time.Duration(section-100) * time.Minute)
		if err := os.Chtimes(store.path(recording, section), old, old); err != nil {
			t.Fatal(err)
		}
	}
	if _, ok := store.load(recording, 0); !ok { // Playing it makes it recent.
		t.Fatal("section 0 is missing")
	}
	store.save(recording, 10, audio)
	if store.used > store.limit {
		t.Fatalf("store holds %d bytes, limit %d", store.used, store.limit)
	}
	for section, want := range map[int]bool{0: true, 1: false, 9: true, 10: true} {
		if got := store.has(recording, section); got != want {
			t.Errorf("section %d kept = %t, want %t", section, got, want)
		}
	}
}

func TestVoiceStoreWorksWithoutItsFolder(t *testing.T) {
	dir := filepath.Join(t.TempDir(), "voice")
	store, err := openVoiceStore(dir, 1<<30)
	if err != nil {
		t.Fatal(err)
	}
	if !store.writable() {
		t.Fatal("a new store takes nothing")
	}
	// A file in place of the folder fails every write, as a full disk does.
	if err := os.Remove(dir); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(dir, nil, 0o600); err != nil {
		t.Fatal(err)
	}
	recording := &voiceRecording{key: "recording", voiceDetails: voiceDetails{Samples: voiceSection}}
	store.saveDetails(recording.key, recording.voiceDetails)
	store.save(recording, 0, make([]byte, voiceSectionBytes))
	if details, ok := store.details(recording.key); !ok || details.Samples != voiceSection {
		t.Fatal("details that could not be written were lost")
	}
	if store.has(recording, 0) || store.writable() || store.used != 0 {
		t.Fatalf("a failed write looks like a stored one, %d bytes used", store.used)
	}
}
