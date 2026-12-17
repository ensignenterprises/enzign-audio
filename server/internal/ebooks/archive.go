package ebooks

import (
	"archive/zip"
	"bufio"
	"bytes"
	"compress/gzip"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"strings"
	"unicode"
	"unicode/utf8"
)

const invalidArchive Error = "Invalid or unsupported Local Audio ebook archive"

// ImportArchive restores the current ready text of each book. It never
// extracts archive paths or opens history, audio or voice package entries.
// Each file is published independently. A retry skips names already present.
func ImportArchive(ctx context.Context, archive, dir string) (added, skipped int, err error) {
	z, err := zip.OpenReader(archive)
	if err != nil {
		return 0, 0, err
	}
	defer func() { _ = z.Close() }()
	var manifest struct{ Format string }
	if err := archiveLines(z, "manifest.json", 1<<20, func(line []byte) error {
		return json.Unmarshal(line, &manifest)
	}); err != nil || manifest.Format != "enzign-local-audio/1" {
		return 0, 0, invalidArchive
	}

	type book struct {
		ID, Title, Status string
		Revision          string `json:"current_revision_id"`
	}
	current := map[string]book{}
	if err := archiveLines(z, "book.jsonl", 16<<20, func(line []byte) error {
		var row book
		if err := json.Unmarshal(line, &row); err != nil || row.ID == "" {
			return invalidArchive
		}
		if row.Status != "ready" {
			skipped++
			return nil
		}
		if row.Revision == "" || current[row.ID].ID != "" {
			return invalidArchive
		}
		current[row.ID] = row
		return nil
	}); err != nil {
		return 0, skipped, err
	}

	s := New(dir, nil)
	err = archiveLines(z, "book_revision.jsonl", 2<<30, func(line []byte) error {
		if err := ctx.Err(); err != nil {
			return err
		}
		var row struct {
			ID      string
			Book    string `json:"book_id"`
			SHA256  string
			Content []byte
		}
		if err := json.Unmarshal(line, &row); err != nil {
			return invalidArchive
		}
		b, ok := current[row.Book]
		if !ok || b.Revision != row.ID {
			return nil
		}
		text, err := revisionText(row.Content, row.SHA256)
		if err != nil {
			return err
		}
		_, err = s.upload(ctx, archiveFilename(b.Title, b.ID), strings.NewReader(text))
		switch {
		case errors.Is(err, exists):
			skipped++
		case err != nil:
			return err
		default:
			added++
		}
		delete(current, row.Book)
		return nil
	})
	if err == nil && len(current) != 0 {
		err = invalidArchive
	}
	return added, skipped, err
}

// Limit decompressed size independently of ZIP metadata and bound each row.
func archiveLines(z *zip.ReadCloser, name string, limit int64, visit func([]byte) error) error {
	in, err := z.Open(name)
	if err != nil {
		return invalidArchive
	}
	defer func() { _ = in.Close() }()
	bounded := &io.LimitedReader{R: in, N: limit + 1}
	scanner := bufio.NewScanner(bounded)
	scanner.Buffer(make([]byte, 65536), 48<<20)
	for scanner.Scan() {
		if bounded.N == 0 {
			return invalidArchive
		}
		if err := visit(scanner.Bytes()); err != nil {
			return err
		}
	}
	if scanner.Err() != nil || bounded.N == 0 {
		return invalidArchive
	}
	return nil
}

func archiveFilename(title, id string) string {
	title = strings.Map(func(r rune) rune {
		if unicode.IsControl(r) || strings.ContainsRune(`/\:*?"<>|`, r) {
			return '_'
		}
		return r
	}, title)
	title = strings.Trim(title, " .")
	for len(title) > 160 {
		_, n := utf8.DecodeLastRuneInString(title)
		title = title[:len(title)-n]
	}
	if title == "" {
		title = "Book"
	}
	// Stable suffix avoids losing distinct books with identical titles.
	hash := sha256.Sum256([]byte(id))
	return fmt.Sprintf("%s [%x].txt", title, hash[:6])
}

func revisionText(blob []byte, digest string) (string, error) {
	in, err := gzip.NewReader(bytes.NewReader(blob))
	if err != nil {
		return "", invalidArchive
	}
	defer func() { _ = in.Close() }()
	const maxRevision = 32 << 20
	raw, err := io.ReadAll(io.LimitReader(in, maxRevision+1))
	if err != nil || len(raw) > maxRevision {
		return "", invalidArchive
	}
	// Local Audio hashes json.Marshal output, then packs it with json.Encoder.
	hash := sha256.Sum256(bytes.TrimSuffix(raw, []byte("\n")))
	if hex.EncodeToString(hash[:]) != digest {
		return "", invalidArchive
	}
	var revision struct {
		Format   int
		Chapters []struct {
			Title  string
			Words  []string
			Blocks []struct{ Start, End int }
		}
	}
	if err := json.Unmarshal(raw, &revision); err != nil || revision.Format != 1 || len(revision.Chapters) == 0 {
		return "", invalidArchive
	}
	var text strings.Builder
	for index, c := range revision.Chapters {
		fmt.Fprintf(&text, "Chapter %d", index+1)
		if title := strings.TrimSpace(c.Title); title != "" {
			text.WriteString(": " + title)
		}
		text.WriteString("\n\n")
		start := 0
		for _, block := range c.Blocks {
			if block.Start != start || block.End <= start || block.End > len(c.Words) {
				return "", invalidArchive
			}
			text.WriteString(strings.Join(c.Words[start:block.End], " "))
			text.WriteString("\n\n")
			start = block.End
		}
		if start < len(c.Words) {
			text.WriteString(strings.Join(c.Words[start:], " "))
			text.WriteString("\n\n")
		}
	}
	return text.String(), nil
}
