package config

import (
	"log/slog"
	"net/netip"
	"path/filepath"
	"reflect"
	"testing"
	"time"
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
		"ENZIGN_AUDIO_LISTEN":        "0.0.0.0:9000",
		"ENZIGN_AUDIO_LAN_ADVERTISE": "192.0.2.10",
		"ENZIGN_AUDIO_DATA_DIR":      "/srv/env",
		"ENZIGN_AUDIO_LOG_LEVEL":     "debug",
		"ENZIGN_AUDIO_FFPROBE":       "/srv/env/ffprobe",
		"ENZIGN_AUDIO_FFMPEG":        "/srv/env/ffmpeg",
	})
	c, err := Load([]string{"-data-dir", "/srv/flag"}, e)
	if err != nil {
		t.Fatal(err)
	}
	if c.Listen != "0.0.0.0:9000" {
		t.Errorf("listen from env: got %q", c.Listen)
	}
	if c.DataDir != filepath.FromSlash("/srv/flag") {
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
		"wildcard":       {"-listen", ":8090"},
		"ipv4 wildcard":  {"-listen", "0.0.0.0:8090"},
		"ipv6 wildcard":  {"-listen", "[::]:8090"},
		"advertise name": {"-lan-advertise", "nas.example"},
		"advertise auto": {"-listen", "192.0.2.10:8090", "-lan-advertise", "auto"},
		"advertise port": {"-lan-advertise", "127.0.0.1:8090"},
		"advertise any":  {"-lan-advertise", "0.0.0.0"},
		"advertise zone": {"-lan-advertise", "fe80::1%eth0"},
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
		{name: "environment", envValue: "\tTest Owner\u3000", want: "\tTest Owner\u3000"},
		{name: "flag", envValue: "Test Owner", args: []string{"-owner-name", "Flag Owner"}, want: "Flag Owner"},
		{name: "flag overrides invalid environment", envValue: " ", args: []string{"-owner-name=Valid"}, want: "Valid"},
		{name: "environment unvalidated", envValue: " ", args: nil, want: " "},
	} {
		t.Run(tc.name, func(t *testing.T) {
			cfg, err := Load(tc.args, env(map[string]string{"ENZIGN_AUDIO_OWNER_NAME": tc.envValue}))
			if err != nil || cfg.OwnerName != tc.want {
				t.Fatalf("owner name = %q, %v, want %q", cfg.OwnerName, err, tc.want)
			}
		})
	}
}

func TestRemotePrecedence(t *testing.T) {
	for _, tc := range []struct {
		name, envValue string
		args           []string
		want           bool
		wantErr        bool
	}{
		{name: "default on", want: true},
		{name: "environment off", envValue: "false", want: false},
		{name: "flag on over environment", envValue: "false", args: []string{"-remote"}, want: true},
		{name: "flag off", args: []string{"-remote=false"}, want: false},
		{name: "invalid environment", envValue: "maybe", wantErr: true},
	} {
		t.Run(tc.name, func(t *testing.T) {
			cfg, err := Load(tc.args, env(map[string]string{"ENZIGN_AUDIO_REMOTE": tc.envValue}))
			if tc.wantErr {
				if err == nil {
					t.Fatal("Load accepted an invalid remote setting")
				}
				return
			}
			if err != nil || cfg.Remote != tc.want {
				t.Fatalf("remote = %v, %v, want %v", cfg.Remote, err, tc.want)
			}
		})
	}
}

func TestLANAdvertisedAddress(t *testing.T) {
	for _, tc := range []struct {
		args        []string
		bound, want string
	}{
		{nil, "127.0.0.1:49152", "127.0.0.1:49152"},
		{[]string{"-listen", "0.0.0.0:0", "-lan-advertise", "192.0.2.10"}, "0.0.0.0:49152", "192.0.2.10:49152"},
		{[]string{"-listen", "[::]:0", "-lan-advertise", "fd00::1"}, "[::]:49152", "[fd00::1]:49152"},
	} {
		cfg, err := Load(tc.args, env(nil))
		if err != nil {
			t.Fatal(err)
		}
		if got := cfg.LANAddress(netip.MustParseAddrPort(tc.bound)).String(); got != tc.want {
			t.Errorf("advertise %s, want %s", got, tc.want)
		}
	}
}

func TestLANAuto(t *testing.T) {
	c, err := Load([]string{"-listen", "0.0.0.0:4533", "-lan-advertise", "auto"}, env(nil))
	if err != nil || !c.LANAuto || c.LANAdvertise.IsValid() {
		t.Fatalf("auto = %v, %v, %v", c.LANAuto, c.LANAdvertise, err)
	}
}

func TestMemberUploadsSetting(t *testing.T) {
	for _, tc := range []struct {
		args []string
		env  string
		want bool
	}{
		{nil, "", false},
		{nil, "true", true},
		{[]string{"-member-uploads"}, "", true},
		{[]string{"-member-uploads=false"}, "true", false},
	} {
		cfg, err := Load(tc.args, env(map[string]string{"ENZIGN_AUDIO_MEMBER_UPLOADS": tc.env}))
		if err != nil || cfg.MemberUploads != tc.want {
			t.Errorf("%v env %q: member uploads = %v, %v", tc.args, tc.env, cfg.MemberUploads, err)
		}
	}
	if _, err := Load(nil, env(map[string]string{"ENZIGN_AUDIO_MEMBER_UPLOADS": "maybe"})); err == nil {
		t.Error("accepted an invalid member uploads value")
	}
}

