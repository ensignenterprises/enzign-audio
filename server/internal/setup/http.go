package setup

import (
	"context"
	"errors"
	"net/http"
	"path/filepath"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/httpx"
)

// PageHandlers implements the setup operations of the generated API.
type PageHandlers struct{ svc *Service }

// NewHandlers returns HTTP handlers backed by svc.
func NewHandlers(svc *Service) *PageHandlers { return &PageHandlers{svc: svc} }

var problems = map[Error]struct {
	status int
	slug   string
}{
	errLocalOnly:   {http.StatusForbidden, "local-admin-required"},
	errFixed:       {http.StatusConflict, "setting-managed"},
	errRelay:       {http.StatusBadRequest, "invalid-relay"},
	errFolder:      {http.StatusBadRequest, "folder-unavailable"},
	errBackingUp:   {http.StatusConflict, "backup-running"},
	errUnavailable: {http.StatusServiceUnavailable, "setup-page-unavailable"},
}

// problemFor maps a setup error to a client-safe problem.
func problemFor(err error) (apigen.Problem, bool) {
	e, ok := errors.AsType[Error](err)
	if !ok {
		return apigen.Problem{}, false
	}
	m := problems[e]
	p := httpx.NewProblem(m.status, "https://github.com/ensignenterprises/enzign-audio/problems/"+m.slug, "")
	detail := string(e)
	p.Detail = &detail
	return p, true
}

func wrap(p apigen.Problem) apigen.SetupProblemApplicationProblemPlusJSONResponse {
	return apigen.SetupProblemApplicationProblemPlusJSONResponse(p)
}

func (s *Service) state(ctx context.Context) (apigen.ServerSetup, error) {
	if err := requireLocal(ctx); err != nil {
		return apigen.ServerSetup{}, err
	}
	tracks, scanning, err := s.host.Library.Summary(ctx)
	if err != nil {
		return apigen.ServerSetup{}, err
	}
	moved, err := s.host.HomeMoved(ctx)
	if err != nil {
		return apigen.ServerSetup{}, err
	}
	home, reachable := s.host.HomeAddress()
	now := s.Settings()
	out := apigen.ServerSetup{
		CanKeepAwake: s.host.CanKeepAwake, HomeAddress: reachable, HomeMoved: &moved, Tracks: tracks, Scanning: scanning, Managed: managed(s.fixed),
		Settings: apigen.ServerSettings{
			AwayFromHome: now.AwayFromHome, MemberUploads: now.MemberUploads,
			KeepAwake: now.KeepAwake, Finished: now.Finished,
		},
	}
	if now.Relay.Host != "" {
		derp, stun := int(now.Relay.DERPPort), int(now.Relay.STUNPort)
		out.Settings.Relay = &apigen.ServerRelay{Host: now.Relay.Host, DerpPort: &derp, StunPort: &stun}
	}
	if reachable {
		out.HomeOrigin = &home
	}
	if now.EbookFolder != "" {
		out.Settings.EbookFolder = &now.EbookFolder
	}
	if music := s.host.Library.SuggestedMusic(); music != "" {
		out.MusicFolder = &music
	}
	path, made, err := db.LatestBackup(s.dataDir)
	if err == nil && path != "" {
		if path, err = filepath.Abs(path); err == nil {
			out.Backup = &apigen.ServerBackup{Path: path, CreatedAt: made}
		}
	}
	return out, err
}

func managed(fixed config.Fixed) []apigen.ServerSettingName {
	out := []apigen.ServerSettingName{}
	for _, setting := range []struct {
		name  apigen.ServerSettingName
		fixed bool
	}{
		{apigen.AwayFromHome, fixed.Remote}, {apigen.Relay, fixed.Relay},
		{apigen.MemberUploads, fixed.MemberUploads}, {apigen.EbookFolder, fixed.EbookDir},
	} {
		if setting.fixed {
			out = append(out, setting.name)
		}
	}
	return out
}

// GetServerSetup returns what the setup page shows.
func (h *PageHandlers) GetServerSetup(ctx context.Context, _ apigen.GetServerSetupRequestObject) (apigen.GetServerSetupResponseObject, error) {
	state, err := h.svc.state(ctx)
	if p, ok := problemFor(err); ok {
		return apigen.GetServerSetup403ApplicationProblemPlusJSONResponse{SetupProblemApplicationProblemPlusJSONResponse: wrap(p)}, nil
	}
	return apigen.GetServerSetup200JSONResponse(state), err
}

// ChangeServerSetup changes settings and returns the new state.
func (h *PageHandlers) ChangeServerSetup(ctx context.Context, req apigen.ChangeServerSetupRequestObject) (apigen.ChangeServerSetupResponseObject, error) {
	err := h.svc.change(ctx, *req.Body)
	if p, ok := problemFor(err); ok {
		switch p.Status {
		case http.StatusBadRequest:
			return apigen.ChangeServerSetup400ApplicationProblemPlusJSONResponse{SetupProblemApplicationProblemPlusJSONResponse: wrap(p)}, nil
		case http.StatusConflict:
			return apigen.ChangeServerSetup409ApplicationProblemPlusJSONResponse(p), nil
		default:
			return apigen.ChangeServerSetup403ApplicationProblemPlusJSONResponse(p), nil
		}
	}
	if err != nil {
		return nil, err
	}
	state, err := h.svc.state(ctx)
	return apigen.ChangeServerSetup200JSONResponse(state), err
}

// BackUpServer copies the database.
func (h *PageHandlers) BackUpServer(ctx context.Context, _ apigen.BackUpServerRequestObject) (apigen.BackUpServerResponseObject, error) {
	backup, err := h.svc.backUp(ctx, time.Now())
	if p, ok := problemFor(err); ok {
		if p.Status == http.StatusConflict {
			return apigen.BackUpServer409ApplicationProblemPlusJSONResponse(p), nil
		}
		return apigen.BackUpServer403ApplicationProblemPlusJSONResponse{SetupProblemApplicationProblemPlusJSONResponse: wrap(p)}, nil
	}
	return apigen.BackUpServer201JSONResponse(backup), err
}

// CreateSetupCode opens the setup page once.
func (h *PageHandlers) CreateSetupCode(ctx context.Context, _ apigen.CreateSetupCodeRequestObject) (apigen.CreateSetupCodeResponseObject, error) {
	if err := requireLocal(ctx); err != nil {
		p, _ := problemFor(err)
		return apigen.CreateSetupCode403ApplicationProblemPlusJSONResponse{SetupProblemApplicationProblemPlusJSONResponse: wrap(p)}, nil
	}
	if h.svc.page == nil {
		p, _ := problemFor(errUnavailable)
		return apigen.CreateSetupCode503ApplicationProblemPlusJSONResponse(p), nil
	}
	url, expires, err := h.svc.page.NewCode(time.Now())
	if err != nil {
		h.svc.log.Warn("the setup page can't start", "error", err)
		p, _ := problemFor(errUnavailable)
		return apigen.CreateSetupCode503ApplicationProblemPlusJSONResponse(p), nil
	}
	return apigen.CreateSetupCode201JSONResponse{Url: url, ExpiresAt: expires}, nil
}
