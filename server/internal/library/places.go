package library

import (
	"os"
	"os/user"
	"path/filepath"
	"runtime"
)

// defaultPlaces are where people keep music on a home server: the server
// user's home folder and the system's drive and mount folders.
func defaultPlaces() []place {
	var places []place
	if home, err := os.UserHomeDir(); err == nil {
		places = append(places, place{name: "Home", path: home})
	}
	switch runtime.GOOS {
	case "windows":
		// A and B are floppy drive letters; probing them can stall.
		for letter := 'C'; letter <= 'Z'; letter++ {
			drive := string(letter) + ":"
			places = append(places, place{name: drive, path: drive + `\`})
		}
	case "darwin":
		places = append(places, place{name: "Volumes", path: "/Volumes"})
	default:
		places = append(places, place{name: "Drives", path: "/mnt"}, place{name: "Removable drives", path: "/media"})
		if u, err := user.Current(); err == nil {
			places = append(places, place{name: "Removable drives", path: filepath.Join("/run/media", u.Username)})
		}
		// deploy/compose.yaml mounts the media share here in the container.
		places = append(places, place{name: "Server storage", path: "/srv"}, place{name: "Library share", path: "/library"})
	}
	return places
}

// managedPlaces makes the folder holding each start-up root a starting place,
// so an install whose media lives elsewhere, such as a container mount, can
// add folders beside its configured ones. A root directly under the
// filesystem root offers only itself, never the whole filesystem.
func managedPlaces(roots []root) []place {
	var places []place
	for _, r := range roots {
		if !r.managed {
			continue
		}
		dir := filepath.Dir(r.Path)
		if dir == filepath.Dir(dir) {
			dir = r.Path
		}
		places = append(places, place{name: filepath.Base(dir), path: dir})
	}
	return places
}
