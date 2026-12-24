// Package updateipc defines what the server and the updater say to each other
// over a private Unix socket (ADR 0027). The server can ask for the status, a
// check, or the install of the version on offer, and nothing else.
package updateipc

import "time"

// Paths on the updater's socket.
const (
	StatusPath  = "/status"  // GET
	CheckPath   = "/check"   // POST
	InstallPath = "/install" // POST Install
)

// State says what the updater is doing or knows.
type State string

// The states of an updater.
const (
	Unknown    State = "unknown" // not checked yet, or the last check failed
	Checking   State = "checking"
	Current    State = "current"
	Available  State = "available"
	Installing State = "installing"
)

// Step is the part of an install that is running.
type Step string

// The steps of an install, in order. RollingBack replaces the rest on failure.
const (
	Downloading Step = "downloading"
	BackingUp   Step = "backing-up"
	Testing     Step = "testing"
	Restarting  Step = "restarting"
	RollingBack Step = "rolling-back"
)

// Outcome is how an install ended.
type Outcome string

// The outcomes of an install.
const (
	Installed  Outcome = "installed"
	RolledBack Outcome = "rolled-back"
	// Failed means nothing was changed.
	Failed Outcome = "failed"
)

// Problem says why the last check found nothing out.
type Problem string

// The problems of a check.
const (
	Unreachable Problem = "unreachable"
	NotVerified Problem = "not-verified"
	NotSetUp    Problem = "not-set-up"
)

// Status is the updater's answer to every request.
type Status struct {
	State     State     `json:"state"`
	Channel   string    `json:"channel,omitempty"`
	Version   string    `json:"version,omitempty"` // on offer, or being installed
	Step      Step      `json:"step,omitempty"`
	Problem   Problem   `json:"problem,omitempty"`
	CheckedAt time.Time `json:"checkedAt,omitzero"`
	Last      *Result   `json:"last,omitempty"`
}

// Result is how the most recent install ended.
type Result struct {
	Version    string    `json:"version"`
	Outcome    Outcome   `json:"outcome"`
	FinishedAt time.Time `json:"finishedAt"`
}

// Install asks for the version the person saw. The updater refuses, with 409,
// if that is no longer the one on offer.
type Install struct {
	Version string `json:"version"`
}
