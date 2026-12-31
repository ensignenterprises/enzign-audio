package media

import (
	"context"
	"os"
	"runtime"
	"testing"
)

func TestCacheBudgetAndReaders(t *testing.T) {
	dir := t.TempDir()
	s := New(nil, "")
	s.ConfigureCache(t.Context(), dir, 6)
	t.Cleanup(func() { _ = s.Close(context.Background()) })
	c := s.cache
	a := keyFor("a", Source{Codec: "alac", Stamp: "v1"})
	b := keyFor("b", Source{Codec: "wmav2", Stamp: "v1"})
	if needsConversion(Source{Codec: "mp3"}) || !needsConversion(Source{Codec: "alac"}) || !needsConversion(Source{Codec: "wmav2"}) {
		t.Fatal("only a codec that some app never plays is worth preparing")
	}
	put := func(k cacheKey) *recording {
		t.Helper()
		r := c.begin(k)
		if r == nil {
			t.Fatal("cannot start recording")
		}
		if _, err := r.Write([]byte("abc")); err != nil {
			t.Fatal(err)
		}
		return r
	}
	first := put(a)
	if _, ok := c.lookup(a, Source{}); ok || c.begin(a) != nil {
		t.Fatal("partial visible or duplicate writer")
	}
	first.finish(true)
	if _, ok := c.lookup(cacheKey{"a", "v2", 0}, Source{}); ok {
		t.Fatal("stale hit")
	}
	reader, ok := c.lookup(a, Source{})
	if !ok {
		t.Fatal("missing hit")
	}
	second := put(b)
	if _, err := second.Write([]byte("d")); err == nil || c.used != 3 {
		t.Fatal("evicted pinned reader or leaked partial")
	}
	_ = reader.File.Close()
	second = put(b)
	if _, err := second.Write([]byte("d")); err != nil {
		t.Fatal(err)
	}
	second.finish(true)
	if c.entries[a] != nil || c.used != 4 {
		t.Fatal("expected eviction")
	}
	// Windows names an open file. Closing the cache below removes it.
	putDir, err := os.ReadDir(dir)
	if err != nil || len(putDir) != 0 && runtime.GOOS != "windows" {
		t.Fatal("cache exposed a named file")
	}
	if err := s.Close(t.Context()); err != nil || c.used != 0 || c.begin(b) != nil {
		t.Fatal("cache remained open")
	}
	if putDir, err := os.ReadDir(dir); err != nil || len(putDir) != 0 {
		t.Fatal("a closed cache left a file behind")
	}
}

type blockingOpener struct{ started chan string }

func (b blockingOpener) OpenTrack(ctx context.Context, id string) (Source, error) {
	b.started <- id
	<-ctx.Done()
	return Source{}, ctx.Err()
}

func TestPrewarmReservesLiveCapacityAndStops(t *testing.T) {
	op := blockingOpener{make(chan string, 2)}
	s := New(op, "")
	s.ConfigureCache(t.Context(), t.TempDir(), 100)
	s.prewarm("one")
	<-op.started
	s.prewarm("two")
	if len(s.slots) != 0 || len(op.started) != 0 {
		t.Fatal("multiple preparations")
	}
	if err := s.Close(t.Context()); err != nil || len(s.slots) != 0 {
		t.Fatal("worker survived shutdown")
	}
	s.prewarm("three")
	if len(s.slots) != 0 {
		t.Fatal("started after shutdown")
	}
}

func TestSlowCopyDropsWithoutBlockingPlayback(t *testing.T) {
	l := &liveCopy{blocks: make(chan []byte, 1)}
	l.offer([]byte("first"))
	l.offer([]byte("overflow"))
	l.finish(true)
	if l.blocks != nil || l.success {
		t.Fatal("published a partial track")
	}
}
