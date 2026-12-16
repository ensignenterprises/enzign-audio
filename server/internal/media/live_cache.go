package media

import "bytes"

// Keep the encoder and the network independent of cache I/O. At most two
// writers can be outstanding, even if a volume stops responding entirely.
type liveCopy struct {
	blocks  chan []byte
	success bool
}

func (c *audioCache) capture(key cacheKey) *liveCopy {
	if c == nil || key.id == "" {
		return nil
	}
	select {
	case c.writers <- struct{}{}:
	default:
		return nil
	}
	blocks := make(chan []byte, 16)
	copyOut := &liveCopy{blocks: blocks}
	go func() {
		defer func() { <-c.writers }()
		r := c.begin(key)
		if r == nil {
			return
		}
		defer r.finish(false)
		for p := range blocks {
			if _, err := r.Write(p); err != nil {
				return
			}
		}
		r.finish(copyOut.success)
	}()
	return copyOut
}

func (l *liveCopy) offer(p []byte) {
	if l == nil || l.blocks == nil {
		return
	}
	select {
	case l.blocks <- bytes.Clone(p):
	default:
		l.finish(false)
	}
}

func (l *liveCopy) finish(ok bool) {
	if l != nil && l.blocks != nil {
		l.success = ok
		close(l.blocks)
		l.blocks = nil
	}
}
