//go:build !windows

package main

import (
	"fmt"
	"os"
)

func main() {
	l, err := findLayout()
	fmt.Fprintln(os.Stderr, "enzign-tray runs only on Windows:", l.serverArgs(), err)
	os.Exit(1)
}
