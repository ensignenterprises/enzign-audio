//go:build !unix

package library

import "os"

func openAudio(dir *os.Root, path string) (*os.File, error) { return dir.Open(path) }

func openDirectory(dir *os.Root, path string) (*os.File, error) { return dir.Open(path) }
