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
	"net/netip"
	"path/filepath"
	"strconv"
	"strings"
	"time"
)

// Config is the server's runtime configuration.
type Config struct {
	// Listen is the HTTPS listen address, host:port.
	Listen string
	// LANAdvertise overrides the IP used in home-network pairing links.
	LANAdvertise netip.Addr
	// LANAuto finds that IP on the computer and follows it when it changes.
	LANAuto bool
	// DataDir holds the database and other server state.
	DataDir string
	// EbookDir is an optional flat folder shared with paired readers.
	EbookDir string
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
	// ScanInterval is the idle time between automatic library scans. Zero disables them.
	ScanInterval      time.Duration
	TranscodeCacheMiB int
	// HighQualityCacheMiB bounds the AAC copies of lossless tracks. Zero makes none.
	HighQualityCacheMiB int
	// VoiceDenoiser and VoiceModel are the program and model that clean
	// speech recordings. Without both, voice cleanup is off.
	VoiceDenoiser, VoiceModel string
	// VoiceCacheMiB limits the cleaned audio kept in DataDir. Zero turns
	// voice cleanup off.
	VoiceCacheMiB int
	// OwnerName is the display name used when creating the first profile.
	OwnerName string
	// Remote allows tailcat pairing and away-from-home access (ADR 0006).
	Remote bool
	// Relay overrides the public DERP/STUN region when Host is set.
	Relay Relay
	// MemberUploads lets member profiles upload files, not only admins.
	MemberUploads bool
	// Updater is the socket of the program that installs new versions (ADR
	// 0027). Nothing listening there means the server has no updater.
	Updater string
	// StopWithStdin ends the server when its standard input closes, which is
	// how the Windows tray program stops it, also by crashing.
	StopWithStdin bool
	// Fixed says which settings a flag or variable set. The setup page can't
	// change those (ADR 0030).
	Fixed Fixed
}

// Fixed marks settings that come from a flag or an environment variable.
type Fixed struct {
	Remote, Relay, MemberUploads, EbookDir bool
}

// DefaultLibraryWorkers is the normal limit on concurrent library probes.
const DefaultLibraryWorkers = 2

// Defaults returns the configuration used when nothing is set.
func Defaults() Config {
	return Config{
		Listen:              "127.0.0.1:8090",
		DataDir:             "data",
		LogLevel:            slog.LevelInfo,
		FFprobe:             "ffprobe",
		FFmpeg:              "ffmpeg",
		LibraryWorkers:      DefaultLibraryWorkers,
		ScanInterval:        6 * time.Hour,
		OwnerName:           "Owner",
		Remote:              true,
		TranscodeCacheMiB:   512,
		HighQualityCacheMiB: 2048,
		VoiceCacheMiB:       4096,
	}
}

const envPrefix = "ENZIGN_AUDIO_"

