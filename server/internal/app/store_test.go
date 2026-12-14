package app

import (
	"database/sql"
	"os"
	"strconv"
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/localaudio"
)

// This file holds the app tests' SQL: a synthetic Local Audio database for
// the import test.

// writeLocalAudio builds a synthetic Local Audio database at path from Local
// Audio's schema at the newest supported version, plus rows.
func writeLocalAudio(t *testing.T, path, rows string) {
	t.Helper()
	schema, err := os.ReadFile("../localaudio/testdata/schema.sql")
	if err != nil {
		t.Fatal(err)
	}
	la, err := sql.Open("sqlite", path)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = la.Close() }()
	stmts := []string{string(schema)}
	for v := 1; v <= localaudio.SchemaVersion; v++ {
		stmts = append(stmts, "INSERT INTO goose_db_version (version_id, is_applied) VALUES ("+strconv.Itoa(v)+", 1)")
	}
	for _, s := range append(stmts, rows) {
		if _, err := la.Exec(s); err != nil {
			t.Fatalf("build Local Audio fixture: %v", err)
		}
	}
}
