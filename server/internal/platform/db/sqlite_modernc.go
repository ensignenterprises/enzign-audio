//go:build !android && !ios && !embedded_sqlite

package db

import (
	"errors"

	"modernc.org/sqlite" // Registers the sqlite driver.
)

func sqliteCode(err error) int {
	if sqliteErr, ok := errors.AsType[*sqlite.Error](err); ok {
		return sqliteErr.Code()
	}
	return 0
}