func TestFixedSettings(t *testing.T) {
	dir := t.TempDir()
	for _, tc := range []struct {
		name string
		args []string
		vars map[string]string
		want Fixed
	}{
		{name: "nothing set"},
		{name: "flags, even at their defaults", args: []string{"-remote", "-member-uploads=false", "-derp-host=relay.example.net", "-ebook-dir", dir},
			want: Fixed{Remote: true, Relay: true, MemberUploads: true, EbookDir: true}},
		{name: "a flag that shares no books", args: []string{"-ebook-dir="}, want: Fixed{EbookDir: true}},
		{name: "variables", vars: map[string]string{
			"ENZIGN_AUDIO_REMOTE": "true", "ENZIGN_AUDIO_MEMBER_UPLOADS": "false",
			"ENZIGN_AUDIO_DERP_HOST": "relay.example.net", "ENZIGN_AUDIO_EBOOK_DIR": dir,
		}, want: Fixed{Remote: true, Relay: true, MemberUploads: true, EbookDir: true}},
	} {
		c, err := Load(tc.args, env(tc.vars))
		if err != nil || c.Fixed != tc.want {
			t.Errorf("%s: %+v, %v", tc.name, c.Fixed, err)
		}
	}
}

func TestScanInterval(t *testing.T) {
	if Defaults().ScanInterval != 6*time.Hour {
		t.Fatal("unexpected default")
	}
	for _, tc := range []struct {
		value string
		args  []string
		want  time.Duration
	}{
		{"30m", nil, 30 * time.Minute}, {"1h", []string{"-scan-interval", "0"}, 0}, {"0", []string{"-scan-interval", "1m"}, time.Minute},
	} {
		c, err := Load(tc.args, env(map[string]string{"ENZIGN_AUDIO_SCAN_INTERVAL": tc.value}))
		if err != nil || c.ScanInterval != tc.want {
			t.Fatalf("interval: %v, %v", c.ScanInterval, err)
		}
	}
	for _, bad := range []string{"no", "-1h", "59s"} {
		if _, err := Load(nil, env(map[string]string{"ENZIGN_AUDIO_SCAN_INTERVAL": bad})); err == nil {
			t.Fatalf("accepted %s", bad)
		}
	}
}

func TestCacheBudget(t *testing.T) {
	if Defaults().TranscodeCacheMiB != 512 {
		t.Fatal("unexpected cache default")
	}
	for _, v := range []string{"invalid", "-1", "65537"} {
		if _, err := Load(nil, env(map[string]string{"ENZIGN_AUDIO_TRANSCODE_CACHE_MIB": v})); err == nil {
			t.Errorf("accepted %q", v)
		}
	}
	c, err := Load([]string{"-transcode-cache-mib=0"}, env(map[string]string{"ENZIGN_AUDIO_TRANSCODE_CACHE_MIB": "1"}))
	if err != nil || c.TranscodeCacheMiB != 0 {
		t.Fatal("cannot disable cache")
	}
}

func TestVoiceCleanupSettings(t *testing.T) {
	if d := Defaults(); d.VoiceDenoiser != "" || d.VoiceModel != "" || d.VoiceCacheMiB != 4096 {
		t.Fatalf("unexpected defaults %+v", d)
	}
	for _, v := range []string{"invalid", "-1", "63", "1048577"} {
		if _, err := Load(nil, env(map[string]string{"ENZIGN_AUDIO_VOICE_CACHE_MIB": v})); err == nil {
			t.Errorf("accepted %q", v)
		}
	}
	c, err := Load([]string{"-voice-model=/flag.onnx", "-voice-cache-mib=0"}, env(map[string]string{
		"ENZIGN_AUDIO_VOICE_DENOISER": "/env/voice-denoise", "ENZIGN_AUDIO_VOICE_MODEL": "/env.onnx",
	}))
	if err != nil || c.VoiceDenoiser != "/env/voice-denoise" || c.VoiceModel != "/flag.onnx" || c.VoiceCacheMiB != 0 {
		t.Fatalf("got %+v, %v", c, err)
	}
}

func TestEbookFolderIsExplicit(t *testing.T) {
	if Defaults().EbookDir != "" {
		t.Fatal("enabled by default")
	}
	if _, err := Load([]string{"-ebook-dir=."}, env(nil)); err == nil {
		t.Fatal("accepted relative folder")
	}
	dir := t.TempDir()
	cfg, err := Load(nil, env(map[string]string{"ENZIGN_AUDIO_EBOOK_DIR": dir}))
	if err != nil || cfg.EbookDir != dir {
		t.Fatal("missing ebook folder")
	}
}

func TestHighQualityCache(t *testing.T) {
	if Defaults().HighQualityCacheMiB != 2048 {
		t.Fatal("unexpected cache default")
	}
	for _, v := range []string{"invalid", "-1", "1048577"} {
		if _, err := Load(nil, env(map[string]string{"ENZIGN_AUDIO_HIGH_QUALITY_CACHE_MIB": v})); err == nil {
			t.Errorf("accepted %q", v)
		}
	}
	c, err := Load([]string{"-high-quality-cache-mib=0"}, env(map[string]string{"ENZIGN_AUDIO_HIGH_QUALITY_CACHE_MIB": "1"}))
	if err != nil || c.HighQualityCacheMiB != 0 {
		t.Fatal("cannot turn copies off")
	}
}
