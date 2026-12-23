package db

// IsUniqueConstraint reports SQLITE_CONSTRAINT_UNIQUE.
func IsUniqueConstraint(err error) bool {
	return sqliteCode(err) == 2067
}

// IsForeignKeyConstraint reports SQLITE_CONSTRAINT_FOREIGNKEY.
func IsForeignKeyConstraint(err error) bool {
	return sqliteCode(err) == 787
}
