// Package system reports server health, version and capabilities.
package system

import "slices"

// Info describes this server to apps.
type Info struct {
	Name         string
	Version      string
	APIVersions  []string
	Capabilities []string
}

// Service answers system questions.
type Service struct {
	info Info
}

// New returns a Service for a server with the given build details.
// Capabilities are reported sorted, without duplicates.
func New(name, version string, capabilities []string) *Service {
	caps := append([]string{}, capabilities...) // never nil: apps expect a JSON array
	slices.Sort(caps)
	return &Service{info: Info{
		Name:         name,
		Version:      version,
		APIVersions:  []string{"v1"},
		Capabilities: slices.Compact(caps),
	}}
}

// Info returns a copy of the server's description.
func (s *Service) Info() Info {
	i := s.info
	i.APIVersions = slices.Clone(i.APIVersions)
	i.Capabilities = append([]string{}, i.Capabilities...)
	return i
}
