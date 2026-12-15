package uploads

import (
	"bufio"
	"bytes"
	"context"
	"errors"
	"io"
	"os"
	"unicode/utf8"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/probe"
)

// bookExtensions are the ebook formats spoken folders take. The library does
// not list books yet; they are stored for server-side ebooks (ADR 0013).
var bookExtensions = []string{".epub", ".pdf", ".txt"}

// checkContent reports whether the staged file really is what its extension
// says: audio FFprobe recognizes, or an EPUB, PDF or plain text book.
// It returns errInvalidContent for a file that is not.
func (s *Service) checkContent(ctx context.Context, f *os.File, ext string) error {
	if _, err := f.Seek(0, io.SeekStart); err != nil {
		return err
	}
	var ok bool
	switch ext {
	case ".pdf":
		ok = hasPrefix(f, []byte("%PDF-"))
	case ".epub":
		// The EPUB container starts with an uncompressed "mimetype" entry.
		head := make([]byte, 58)
		_, err := io.ReadFull(f, head)
		ok = err == nil && bytes.HasPrefix(head, []byte("PK\x03\x04")) &&
			string(head[30:38]) == "mimetype" && string(head[38:58]) == "application/epub+zip"
	case ".txt":
		ok = plainText(f)
	default:
		_, err := s.prober.ProbeFile(ctx, f)
		if errors.Is(err, probe.ErrInvalidMedia) {
			return errInvalidContent
		}
		return err
	}
	if !ok {
		return errInvalidContent
	}
	return nil
}

func hasPrefix(r io.Reader, prefix []byte) bool {
	head := make([]byte, len(prefix))
	_, err := io.ReadFull(r, head)
	return err == nil && bytes.Equal(head, prefix)
}

// plainText accepts UTF-8 text without NUL or control characters other
// than tab, line breaks and form feed, as Local Audio's book import did.
func plainText(r io.Reader) bool {
	in := bufio.NewReader(r)
	for {
		c, size, err := in.ReadRune()
		switch {
		case errors.Is(err, io.EOF):
			return true
		case err != nil, c == utf8.RuneError && size == 1:
			return false
		case c < 0x20 && c != '\t' && c != '\n' && c != '\r' && c != '\f', c == 0x7f:
			return false
		}
	}
}
