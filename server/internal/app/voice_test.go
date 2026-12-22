package app

import (
	"bytes"
	"context"
	"encoding/binary"
	"log/slog"
	"math"
	"net/http"
	"net/http/httptest"
	"net/netip"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"slices"
	"strconv"
	"strings"
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/media"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

// voiceTest is a server with one 65-second spoken recording that beeps for
// 0.2 s at every full ten seconds. Its denoiser passes audio through.
type voiceTest struct {
	*App
	config         config.Config
	filename, url  string
	id             string
	openNewVersion func() *App
}

func newVoiceTest(t *testing.T, ext string, encode []string, denoiser string) voiceTest {
	t.Helper()
	if runtime.GOOS == "windows" {
		t.Skip("needs a POSIX shell")
	}
	for _, tool := range []string{"ffmpeg", "ffprobe"} {
		if _, err := exec.LookPath(tool); err != nil {
			t.Skipf("%s is unavailable", tool)
		}
	}
	root, tools := t.TempDir(), t.TempDir()
	filename := filepath.Join(root, "ancestor"+ext)
	args := []string{"-v", "error", "-f", "lavfi", "-i", `aevalsrc=if(lt(mod(t\,10)\,0.2)\,0.3*sin(1000*2*PI*t)\,0):s=44100:d=65`}
	cmd := exec.CommandContext(t.Context(), "ffmpeg", append(append(args, encode...), filename)...)
	if data, err := cmd.CombinedOutput(); err != nil {
		t.Skipf("generate synthetic audio: %v\n%s", err, data)
	}
	cfg := config.Defaults()
	cfg.DataDir = t.TempDir()
	cfg.LibraryRoots = []config.LibraryRoot{{Path: root, Kind: config.Spoken}}
	if denoiser != "" {
		cfg.VoiceDenoiser, cfg.VoiceModel = filepath.Join(tools, "denoise"), filepath.Join(tools, "model")
		if err := os.WriteFile(cfg.VoiceDenoiser, []byte("#!/bin/sh\n"+denoiser+"\n"), 0o700); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(cfg.VoiceModel, nil, 0o600); err != nil {
			t.Fatal(err)
		}
	}
	database, err := db.Open(filepath.Join(t.TempDir(), "library.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = database.Close() })
	open := func() *App {
		application, err := New(t.Context(), cfg, slog.New(slog.DiscardHandler), database, netip.AddrPort{})
		if err != nil {
			t.Fatal(err)
		}
		t.Cleanup(func() { _ = application.Close(context.WithoutCancel(t.Context())) })
		return application
	}
	test := voiceTest{App: open(), config: cfg, filename: filename, openNewVersion: open}
	var scan apigen.LibraryScan
	headers := libraryRequest(t, test, http.MethodPost, APIBase+"/library/scans", http.StatusAccepted, &scan, root)
	waitLibraryScan(t, test, headers.Get("Location"), root)
	var hits apigen.LibrarySearchPage
	libraryRequest(t, test, http.MethodGet, APIBase+"/library/search?q=ancestor", http.StatusOK, &hits, root)
	if len(hits.Items) != 1 {
		t.Fatalf("got %d recordings", len(hits.Items))
	}
	test.id, test.url = hits.Items[0].Id, hits.Items[0].MediaUrl
	return test
}

// prepare asks again until the server has an answer, as apps do.
func (v voiceTest) prepare(t *testing.T, body string, want int) *httptest.ResponseRecorder {
	t.Helper()
	w := v.prepareOnce(t, body)
	for range 20 {
		if !strings.Contains(w.Body.String(), `"ready":false`) {
			break
		}
		w = v.prepareOnce(t, body)
	}
	if w.Code != want {
		t.Fatalf("preparing %s returned %d, want %d: %s", body, w.Code, want, w.Body)
	}
	return w
}

func (v voiceTest) prepareOnce(t *testing.T, body string) *httptest.ResponseRecorder {
	t.Helper()
	r := httptest.NewRequestWithContext(t.Context(), http.MethodPost, APIBase+"/media/tracks/"+v.id+"/voice", strings.NewReader(body))
	r.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	v.ServeHTTP(w, r)
	return w
}

func (v voiceTest) capabilities(t *testing.T) []string {
	t.Helper()
	var info apigen.SystemInfo
	libraryRequest(t, v, http.MethodGet, APIBase+"/system/info", http.StatusOK, &info, v.filename)
	return info.Capabilities
}

func TestCleanVoiceKeepsTimeWithTheOriginal(t *testing.T) {
	for name, format := range map[string]struct {
		ext    string
		encode []string
	}{
		"wav":          {".wav", nil},
		"mp3":          {".mp3", []string{"-c:a", "libmp3lame", "-q:a", "7"}},
		"mp3, no size": {".mp3", []string{"-c:a", "libmp3lame", "-q:a", "7", "-write_xing", "0"}},
		"m4b":          {".m4b", []string{"-c:a", "aac", "-b:a", "48k"}},
		"stereo flac":  {".flac", []string{"-ac", "2"}},
	} {
		t.Run(name, func(t *testing.T) {
			test := newVoiceTest(t, format.ext, format.encode, "exec cat")
			original, err := os.ReadFile(test.filename)
			if err != nil {
				t.Fatal(err)
			}
			if !slices.Contains(test.capabilities(t), media.VoiceCapability) {
				t.Fatal("the capability is missing")
			}
			if body := test.prepare(t, `{"positionMs":30000}`, http.StatusOK).Body.String(); !strings.Contains(body, `"ready":true`) {
				t.Fatalf("not ready: %s", body)
			}
			full := mediaRequest(t, test, http.MethodGet, test.url+"?voice=clean", nil, http.StatusOK)
			checkVoiceWAV(t, full)
			samples := full.Body.Bytes()[44:]
			for second := 0; second < 65; second += 10 {
				if start := beepStart(samples, second); math.Abs(start-float64(second)) > 0.03 {
					t.Errorf("the beep at %d s starts at %.3f s", second, start)
				}
			}

			// A player that seeks gets the same audio.
			etag := full.Header().Get("ETag")
			for _, span := range [][2]int{{0, 1}, {40, 50}, {960040, 960050}, {full.Body.Len() - 5, full.Body.Len() - 1}} {
				headers := map[string]string{"Range": "bytes=" + strconv.Itoa(span[0]) + "-" + strconv.Itoa(span[1]), "If-Range": etag}
				part := mediaRequest(t, test, http.MethodGet, test.url+"?voice=clean", headers, http.StatusPartialContent)
				if !bytes.Equal(part.Body.Bytes(), full.Body.Bytes()[span[0]:span[1]+1]) {
					t.Errorf("bytes %d to %d differ", span[0], span[1])
				}
			}
			if after, err := os.ReadFile(test.filename); err != nil || !bytes.Equal(original, after) {
				t.Fatalf("the original changed: %v", err)
			}
			if direct := mediaRequest(t, test, http.MethodGet, test.url, nil, http.StatusOK); !bytes.Equal(direct.Body.Bytes(), original) {
				t.Fatal("the original is no longer served as it is")
			}
		})
	}
}

func checkVoiceWAV(t *testing.T, w *httptest.ResponseRecorder) {
	t.Helper()
	data := w.Body.Bytes()
	if w.Header().Get("Content-Type") != "audio/wav" || w.Header().Get("Accept-Ranges") != "bytes" ||
		w.Header().Get("ETag") == "" || w.Header().Get("Content-Length") != strconv.Itoa(len(data)) {
		t.Fatalf("unexpected headers %v for %d bytes", w.Header(), len(data))
	}
	if string(data[:4]) != "RIFF" || int(binary.LittleEndian.Uint32(data[4:])) != len(data)-8 ||
		int(binary.LittleEndian.Uint32(data[40:])) != len(data)-44 {
		t.Fatalf("invalid WAV header % x", data[:44])
	}
	if seconds := float64(len(data)-44) / 32000; seconds < 65 || seconds > 65.4 {
		t.Fatalf("got %.2f s of audio, want 65 s", seconds)
	}
}

// beepStart finds the first loud sample around a second.
func beepStart(samples []byte, second int) float64 {
	for i := max(0, second*16000-8000); i < second*16000+8000; i++ {
		if value := int16(binary.LittleEndian.Uint16(samples[i*2:])); value > 3000 || value < -3000 {
			return float64(i) / 16000
		}
	}
	return math.Inf(1)
}

func TestCleanVoiceIsKeptAcrossRestarts(t *testing.T) {
	test := newVoiceTest(t, ".wav", nil, `echo run >>"$0.log"; exec cat`)
	first := mediaRequest(t, test, http.MethodGet, test.url+"?voice=clean", nil, http.StatusOK)
	if err := test.Close(t.Context()); err != nil {
		t.Fatal(err)
	}
	log := test.config.VoiceDenoiser + ".log"
	if data, err := os.ReadFile(log); err != nil || bytes.Count(data, []byte("run")) != 7 {
		t.Fatalf("the denoiser ran %d times for 7 sections, %v", bytes.Count(data, []byte("run")), err)
	}
	if err := os.Remove(log); err != nil {
		t.Fatal(err)
	}
	second := mediaRequest(t, test.openNewVersion(), http.MethodGet, test.url+"?voice=clean", nil, http.StatusOK)
	if !bytes.Equal(first.Body.Bytes(), second.Body.Bytes()) || first.Header().Get("ETag") != second.Header().Get("ETag") {
		t.Fatal("the cleaned recording changed")
	}
	if _, err := os.Stat(log); !os.IsNotExist(err) {
		t.Fatal("a stored recording was cleaned again")
	}
}

func TestReadyIncludesTheStartOfTheFile(t *testing.T) {
	test := newVoiceTest(t, ".wav", nil, "exec cat")
	test.prepare(t, `{"positionMs":38000}`, http.StatusOK)
	// Players read the start before they seek, and the position runs into the next section.
	for _, section := range []string{"0", "3", "4"} {
		if stored, _ := filepath.Glob(filepath.Join(test.config.DataDir, "voice", "*", section+".pcm")); len(stored) != 1 {
			t.Errorf("section %s is not ready", section)
		}
	}
}

func TestCleanVoicePlaysFromAFullDisk(t *testing.T) {
	test := newVoiceTest(t, ".wav", nil, "exec cat")
	folder := filepath.Join(test.config.DataDir, "voice")
	if err := os.Remove(folder); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(folder, nil, 0o600); err != nil {
		t.Fatal(err)
	}
	checkVoiceWAV(t, mediaRequest(t, test, http.MethodGet, test.url+"?voice=clean", nil, http.StatusOK))
}

func TestCleanVoiceProblems(t *testing.T) {
	test := newVoiceTest(t, ".wav", nil, "cat >/dev/null; exit 1")
	assertMediaProblem(t, test.prepare(t, `{"positionMs":0}`, http.StatusServiceUnavailable), http.StatusServiceUnavailable)
	assertMediaProblem(t, test.prepare(t, `{"positionMs":-1}`, http.StatusBadRequest), http.StatusBadRequest)
	// The status is not sent until the first section is ready.
	headers := map[string]string{"Range": "bytes=44-"}
	assertMediaProblem(t, mediaRequest(t, test, http.MethodGet, test.url+"?voice=clean", headers, http.StatusServiceUnavailable), http.StatusServiceUnavailable)
	mediaRequest(t, test, http.MethodGet, test.url, nil, http.StatusOK)

	if err := os.WriteFile(test.filename, []byte("changed"), 0o600); err != nil {
		t.Fatal(err)
	}
	assertMediaProblem(t, test.prepare(t, `{"positionMs":0}`, http.StatusConflict), http.StatusConflict)
	mediaRequest(t, test, http.MethodGet, test.url+"?voice=clean", nil, http.StatusConflict)
	test.id = "missing"
	assertMediaProblem(t, test.prepare(t, `{"positionMs":0}`, http.StatusNotFound), http.StatusNotFound)
}

func TestServerWithoutDenoiserPlaysTheOriginal(t *testing.T) {
	test := newVoiceTest(t, ".wav", nil, "")
	if slices.Contains(test.capabilities(t), media.VoiceCapability) {
		t.Fatal("the capability is listed")
	}
	test.prepare(t, `{"positionMs":0}`, http.StatusServiceUnavailable)
	original, err := os.ReadFile(test.filename)
	if err != nil {
		t.Fatal(err)
	}
	w := mediaRequest(t, test, http.MethodGet, test.url+"?voice=clean", nil, http.StatusOK)
	if !bytes.Equal(w.Body.Bytes(), original) {
		t.Fatal("a remembered choice must fall back to the original")
	}
}
