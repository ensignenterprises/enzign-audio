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
		"ENZIGN_AUDIO_LISTEN":    "0.0.0.0:9000",
		"ENZIGN_AUDIO_DATA_DIR":  "/srv/env",
		"ENZIGN_AUDIO_LOG_LEVEL": "debug",
		"ENZIGN_AUDIO_FFPROBE":   "/srv/env/ffprobe",
		"ENZIGN_AUDIO_FFMPEG":    "/srv/env/ffmpeg",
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

func TestOwnerNamePrecedence(t *testing.T) {
	for _, tc := range []struct {
		name, envValue string
		args           []string
		want           string
	}{
		{name: "default", want: "Owner"},
		{name: "environment", envValue: "\tTest Owner\u3000", want: "Test Owner"},
		{name: "flag", envValue: "Test Owner", args: []string{"-owner-name", " Flag Owner "}, want: "Flag Owner"},
		{name: "flag overrides invalid environment", envValue: " ", args: []string{"-owner-name=Valid"}, want: "Valid"},
		{name: "64 Unicode characters", envValue: " " + strings.Repeat("猫", 64), want: strings.Repeat("猫", 64)},
	} {
		t.Run(tc.name, func(t *testing.T) {
			cfg, err := Load(tc.args, env(map[string]string{"ENZIGN_AUDIO_OWNER_NAME": tc.envValue}))
			if err != nil || cfg.OwnerName != tc.want {
				t.Fatalf("owner name = %q, %v, want %q", cfg.OwnerName, err, tc.want)
			}
		})
	}
}

func TestRejectInvalidOwnerName(t *testing.T) {
	for _, name := range []string{"", " \t", strings.Repeat("猫", 65), "test\x00name", "test\xff"} {
		_, err := Load([]string{"-owner-name", name}, env(nil))
		if err == nil || !strings.Contains(err.Error(), "owner name") {
			t.Errorf("owner name %q: %v, want validation error", name, err)
		}
		if strings.TrimSpace(name) != "" && err != nil && strings.Contains(err.Error(), name) {
			t.Errorf("validation error includes owner name %q: %v", name, err)
		}
	}
	if _, err := Load(nil, env(map[string]string{"ENZIGN_AUDIO_OWNER_NAME": "\u3000"})); err == nil {
		t.Error("whitespace owner name from the environment was accepted")
	}
}
