// Package system reports server health, version and capabilities.
package system

import (
	"context"
	"slices"
	"time"
)

// apiRevision grows by one when v1 gains something the apps rely on. Raise the
// revision the apps need along with it.
const apiRevision = 1

// Info describes this server to apps.
type Info struct {
	Name         string
	Version      string
	APIVersions  []string
	APIRevision  int
	Capabilities []string
}

// DatabaseHealth checks whether the server can read its database.
type DatabaseHealth interface {
	Check(context.Context) error
}

// Service answers system questions.
type Service struct {
	info     Info
	database DatabaseHealth
}

// New returns a Service for a server with the given build details.
// Capabilities are reported sorted, without duplicates.
func New(name, version string, capabilities []string, database DatabaseHealth) *Service {
	caps := append([]string{}, capabilities...) // never nil: apps expect a JSON array
	slices.Sort(caps)
	return &Service{
		info: Info{
			Name:         name,
			Version:      version,
			APIVersions:  []string{"v1"},
			APIRevision:  apiRevision,
			Capabilities: slices.Compact(caps),
		},
		database: database,
	}
}

type databaseUnavailable struct{}

func (databaseUnavailable) Error() string { return "database unavailable" }

// CheckHealth probes the database.
func (s *Service) CheckHealth(ctx context.Context) error {
	ctx, cancel := context.WithTimeout(ctx, 2*time.Second)
	defer cancel()
	if err := s.database.Check(ctx); err != nil {
		return databaseUnavailable{}
	}
	return nil
}

// Info returns a copy of the server's description.
func (s *Service) Info() Info {
	i := s.info
	i.APIVersions = slices.Clone(i.APIVersions)
	i.Capabilities = append([]string{}, i.Capabilities...)
	return i
}
