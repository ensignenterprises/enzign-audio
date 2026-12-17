package library

import (
	"errors"
	"testing"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/probe"
)

func TestStoreCatalogGroupsAndMetadata(t *testing.T) {
	storage := store{db: testDatabase(t)}
	ctx := t.Context()
	configRoots := []config.LibraryRoot{
		{Path: t.TempDir(), Kind: config.Music},
		{Path: t.TempDir(), Kind: config.Music},
		{Path: t.TempDir(), Kind: config.Spoken},
	}
	roots, err := storage.configure(ctx, configRoots)
	if err != nil {
		t.Fatal(err)
	}
	first := indexedFile{path: "disc-one/one.flac", fileStamp: fileStamp{size: 12, mtime: 42}, Result: probe.Result{
		Tags:    probe.Tags{Title: "First", Album: "Together", Artist: "Soloist", AlbumArtist: "Ensemble", Disc: 1, Track: 2, TrackTotal: 7},
		RawTags: map[string][]string{"TrackNumber": {"2/7", "2"}}, Duration: 2500 * time.Millisecond, Codec: "flac", HasCover: true,
	}}
	second := indexedFile{path: "Two/second.flac", Result: probe.Result{
		Tags: probe.Tags{Title: "Second", Album: "together", Artist: "Guest", AlbumArtist: "ensemble", Disc: 2, Track: 1},
	}}
	if err := storage.applyBatch(ctx, roots[0], 1, []fileChange{{file: first}, {file: indexedFile{path: "Unsorted/memo.mp3"}}}); err != nil {
		t.Fatal(err)
	}
	if err := storage.applyBatch(ctx, roots[1], 1, []fileChange{{file: second}}); err != nil {
		t.Fatal(err)
	}
	part := indexedFile{path: "One Book/two.mp3", Result: probe.Result{Tags: probe.Tags{Title: "Second Part", Track: 2}}}
	bookFiles := []indexedFile{part, {path: "One Book/ten.mp3", Result: probe.Result{Tags: probe.Tags{Title: "First Part", Track: 1}}},
		{path: "One Book/other.m4b", Result: probe.Result{Tags: probe.Tags{Title: "Own Book"}, Chapters: []probe.Chapter{
			{Title: "Next", Start: time.Second, End: 2 * time.Second}, {Title: "Opening", End: time.Second},
		}}}}
	bookChanges := make([]fileChange, 0, len(bookFiles))
	for _, file := range bookFiles {
		bookChanges = append(bookChanges, fileChange{file: file})
	}
	if err := storage.applyBatch(ctx, roots[2], 1, bookChanges); err != nil {
		t.Fatal(err)
	}

	var rawTag string
	var normalized, size, mtime int
	if err := storage.db.QueryRowContext(ctx, `SELECT json_extract(raw_tags, '$.TrackNumber[1]'), json_extract(normalized_tags, '$.TrackTotal'), size_bytes, mtime_ns
		FROM library_tracks WHERE root_id = ? AND relative_path = ?`, roots[0].id, first.path).Scan(&rawTag, &normalized, &size, &mtime); err != nil {
		t.Fatal(err)
	}
	if rawTag != "2" || normalized != 7 || size != 12 || mtime != 42 {
		t.Fatalf("stored metadata = %q, %d, %d, %d", rawTag, normalized, size, mtime)
	}

	albums, err := storage.browse().Albums(ctx, 1, 0)
	if err != nil || len(albums) != 2 || albums[0].Title != "Together" || albums[1].Title != "Unsorted" || albums[0].TrackCount != 2 || !albums[0].HasCover {
		t.Fatalf("albums = %+v, %v", albums, err)
	}
	album, err := storage.browse().Album(ctx, albums[0].Id)
	if err != nil || len(album.Tracks) != 2 || album.Tracks[0].Title != "First" || album.Tracks[0].DurationMs != 2500 || album.Tracks[1].Title != "Second" {
		t.Fatalf("album = %+v, %v", album, err)
	}
	artists, err := storage.browse().Artists(ctx, 10, 0)
	if err != nil || len(artists) != 3 || artists[0].Name != "Ensemble" || artists[1].Name != "Guest" || artists[2].Name != "Soloist" {
		t.Fatalf("artists = %+v, %v", artists, err)
	}
	books, err := storage.browse().Books(ctx, 10, 0)
	if err != nil || len(books) != 2 || books[0].Title != "One Book" || books[1].Title != "Own Book" {
		t.Fatalf("books = %+v, %v", books, err)
	}
	multi, err := storage.browse().Book(ctx, books[0].Id)
	if err != nil || len(multi.Parts) != 2 || multi.Parts[0].Title != "First Part" || multi.Parts[1].Title != "Second Part" {
		t.Fatalf("multipart book = %+v, %v", multi, err)
	}
	single, err := storage.browse().Book(ctx, books[1].Id)
	if err != nil || len(single.Parts) != 1 || len(single.Parts[0].Chapters) != 2 || single.Parts[0].Chapters[1].StartMs != 1000 {
		t.Fatalf("single-file book = %+v, %v", single, err)
	}

	keep, err := storage.configure(ctx, configRoots[1:2])
	if err != nil || len(keep) != 1 || keep[0].id != roots[1].id {
		t.Fatalf("remaining roots: %+v, %v", keep, err)
	}
	remaining, err := storage.browse().Album(ctx, albums[0].Id)
	if err != nil || len(remaining.Tracks) != 1 || remaining.Tracks[0].Id != album.Tracks[1].Id {
		t.Fatalf("remaining album = %+v, %v", remaining, err)
	}
	if _, err := storage.browse().Book(ctx, books[0].Id); !errors.Is(err, errNotFound) {
		t.Fatalf("removed book: %v", err)
	}
	artists, err = storage.browse().Artists(ctx, 10, 0)
	if err != nil || len(artists) != 2 {
		t.Fatalf("remaining artists = %+v, %v", artists, err)
	}
	var matches int
	if err := storage.db.QueryRowContext(ctx, `SELECT count(*) FROM library_search WHERE library_search MATCH 'First'`).Scan(&matches); err != nil || matches != 0 {
		t.Fatalf("search index retained %d removed hits, error %v", matches, err)
	}
}

func TestStoreFailedWriteRollsBackBatch(t *testing.T) {
	storage := store{db: testDatabase(t)}
	ctx := t.Context()
	roots, err := storage.configure(ctx, []config.LibraryRoot{{Path: t.TempDir(), Kind: config.Music}})
	if err != nil {
		t.Fatal(err)
	}
	r := roots[0]
	if err := storage.applyBatch(ctx, r, 1, []fileChange{{file: indexedFile{path: "keep.mp3"}}}); err != nil {
		t.Fatal(err)
	}
	if _, err := storage.db.ExecContext(ctx, `CREATE TRIGGER fail_insert BEFORE INSERT ON library_tracks
		WHEN new.relative_path = 'second.mp3' BEGIN SELECT raise(ABORT, 'synthetic failure'); END`); err != nil {
		t.Fatal(err)
	}
	err = storage.applyBatch(ctx, r, 1, []fileChange{{file: indexedFile{path: "first.mp3"}}, {file: indexedFile{path: "second.mp3"}}})
	if err == nil {
		t.Fatal("expected apply to fail")
	}
	var count int
	var path string
	err = storage.db.QueryRowContext(ctx, `SELECT count(*), min(relative_path) FROM library_tracks WHERE root_id = ?`, r.id).Scan(&count, &path)
	if err != nil || path != "keep.mp3" || count != 1 {
		t.Fatalf("tracks after failed apply = %d, %q, %v", count, path, err)
	}
}