// Load builds a Config from defaults, the environment (via getenv) and
// command-line args (without the program name).
func Load(args []string, getenv func(string) string) (Config, error) {
	c := Defaults()
	level := c.LogLevel.String()
	advertise := getenv(envPrefix + "LAN_ADVERTISE")
	relayHost := getenv(envPrefix + "DERP_HOST")
	derpPort := getenv(envPrefix + "DERP_PORT")
	stunPort := getenv(envPrefix + "STUN_PORT")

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
	if v := getenv(envPrefix + "FFMPEG"); v != "" {
		c.FFmpeg = v
	}
	if v := getenv(envPrefix + "OWNER_NAME"); v != "" {
		c.OwnerName = v
	}
	if v := getenv(envPrefix + "REMOTE"); v != "" {
		on, err := strconv.ParseBool(v)
		if err != nil {
			return Config{}, errors.New("config: remote must be true or false")
		}
		c.Remote, c.Fixed.Remote = on, true
	}
	if v := getenv(envPrefix + "MEMBER_UPLOADS"); v != "" {
		on, err := strconv.ParseBool(v)
		if err != nil {
			return Config{}, errors.New("config: member uploads must be true or false")
		}
		c.MemberUploads, c.Fixed.MemberUploads = on, true
	}
	if v := getenv(envPrefix + "LIBRARY_WORKERS"); v != "" {
		n, err := strconv.Atoi(v)
		if err != nil {
			return Config{}, errors.New("config: library workers must be an integer")
		}
		c.LibraryWorkers = n
	}

	if v := getenv(envPrefix + "SCAN_INTERVAL"); v != "" {
		interval, err := time.ParseDuration(v)
		if err != nil {
			return Config{}, errors.New("config: scan interval must be a duration such as 6h")
		}
		c.ScanInterval = interval
	}
	if v := getenv(envPrefix + "TRANSCODE_CACHE_MIB"); v != "" {
		n, err := strconv.Atoi(v)
		if err != nil {
			return Config{}, errors.New("config: transcode cache must be an integer in MiB")
		}
		c.TranscodeCacheMiB = n
	}
	if v := getenv(envPrefix + "HIGH_QUALITY_CACHE_MIB"); v != "" {
		n, err := strconv.Atoi(v)
		if err != nil {
			return Config{}, errors.New("config: high-quality cache must be an integer in MiB")
		}
		c.HighQualityCacheMiB = n
	}
	c.VoiceDenoiser = getenv(envPrefix + "VOICE_DENOISER")
	c.VoiceModel = getenv(envPrefix + "VOICE_MODEL")
	if v := getenv(envPrefix + "VOICE_CACHE_MIB"); v != "" {
		n, err := strconv.Atoi(v)
		if err != nil {
			return Config{}, errors.New("config: voice cache must be an integer in MiB")
		}
		c.VoiceCacheMiB = n
	}
	c.EbookDir = getenv(envPrefix + "EBOOK_DIR")
	c.Updater = getenv(envPrefix + "UPDATER")
	fs := flag.NewFlagSet("enzign-audio", flag.ContinueOnError)
	fs.SetOutput(io.Discard)
	fs.StringVar(&c.Listen, "listen", c.Listen, "HTTPS listen address (IP:port)")
	fs.StringVar(&advertise, "lan-advertise", advertise, "IP to advertise for LAN pairing, or auto to find it (required for wildcard binds)")
	fs.StringVar(&c.EbookDir, "ebook-dir", c.EbookDir, "shared folder of TXT, EPUB and PDF files (disabled by default)")
	fs.StringVar(&c.DataDir, "data-dir", c.DataDir, "directory for the database and server state")
	fs.StringVar(&level, "log-level", level, "debug, info, warn or error")
	fs.StringVar(&c.FFprobe, "ffprobe", c.FFprobe, "FFprobe executable name or path")
	fs.StringVar(&c.FFmpeg, "ffmpeg", c.FFmpeg, "FFmpeg executable name or path")
	fs.StringVar(&c.OwnerName, "owner-name", c.OwnerName, "display name for the first admin profile")
	fs.BoolVar(&c.Remote, "remote", c.Remote, "allow tailcat pairing and away-from-home access")
	fs.BoolVar(&c.MemberUploads, "member-uploads", c.MemberUploads, "let member profiles upload files, not only admins")
	fs.BoolVar(&c.StopWithStdin, "stop-with-stdin", c.StopWithStdin, "stop when standard input closes, for a program that runs the server")
	relayFlag(fs, &relayHost, "derp-host", "custom DERP and STUN DNS name")
	relayFlag(fs, &derpPort, "derp-port", "custom DERP TLS port (default 443)")
	relayFlag(fs, &stunPort, "stun-port", "custom STUN UDP port (default 3478)")
	fs.IntVar(&c.TranscodeCacheMiB, "transcode-cache-mib", c.TranscodeCacheMiB, "temporary AAC cache in MiB (0 disables, maximum 65536)")
	fs.IntVar(&c.HighQualityCacheMiB, "high-quality-cache-mib", c.HighQualityCacheMiB, "AAC copies of lossless tracks for apps that save data, in MiB (0 makes none, maximum 1048576)")
	fs.StringVar(&c.VoiceDenoiser, "voice-denoiser", c.VoiceDenoiser, "voice-denoise program for cleaning speech recordings (disabled by default)")
	fs.StringVar(&c.VoiceModel, "voice-model", c.VoiceModel, "DPDFNet model file for voice-denoise")
	fs.IntVar(&c.VoiceCacheMiB, "voice-cache-mib", c.VoiceCacheMiB, "cleaned speech kept on disk in MiB (0 disables cleaning, maximum 1048576)")
	fs.IntVar(&c.LibraryWorkers, "library-workers", c.LibraryWorkers, "maximum concurrent FFprobe calls (1–8)")
	fs.DurationVar(&c.ScanInterval, "scan-interval", c.ScanInterval, "time between library scans (at least 1m, 0 to disable)")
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
	if err := c.validate(advertise); err != nil {
		return Config{}, err
	}
	if len(roots) == 0 {
		for line := range strings.SplitSeq(getenv(envPrefix+"LIBRARY"), "\n") {
			if strings.TrimSpace(line) != "" {
				roots = append(roots, strings.TrimSuffix(line, "\r"))
			}
		}
	}
	fs.Visit(func(f *flag.Flag) {
		c.Fixed.Remote = c.Fixed.Remote || f.Name == "remote"
		c.Fixed.MemberUploads = c.Fixed.MemberUploads || f.Name == "member-uploads"
		c.Fixed.EbookDir = c.Fixed.EbookDir || f.Name == "ebook-dir"
	})
	c.Fixed.EbookDir = c.Fixed.EbookDir || c.EbookDir != ""
	var err error
	if c.Relay, err = parseRelay(relayHost, derpPort, stunPort); err != nil {
		return Config{}, err
	}
	c.Fixed.Relay = c.Relay.Host != ""
	if c.LibraryRoots, err = parseLibraryRoots(roots); err != nil {
		return Config{}, err
	}
	c.DataDir = filepath.Clean(c.DataDir)
	return c, nil
}

