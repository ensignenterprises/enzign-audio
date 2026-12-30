package filecache

import (
	"bytes"
	"os"
	"path/filepath"
	"runtime"
	"testing"
	"time"
)

func TestCacheSurvivesRestartsAndDropsTheOldest(t *testing.T) {
	dir := filepath.Join(t.TempDir(), "covers")
	cache, err := Open(dir, 100)
	if err != nil {
		t.Fatal(err)
	}
	for i, key := range []string{"a", "b", "c"} {
		cache.Put(key, bytes.Repeat([]byte(key), 30))
		when := time.Now().Add(time.Duration(i-10) * time.Hour)
		if err := os.Chtimes(filepath.Join(dir, key), when, when); err != nil {
			t.Fatal(err)
		}
	}
	// Reading makes the oldest file the newest.
	if data, ok := cache.Get("a"); !ok || len(data) != 30 {
		t.Fatalf("read %q", data)
	}
	if err := os.WriteFile(filepath.Join(dir, "cut.tmp"), []byte("half"), 0o600); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(dir, "empty"), nil, 0o600); err != nil {
		t.Fatal(err)
	}
	if _, ok := cache.Get("empty"); ok {
		t.Fatal("returned an empty file")
	}
	if cache, err = Open(dir, 100); err != nil {
		t.Fatal(err)
	}
	if _, err := os.Stat(filepath.Join(dir, "empty")); !os.IsNotExist(err) {
		t.Fatal("kept an empty file")
	}
	if _, err := os.Stat(filepath.Join(dir, "cut.tmp")); !os.IsNotExist(err) {
		t.Fatal("kept an unfinished file")
	}
	cache.Put("d", bytes.Repeat([]byte("d"), 30))
	for key, want := range map[string]bool{"a": true, "b": false, "c": true, "d": true} {
		if _, ok := cache.Get(key); ok != want {
			t.Fatalf("%s: got %v", key, ok)
		}
	}
	cache.Put("d", []byte("shorter"))
	if data, _ := cache.Get("d"); string(data) != "shorter" || cache.used != 67 {
		t.Fatalf("replaced with %q, %d bytes used", data, cache.used)
	}
	cache.Put("huge", make([]byte, 101))
	if _, ok := cache.Get("huge"); ok {
		t.Fatal("kept a file over the limit")
	}
}

func TestNoCache(t *testing.T) {
	var cache *Cache
	cache.Put("a", []byte("a"))
	if _, ok := cache.Get("a"); ok {
		t.Fatal("a nil cache returned a file")
	}
}

func TestAdoptsFinishedFiles(t *testing.T) {
	// A data folder can have any name.
	name := "[audio] *"
	if runtime.GOOS == "windows" {
		name = "[audio]" // which has no * in names
	}
	dir := filepath.Join(t.TempDir(), name)
	cache, err := Open(dir, 100)
	if err != nil {
		t.Fatal(err)
	}
	adopt := func(key string, size int) error {
		t.Helper()
		path, err := cache.Unfinished()
		if err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(path, make([]byte, size), 0o600); err != nil {
			t.Fatal(err)
		}
		return cache.Adopt(key, path)
	}
	for range 5 {
		if err := adopt("one-digest", 40); err != nil {
			t.Fatal(err)
		}
	}
	if err := adopt("two-digest", 40); err != nil || cache.used != 80 {
		t.Fatalf("%d bytes used: %v", cache.used, err)
	}
	if err := adopt("huge", 101); err == nil {
		t.Fatal("adopted a file over the limit")
	}
	for prefix, want := range map[string]string{"one-": "one-digest", "two": "two-digest", "three": ""} {
		if name, ok := cache.Find(prefix); name != want || ok != (want != "") {
			t.Fatalf("%s found %q", prefix, name)
		}
	}
	if cache.MakeRoom(101) || !cache.MakeRoom(20) || cache.used != 80 {
		t.Fatalf("%d bytes used after making room for 20", cache.used)
	}
	past := time.Now().Add(-time.Hour)
	if err := os.Chtimes(filepath.Join(dir, "two-digest"), past, past); err != nil {
		t.Fatal(err)
	}
	if _, ok := cache.Find("two-"); !cache.MakeRoom(60) || cache.used != 40 || !ok {
		t.Fatalf("%d bytes used after making room for 60", cache.used)
	}
	if _, ok := cache.Find("two-"); ok {
		t.Fatal("kept the file that was read longest ago")
	}
	file, ok := cache.OpenFile("one-digest")
	if !ok {
		t.Fatal("can't open an adopted file")
	}
	_ = file.Close()
}
