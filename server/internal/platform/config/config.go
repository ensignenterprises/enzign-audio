// Package config loads the server's typed configuration.
//
// Precedence, lowest to highest: defaults, ENZIGN_AUDIO_* environment
// variables, command-line flags (ADR 0003). A config file comes later.
package config

import (
	"errors"
	"flag"
	"fmt"
	"io"
	"log/slog"
	"net"
	"path/filepath"
	"strings"
)

// Config is the server's runtime configuration.
type Config struct {
	// Listen is the HTTP listen address, host:port.
	Listen string
	// DataDir holds the database and other server state.
	DataDir string
	// LogLevel is the minimum level logged.
	LogLevel slog.Level
	// FFprobe is the executable name or path used to inspect audio files.
	FFprobe string
}

// Defaults returns the configuration used when nothing is set.
func Defaults() Config {
	return Config{
		Listen:   "127.0.0.1:8090",
		DataDir:  "data",
		LogLevel: slog.LevelInfo,
		FFprobe:  "ffprobe",
	}
}

const envPrefix = "ENZIGN_AUDIO_"

// Load builds a Config from defaults, the environment (via getenv) and
// command-line args (without the program name).
func Load(args []string, getenv func(string) string) (Config, error) {
	c := Defaults()
	level := c.LogLevel.String()

	if v := getenv(envPrefix + "LISTEN"); v != "" {
		c.Listen = v
	}
	if v := getenv(envPrefix + "DATA_DIR"); v != "" {
		c.DataDir = v
	}
	if v := getenv(envPrefix + "LOG_LEVEL"); v != "" {
		level = v
	}
	if v := getenv(envPrefix + "FFPROBE"); v != "" {
		c.FFprobe = v
	}

	fs := flag.NewFlagSet("enzign-audio", flag.ContinueOnError)
	fs.SetOutput(io.Discard)
	fs.StringVar(&c.Listen, "listen", c.Listen, "HTTP listen address (host:port)")
	fs.StringVar(&c.DataDir, "data-dir", c.DataDir, "directory for the database and server state")
	fs.StringVar(&level, "log-level", level, "debug, info, warn or error")
	fs.StringVar(&c.FFprobe, "ffprobe", c.FFprobe, "FFprobe executable name or path")
	if err := fs.Parse(args); err != nil {
		return Config{}, fmt.Errorf("config: %w", err)
	}
	if fs.NArg() > 0 {
		return Config{}, fmt.Errorf("config: unexpected arguments %q", fs.Args())
	}

	if err := c.LogLevel.UnmarshalText([]byte(strings.ToUpper(level))); err != nil {
		return Config{}, fmt.Errorf("config: log level %q: %w", level, err)
	}
	if err := c.validate(); err != nil {
		return Config{}, err
	}
	c.DataDir = filepath.Clean(c.DataDir)
	return c, nil
}

func (c Config) validate() error {
	if _, _, err := net.SplitHostPort(c.Listen); err != nil {
		return fmt.Errorf("config: listen address %q: %w", c.Listen, err)
	}
	if strings.TrimSpace(c.DataDir) == "" {
		return errors.New("config: data dir must not be empty")
	}
	if strings.TrimSpace(c.FFprobe) == "" {
		return errors.New("config: ffprobe must not be empty")
	}
	return nil
}
