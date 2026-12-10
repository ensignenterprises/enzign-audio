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
	"strconv"
	"strings"
)

// Config is the server's runtime configuration.
type Config struct {
	// Listen is the HTTP listen address, host:port.
	Listen string
	// InsecureLANHTTP permits plaintext HTTP on a non-loopback address.
	InsecureLANHTTP bool
	// DataDir holds the database and other server state.
	DataDir string
	// LogLevel is the minimum level logged.
	LogLevel slog.Level
	// FFprobe is the executable name or path used to inspect audio files.
	FFprobe string
	// FFmpeg is the executable name or path used to transcode audio.
	FFmpeg string
	// LibraryRoots are the local folders indexed by the library scanner.
	LibraryRoots []LibraryRoot
	// LibraryWorkers is the maximum number of concurrent FFprobe invocations.
	LibraryWorkers int
}

// DefaultLibraryWorkers is the normal limit on concurrent library probes.
const DefaultLibraryWorkers = 2

// Defaults returns the configuration used when nothing is set.
func Defaults() Config {
	return Config{
		Listen:         "127.0.0.1:8090",
		DataDir:        "data",
		LogLevel:       slog.LevelInfo,
		FFprobe:        "ffprobe",
		FFmpeg:         "ffmpeg",
		LibraryWorkers: DefaultLibraryWorkers,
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
	if v := getenv(envPrefix + "INSECURE_LAN_HTTP"); v != "" {
		enabled, err := strconv.ParseBool(v)
		if err != nil {
			return Config{}, errors.New("config: ENZIGN_AUDIO_INSECURE_LAN_HTTP must be a boolean")
		}
		c.InsecureLANHTTP = enabled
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
	if v := getenv(envPrefix + "FFMPEG"); v != "" {
		c.FFmpeg = v
	}
	if v := getenv(envPrefix + "LIBRARY_WORKERS"); v != "" {
		n, err := strconv.Atoi(v)
		if err != nil {
			return Config{}, errors.New("config: library workers must be an integer")
		}
		c.LibraryWorkers = n
	}

	fs := flag.NewFlagSet("enzign-audio", flag.ContinueOnError)
	fs.SetOutput(io.Discard)
	fs.StringVar(&c.Listen, "listen", c.Listen, "HTTP listen address (IP:port)")
	fs.BoolVar(&c.InsecureLANHTTP, "insecure-lan-http", c.InsecureLANHTTP, "allow unencrypted HTTP on a non-loopback address")
	fs.StringVar(&c.DataDir, "data-dir", c.DataDir, "directory for the database and server state")
	fs.StringVar(&level, "log-level", level, "debug, info, warn or error")
	fs.StringVar(&c.FFprobe, "ffprobe", c.FFprobe, "FFprobe executable name or path")
	fs.StringVar(&c.FFmpeg, "ffmpeg", c.FFmpeg, "FFmpeg executable name or path")
	fs.IntVar(&c.LibraryWorkers, "library-workers", c.LibraryWorkers, "maximum concurrent FFprobe calls (1–8)")
	var roots []string
	fs.Func("library", "library root as music=PATH or spoken=PATH (repeatable)", func(value string) error {
		roots = append(roots, value)
		return nil
	})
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
	if len(roots) == 0 {
		for line := range strings.SplitSeq(getenv(envPrefix+"LIBRARY"), "\n") {
			if strings.TrimSpace(line) != "" {
				roots = append(roots, strings.TrimSuffix(line, "\r"))
			}
		}
	}
	var err error
	if c.LibraryRoots, err = parseLibraryRoots(roots); err != nil {
		return Config{}, err
	}
	c.DataDir = filepath.Clean(c.DataDir)
	return c, nil
}

func (c Config) validate() error {
	host, port, err := net.SplitHostPort(c.Listen)
	if err != nil {
		return fmt.Errorf("config: listen address %q: %w", c.Listen, err)
	}
	// Only IP literals: binding to a hostname would need a DNS lookup, which
	// can leave the machine (AGENTS.md privacy rule).
	ip := net.ParseIP(host)
	if host != "" && ip == nil {
		return fmt.Errorf("config: listen address %q: host must be an IP address, such as 127.0.0.1 or 0.0.0.0", c.Listen)
	}
	if n, err := strconv.ParseUint(port, 10, 16); err != nil || (n == 0 && port != "0") {
		return fmt.Errorf("config: listen address %q: port must be a number", c.Listen)
	}
	if !c.InsecureLANHTTP && !ip.IsLoopback() {
		return errors.New("config: non-loopback HTTP requires -insecure-lan-http or ENZIGN_AUDIO_INSECURE_LAN_HTTP=1")
	}
	if strings.TrimSpace(c.DataDir) == "" {
		return errors.New("config: data dir must not be empty")
	}
	if strings.TrimSpace(c.FFprobe) == "" {
		return errors.New("config: ffprobe must not be empty")
	}
	if strings.TrimSpace(c.FFmpeg) == "" {
		return errors.New("config: ffmpeg must not be empty")
	}
	if c.LibraryWorkers < 1 || c.LibraryWorkers > 8 {
		return errors.New("config: library workers must be between 1 and 8")
	}
	return nil
}

// ListenOnLoopback reports whether the configured listener is local only.
func (c Config) ListenOnLoopback() bool {
	host, _, _ := net.SplitHostPort(c.Listen)
	return net.ParseIP(host).IsLoopback()
}