// LANAddress combines the advertised IP with the actual listening port.
func (c Config) LANAddress(bound netip.AddrPort) netip.AddrPort {
	ip := c.LANAdvertise
	if !ip.IsValid() {
		ip = bound.Addr().Unmap()
	}
	return netip.AddrPortFrom(ip, bound.Port())
}

func (c *Config) setLANAdvertise(bind netip.Addr, value string) error {
	if value == "" {
		if !bind.IsValid() || bind.IsUnspecified() {
			return errors.New("config: wildcard listen address requires -lan-advertise with a LAN IP")
		}
		if !usableLANIP(bind) {
			return errors.New("config: listen address requires a usable IP for LAN pairing")
		}
		return nil
	}
	if value == "auto" {
		if bind.IsValid() && !bind.IsUnspecified() {
			return errors.New("config: lan-advertise auto needs a wildcard listen address, such as 0.0.0.0:4533")
		}
		c.LANAuto = true
		return nil
	}
	ip, err := netip.ParseAddr(value)
	ip = ip.Unmap()
	if err != nil || !usableLANIP(ip) {
		return errors.New("config: lan-advertise must be auto or a unicast IP without a zone")
	}
	c.LANAdvertise = ip
	return nil
}

func usableLANIP(ip netip.Addr) bool {
	return ip.Zone() == "" && (ip.IsGlobalUnicast() || ip.IsLoopback())
}

func (c *Config) validate(advertise string) error {
	host, port, err := net.SplitHostPort(c.Listen)
	if err != nil {
		return fmt.Errorf("config: listen address %q: %w", c.Listen, err)
	}
	// Only IP literals: binding to a hostname would need a DNS lookup, which
	// can leave the machine (AGENTS.md privacy rule).
	bind, err := netip.ParseAddr(host)
	if host != "" && (err != nil || bind.Zone() != "") {
		return fmt.Errorf("config: listen address %q: host must be an IP address, such as 127.0.0.1 or 0.0.0.0", c.Listen)
	}
	if n, err := strconv.ParseUint(port, 10, 16); err != nil || (n == 0 && port != "0") {
		return fmt.Errorf("config: listen address %q: port must be a number", c.Listen)
	}
	if err := c.setLANAdvertise(bind.Unmap(), advertise); err != nil {
		return err
	}
	if c.EbookDir != "" && !filepath.IsAbs(c.EbookDir) {
		return errors.New("config: ebook folder must be absolute")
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
	if c.ScanInterval != 0 && c.ScanInterval < time.Minute {
		return errors.New("config: scan interval must be zero or at least one minute")
	}
	if c.TranscodeCacheMiB < 0 || c.TranscodeCacheMiB > 65536 {
		return errors.New("config: transcode cache must be between 0 and 65536 MiB")
	}
	if c.HighQualityCacheMiB < 0 || c.HighQualityCacheMiB > 1048576 {
		return errors.New("config: high-quality cache must be between 0 and 1048576 MiB")
	}
	if c.VoiceCacheMiB != 0 && (c.VoiceCacheMiB < 64 || c.VoiceCacheMiB > 1048576) {
		return errors.New("config: voice cache must be zero or between 64 and 1048576 MiB")
	}
	if c.LibraryWorkers < 1 || c.LibraryWorkers > 8 {
		return errors.New("config: library workers must be between 1 and 8")
	}
	return nil
}
