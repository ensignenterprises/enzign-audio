package updater

import (
	"encoding/json"
	"errors"
	"io/fs"
	"os"
	"path/filepath"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/updateipc"
)

// phase is how far an install got. It is written down before the next change
// to the host, so an updater that starts again knows what to undo.
type phase string

const (
	// stopping: the server may be stopped, and nothing else has changed.
	stopping phase = "stopping"
	// switching: the backup is complete, and the image name may point to the
	// new version, which may have changed the database.
	switching phase = "switching"
	// done: the new version serves everyone and must stay.
	done phase = "done"
)

// journal describes an unfinished install.
type journal struct {
	Phase   phase  `json:"phase"`
	Version string `json:"version"`
	Old     Image  `json:"old"`
	Backup  string `json:"backup"`
	// LastStart is the last start of the server that the updater knows about. A
	// later one means that people may have used the database since.
	LastStart string `json:"lastStart"`

	// The rest is for disown, and only this process knows it: the new version
	// was started for everyone and didn't work, whether stopping it was tried,
	// and what LastStart was once it had stopped.
	failedStart, stopFailed bool
	ownStart                string
}

// memory is what the updater keeps between runs.
type memory struct {
	// Trusted is the newest version verified on each channel.
	Trusted map[Channel]string `json:"trusted,omitempty"`
	Last    *updateipc.Result  `json:"last,omitempty"`
	// Previous is the image the last install replaced. The next one deletes it.
	Previous string   `json:"previous,omitempty"`
	Journal  *journal `json:"journal,omitempty"`
}

// store keeps memory in one file that is replaced whole.
type store struct{ path string }

func (s store) load() (memory, error) {
	raw, err := os.ReadFile(s.path)
	if errors.Is(err, fs.ErrNotExist) {
		return memory{}, nil
	}
	var m memory
	if err == nil {
		err = json.Unmarshal(raw, &m)
	}
	return m, err
}

func (s store) save(m memory) error {
	raw, err := json.Marshal(m)
	if err != nil {
		return err
	}
	dir := filepath.Dir(s.path)
	tmp, err := os.CreateTemp(dir, ".state-*")
	if err != nil {
		return err
	}
	defer func() { _ = os.Remove(tmp.Name()) }()
	_, err = tmp.Write(raw)
	if err == nil {
		err = tmp.Sync()
	}
	if err := errors.Join(err, tmp.Close()); err != nil {
		return err
	}
	if err := os.Rename(tmp.Name(), s.path); err != nil {
		return err
	}
	folder, err := os.Open(dir) //nolint:gosec // the state folder
	if err != nil {
		return err
	}
	return errors.Join(folder.Sync(), folder.Close())
}
