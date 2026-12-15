//go:build !unix

package ebooks

import "os"

func openBook(root *os.Root, name string) (*os.File, error) { return root.Open(name) }
