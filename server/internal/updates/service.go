// Package updates lets admins see and start server updates. The updater, a
// separate program that this one can only ask, does the work (ADR 0027).
package updates

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"io/fs"
	"net"
	"net/http"
	"syscall"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/caller"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/updateipc"
)

var (
	errForbidden = errors.New("updates: only admins can update the server")
	errRefused   = errors.New("updates: that version is not on offer, or the updater is busy")
	errOff       = errors.New("updates: this server has no updater")
)

// windowsRefused is Windows' own number for a refused connection, which it also
// gives for a socket that doesn't exist.
const windowsRefused = syscall.Errno(10061)

// Service asks the updater.
type Service struct {
	client  *http.Client
	version string
}

// New returns a Service for a server of this version. socket is the updater's,
// or empty for a server that can't have one.
func New(socket, version string) *Service {
	s := &Service{version: version}
	if socket != "" {
		s.client = &http.Client{
			Timeout: 10 * time.Second,
			Transport: &http.Transport{
				DisableKeepAlives: true, // the updater replaces itself too
				DialContext: func(ctx context.Context, _, _ string) (net.Conn, error) {
					return new(net.Dialer).DialContext(ctx, "unix", socket)
				},
			},
		}
	}
	return s
}

// Status returns what the updater says, or errOff without one.
func (s *Service) Status(ctx context.Context) (updateipc.Status, error) {
	return s.ask(ctx, http.MethodGet, updateipc.StatusPath, nil)
}

// Check asks the updater to look for a new version. It is no error if it is
// already busy, because the status says so.
func (s *Service) Check(ctx context.Context) (updateipc.Status, error) {
	status, err := s.ask(ctx, http.MethodPost, updateipc.CheckPath, nil)
	if errors.Is(err, errRefused) {
		err = nil
	}
	return status, err
}

// Install asks the updater to install version.
func (s *Service) Install(ctx context.Context, version string) (updateipc.Status, error) {
	return s.ask(ctx, http.MethodPost, updateipc.InstallPath, updateipc.Install{Version: version})
}

func (s *Service) ask(ctx context.Context, method, path string, body any) (updateipc.Status, error) {
	if !caller.From(ctx).IsAdmin() {
		return updateipc.Status{}, errForbidden
	}
	if s.client == nil {
		return updateipc.Status{}, errOff
	}
	raw, err := json.Marshal(body)
	if err != nil {
		return updateipc.Status{}, err
	}
	req, err := http.NewRequestWithContext(ctx, method, "http://updater"+path, bytes.NewReader(raw))
	if err != nil {
		return updateipc.Status{}, err
	}
	resp, err := s.client.Do(req)
	if errors.Is(err, fs.ErrNotExist) || errors.Is(err, syscall.ECONNREFUSED) || errors.Is(err, windowsRefused) {
		return updateipc.Status{}, errOff
	}
	if err != nil {
		return updateipc.Status{}, err
	}
	defer func() { _ = resp.Body.Close() }()
	var status updateipc.Status
	switch resp.StatusCode {
	case http.StatusOK:
	case http.StatusConflict:
		err = errRefused
	default:
		return updateipc.Status{}, errors.New("updates: the updater answered " + resp.Status)
	}
	return status, errors.Join(err, json.NewDecoder(resp.Body).Decode(&status))
}
