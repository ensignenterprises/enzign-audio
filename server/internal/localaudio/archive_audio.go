package localaudio

import (
	"archive/zip"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"strings"
)

// Local Audio internal/books/voices.go hashes reference.wav in PublishVoice.
// internal/books/jobs.go writes the generated chapter to <seq>.m4a (the
// chapter index is also the track sequence). Recordings use library assets.
// Never follow path values from the database.
func collectAudio(table string, row map[string]any, files map[string]string) error {
	switch table {
	case "voice":
		id, _ := row["id"].(string)
		if !safeComponent(id) {
			return errors.New("invalid voice ID")
		}
		base := "voices/" + id + "/"
		hash, _ := row["package_sha256"].(string)
		if row["has_reference"] == int64(1) || hash != "" {
			files[base+"reference.wav"] = hash
		}
		if row["has_sample"] == int64(1) {
			files[base+"sample.m4a"] = ""
		}
	case "narration_track":
		if row["has_audio"] != int64(1) {
			return nil
		}
		book, _ := row["book_id"].(string)
		id, _ := row["narration_id"].(string)
		chapter, ok := row["seq"].(int64)
		if !safeComponent(book) || !safeComponent(id) || !ok || chapter < 0 {
			return errors.New("invalid narration track")
		}
		files[fmt.Sprintf("books/%s/narrations/%s/%d.m4a", book, id, chapter)] = ""
	}
	return nil
}

func safeComponent(id string) bool {
	return filepath.IsLocal(id) && id != "." && !strings.ContainsAny(id, "/\\:\x00")
}

func archiveAudio(ctx context.Context, root *os.Root, out *zip.Writer, name, expected string) error {
	if err := ctx.Err(); err != nil {
		return err
	}
	path := filepath.FromSlash(name)
	for p := path; p != "."; p = filepath.Dir(p) {
		info, err := root.Lstat(p)
		if err != nil {
			return err
		}
		if (p == path && !info.Mode().IsRegular()) || (p != path && !info.IsDir()) {
			return errors.New("unexpected audio file or symlink")
		}
	}
	file, err := root.Open(path)
	if err != nil {
		return err
	}
	defer func() { _ = file.Close() }()
	info, err := file.Stat()
	if err != nil || !info.Mode().IsRegular() || info.Size() == 0 {
		return errors.New("invalid audio file")
	}
	dst, err := out.CreateHeader(&zip.FileHeader{Name: name, Method: zip.Store})
	if err != nil {
		return err
	}
	hash := sha256.New()
	n, err := io.Copy(io.MultiWriter(dst, hash), audioReader{ctx, file})
	if err != nil {
		return err
	}
	if n != info.Size() || expected != "" && !strings.EqualFold(expected, hex.EncodeToString(hash.Sum(nil))) {
		return errors.New("incomplete or changed audio file")
	}
	return nil
}

type audioReader struct {
	ctx  context.Context
	file *os.File
}

func (r audioReader) Read(buf []byte) (int, error) {
	if err := r.ctx.Err(); err != nil {
		return 0, err
	}
	return r.file.Read(buf)
}
