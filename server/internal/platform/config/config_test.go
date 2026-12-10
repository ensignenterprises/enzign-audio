package config

import (
	"log/slog"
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
	if c != Defaults() {
		t.Fatalf("got %+v, want defaults %+v", c, Defaults())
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
	c, err = Load([]string{"-ffprobe", "/srv/flag/ffprobe"}, e)
	if err != nil {
		t.Fatal(err)
	}
	if c.FFprobe != "/srv/flag/ffprobe" {
		t.Errorf("ffprobe flag should beat env: got %q", c.FFprobe)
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
		"unknown flag":   {"-nope"},
	}
	for name, args := range cases {
		if _, err := Load(args, env(nil)); err == nil {
			t.Errorf("%s: expected an error", name)
		}
	}
}
