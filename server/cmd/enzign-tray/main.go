// Command enzign-tray runs the server for the person signed in to a Windows PC
// (ADR 0030). It keeps enzign-audio.exe beside it running, shows an icon in the
// notification area and opens the setup page. Flags:
//
//	-background  start without opening the page, as at sign-in
//	-quit        stop the running one and wait for it, as the installer does
package main

import (
	"errors"
	"os"
	"path/filepath"
)

const (
	title  = "Enzign Archive Server"
	listen = "0.0.0.0:4533"
)

// layout is where the parts are.
type layout struct {
	server, ffmpeg, ffprobe string // beside this program
	data, logs              string // in the person's local app data
}

func findLayout() (layout, error) {
	self, err := os.Executable()
	if err != nil {
		return layout{}, err
	}
	local := os.Getenv("LOCALAPPDATA")
	if local == "" {
		return layout{}, errors.New("LOCALAPPDATA is not set")
	}
	programs, own := filepath.Dir(self), filepath.Join(local, title)
	return layout{
		server: filepath.Join(programs, "enzign-audio.exe"),
		ffmpeg: filepath.Join(programs, "ffmpeg", "ffmpeg.exe"), ffprobe: filepath.Join(programs, "ffmpeg", "ffprobe.exe"),
		// The server makes the data folder itself, private to this person.
		data: filepath.Join(own, "data"), logs: filepath.Join(own, "logs"),
	}, nil
}

func (l layout) serverArgs() []string {
	return []string{
		"-listen", listen, "-lan-advertise", "auto", "-data-dir", l.data,
		"-ffmpeg", l.ffmpeg, "-ffprobe", l.ffprobe, "-stop-with-stdin",
	}
}
