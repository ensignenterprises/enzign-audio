// Package embedded exposes the app-local engine to gomobile.
package embedded

import "github.com/ensignenterprises/enzign-audio/server/internal/app"

// Engine is a running app-local library.
type Engine struct{ engine *app.Embedded }

// Start opens the app-private database and indexes the specified local folder.
func Start(dataDir, folderRoot string) (*Engine, error) {
	engine, err := app.StartEmbedded(dataDir, folderRoot)
	if err != nil {
		return nil, err
	}
	return &Engine{engine: engine}, nil
}

// BaseURL is the loopback HTTPS origin followed by a slash.
func (e *Engine) BaseURL() string { return e.engine.Connection.Address + "/" }

// Pin is the base64url SHA-256 pin for the loopback TLS key.
func (e *Engine) Pin() string { return e.engine.Connection.Pin }

// Credential is the bearer token for this engine instance.
func (e *Engine) Credential() string { return e.engine.Connection.Credential }

// Close stops the listener and closes its database.
func (e *Engine) Close() error { return e.engine.Close() }
