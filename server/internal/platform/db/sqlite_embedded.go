//go:build android || ios || embedded_sqlite

package db

import (
	"database/sql"
	"errors"

	sqlite3 "github.com/ncruces/go-sqlite3"
	"github.com/ncruces/go-sqlite3/driver"
	"github.com/ncruces/go-sqlite3/ext/fts5"
)

// The engine inside the apps uses one SQLite build on every platform, because
// Android's app sandbox blocks legacy raw Linux syscalls from modernc libc.
// Use SQLite with a Go VFS and the same _pragma and _txlock URI settings.
func init() {
	sqlite3.AutoExtension(fts5.Register)
	sql.Register("sqlite", &driver.SQLite{})
}

func sqliteCode(err error) int {
	if code, ok := errors.AsType[sqlite3.ExtendedErrorCode](err); ok {
		return int(code)
	}
	return 0
}
