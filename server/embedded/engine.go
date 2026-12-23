// Package embedded runs the library engine inside the apps (ADR 0020). It is
// the gomobile surface for Android and iOS, and cmd/enzign-engine wraps it for
// desktop, so it uses only strings and errors.
package embedded

import "github.com/ensignenterprises/enzign-audio/server/internal/app"

// Engine is a running on-device library.
type Engine struct{ engine *app.Embedded }

// Open starts the engine on the library in dataDir, an app-private folder,
// creating it on first use. formats lists the container:codec pairs the
// device plays, such as "mp3:mp3,mp4:aac"; imports of others are refused.
func Open(dataDir, formats string) (*Engine, error) {
	engine, err := app.StartEmbedded(dataDir, formats)
	if err != nil {
		return nil, err
	}
	return &Engine{engine: engine}, nil
}

// Address is the loopback HTTPS origin, without a trailing slash.
func (e *Engine) Address() string { return e.engine.Connection.Address }

// Pin is the base64url SHA-256 pin of the loopback TLS key.
func (e *Engine) Pin() string { return e.engine.Connection.Pin }

// Credential is the bearer token for this run of the engine.
func (e *Engine) Credential() string { return e.engine.Connection.Credential }

// Relisten restores the listener after the system suspended the app.
func (e *Engine) Relisten() error { return e.engine.Relisten() }

// Close stops the listener and closes the database. It is safe to repeat.
func (e *Engine) Close() error { return e.engine.Close() }
