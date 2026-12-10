package config

import (
	"log/slog"
	"path/filepath"
	"reflect"
	"strings"
	"testing"
)

func env(m map[string]string) func(string) string {
	return func(k string) string { return m[k] }
}

func TestDefaults(t *testing.T) {
	c, err := Load(nil, env(nil))
	if err != nil {
		t.Fatal(err)
	}
	if !reflect.DeepEqual(c, Defaults()) {
		t.Fatalf("got %+v, want defaults %+v", c, Defaults())
	}
	if c.FFmpeg != "ffmpeg" {
		t.Errorf("default ffmpeg: got %q, want ffmpeg", c.FFmpeg)
	}
	if c.FFprobe != "ffprobe" {
		t.Errorf("default ffprobe: got %q, want ffprobe", c.FFprobe)
	}
}

func TestPrecedence(t *testing.T) {
	e := env(map[string]string{
		"ENZIGN_AUDIO_LISTEN":            "0.0.0.0:9000",
		"ENZIGN_AUDIO_INSECURE_LAN_HTTP": "1",
		"ENZIGN_AUDIO_DATA_DIR":          "/srv/env",
		"ENZIGN_AUDIO_LOG_LEVEL":         "debug",
		"ENZIGN_AUDIO_FFPROBE":           "/srv/env/ffprobe",
		"ENZIGN_AUDIO_FFMPEG":            "/srv/env/ffmpeg",
	})
	c, err := Load([]string{"-data-dir", "/srv/flag"}, e)
	if err != nil {
		t.Fatal(err)
	}
	if c.Listen != "0.0.0.0:9000" {
		t.Errorf("listen from env: got %q", c.Listen)
	}
	if c.DataDir != "/srv/flag" {
		t.Errorf("flag should beat env: got %q", c.DataDir)
	}
	if c.LogLevel != slog.LevelDebug {
		t.Errorf("log level: got %v", c.LogLevel)
	}
	if c.FFprobe != "/srv/env/ffprobe" {
		t.Errorf("ffprobe from env: got %q", c.FFprobe)
	}
	if c.FFmpeg != "/srv/env/ffmpeg" {
		t.Errorf("ffmpeg from env: got %q", c.FFmpeg)
	}
	c, err = Load([]string{"-ffprobe", "/srv/flag/ffprobe", "-ffmpeg", "/srv/flag/ffmpeg"}, e)
	if err != nil {
		t.Fatal(err)
	}
	if c.FFprobe != "/srv/flag/ffprobe" {
		t.Errorf("ffprobe flag should beat env: got %q", c.FFprobe)
	}
	if c.FFmpeg != "/srv/flag/ffmpeg" {
		t.Errorf("ffmpeg flag should beat env: got %q", c.FFmpeg)
	}
}

func TestPlaintextListenRequiresLoopbackOrOptIn(t *testing.T) {
	for _, addr := range []string{"127.0.0.1:8090", "127.255.0.1:8090", "[::1]:8090"} {
		cfg, err := Load([]string{"-listen", addr}, env(nil))
		if err != nil || !cfg.ListenOnLoopback() || cfg.InsecureLANHTTP {
			t.Errorf("loopback listener %q was not allowed by default: %v", addr, err)
		}
	}
	for _, addr := range []string{":8090", "0.0.0.0:8090", "[::]:8090", "192.0.2.1:8090", "[2001:db8::1]:8090"} {
		args := []string{"-listen", addr}
		if _, err := Load(args, env(nil)); err == nil || !strings.Contains(err.Error(), "-insecure-lan-http") {
			t.Errorf("non-loopback listener %q was not rejected with opt-in instructions: %v", addr, err)
		}
		cfg, err := Load(append(args, "-insecure-lan-http"), env(nil))
		if err != nil || cfg.ListenOnLoopback() || !cfg.InsecureLANHTTP {
			t.Errorf("explicitly opted-in listener %q was not allowed: %v", addr, err)
		}
		optIn := env(map[string]string{"ENZIGN_AUDIO_INSECURE_LAN_HTTP": "1", "ENZIGN_AUDIO_LISTEN": addr})
		if _, err := Load([]string{"-insecure-lan-http=false"}, optIn); err == nil {
			t.Errorf("listener %q was allowed despite explicit opt-out", addr)
		}
	}
}

func TestInvalid(t *testing.T) {
	cases := map[string][]string{
		"bad listen":     {"-listen", "nonsense"},
		"hostname":       {"-listen", "nas.example:8090"},
		"named port":     {"-listen", "127.0.0.1:http"},
		"bad log level":  {"-log-level", "loud"},
		"empty data dir": {"-data-dir", " "},
		"extra args":     {"stray"},
		"empty ffprobe":  {"-ffprobe", ""},
		"empty ffmpeg":   {"-ffmpeg", ""},
		"unknown flag":   {"-nope"},
		"bad root kind":  {"-library", "video=Example"},
		"empty root":     {"-library", "spoken="},
		"duplicate root": {"-library", "music=Example", "-library", "spoken=./Example"},
	}
	for name, args := range cases {
		if _, err := Load(args, env(nil)); err == nil {
			t.Errorf("%s: expected an error", name)
		}
	}
}

func TestLibraryRootsPrecedence(t *testing.T) {
	e := env(map[string]string{"ENZIGN_AUDIO_LIBRARY": "music=Test Music\r\n\nspoken=Test Books"})
	for _, tc := range []struct {
		args []string
		want []LibraryRoot
	}{
		{nil, []LibraryRoot{{Kind: Music, Path: "Test Music"}, {Kind: Spoken, Path: "Test Books"}}},
		{[]string{"-library", "spoken=Example=A", "-library=music=Example B"}, []LibraryRoot{
			{Kind: Spoken, Path: "Example=A"}, {Kind: Music, Path: "Example B"},
		}},
	} {
		for i := range tc.want {
			var err error
			tc.want[i].Path, err = filepath.Abs(tc.want[i].Path)
			if err != nil {
				t.Fatal(err)
			}
		}
		got, err := Load(tc.args, e)
		if err != nil || !reflect.DeepEqual(got.LibraryRoots, tc.want) {
			t.Fatalf("Load(%v) = %+v, %v, want roots %+v", tc.args, got, err, tc.want)
		}
	}
}

func TestLibraryWorkerLimit(t *testing.T) {
	e := env(map[string]string{"ENZIGN_AUDIO_LIBRARY_WORKERS": "4"})
	for _, tc := range []struct {
		args []string
		want int
	}{
		{nil, 4},
		{[]string{"-library-workers", "1"}, 1},
	} {
		got, err := Load(tc.args, e)
		if err != nil || got.LibraryWorkers != tc.want {
			t.Fatalf("Load(%v): workers = %d, %v; want %d", tc.args, got.LibraryWorkers, err, tc.want)
		}
	}
	for _, value := range []string{"0", "9", "many"} {
		if _, err := Load([]string{"-library-workers", value}, e); err == nil {
			t.Errorf("worker count %q was accepted", value)
		}
	}
}
