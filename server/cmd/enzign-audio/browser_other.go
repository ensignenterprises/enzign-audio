//go:build !windows

package main

import "errors"

func openBrowser(string) error {
	return errors.New("-open works only on Windows; run setup without it and open the address yourself")
}
