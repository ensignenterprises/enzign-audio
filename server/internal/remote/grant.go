package remote

import (
	"context"
	"sync"
)

// grants ties each authenticated request to its device's pairing, so
// revoking a device cancels its requests still in progress.
type grants struct {
	mu      sync.Mutex
	active  map[string]*grant
	revoked map[string]struct{} // device IDs are never reused
}

type grant struct {
	ctx    context.Context
	cancel context.CancelFunc
	refs   int
}

// acquire returns a context canceled when device id is revoked, already
// canceled if it was, and a release func to call when the request ends.
func (g *grants) acquire(id string) (context.Context, func()) {
	g.mu.Lock()
	defer g.mu.Unlock()
	if _, ok := g.revoked[id]; ok {
		ctx, cancel := context.WithCancel(context.Background())
		cancel()
		return ctx, func() {}
	}
	if g.active == nil {
		g.active = map[string]*grant{}
	}
	gr := g.active[id]
	if gr == nil {
		ctx, cancel := context.WithCancel(context.Background())
		gr = &grant{ctx: ctx, cancel: cancel}
		g.active[id] = gr
	}
	gr.refs++
	return gr.ctx, func() {
		g.mu.Lock()
		defer g.mu.Unlock()
		if gr.refs--; gr.refs == 0 && g.active[id] == gr {
			delete(g.active, id)
			gr.cancel()
		}
	}
}

// revoke cancels device id's requests and refuses later ones.
func (g *grants) revoke(id string) {
	g.mu.Lock()
	defer g.mu.Unlock()
	if g.revoked == nil {
		g.revoked = map[string]struct{}{}
	}
	g.revoked[id] = struct{}{}
	if gr := g.active[id]; gr != nil {
		delete(g.active, id)
		gr.cancel()
	}
}
