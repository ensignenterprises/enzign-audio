package app

import (
	"bytes"
	"context"
	"errors"
	"io"
	"net/http"
	"strings"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/household"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/httpx"
)

func authorize(mux *http.ServeMux, identities *household.Service) http.Handler {
	next := httpx.ProblemOnUnmatched(mux)
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		_, pattern := mux.Handler(r)
		path := r.URL.Path
		public := pattern == "GET "+APIBase+"/system/health" || pattern == "GET "+APIBase+"/system/info" ||
			(pattern == "" && (path == APIBase+"/system/health" || path == APIBase+"/system/info"))
		if public || (path != APIBase && !strings.HasPrefix(path, APIBase+"/")) {
			next.ServeHTTP(w, r)
			return
		}

		values := r.Header.Values("Authorization")
		if len(values) != 1 {
			writeUnauthorized(w)
			return
		}
		scheme, token, _ := strings.Cut(values[0], " ")
		token = strings.TrimLeft(token, " ") // RFC 6750 permits multiple spaces.
		if !strings.EqualFold(scheme, "Bearer") || token == "" {
			writeUnauthorized(w)
			return
		}
		identity, err := identities.Authenticate(r.Context(), token)
		if _, ok := errors.AsType[household.InvalidCredential](err); ok {
			writeUnauthorized(w)
			return
		}
		if err != nil {
			httpx.InternalError(w, r, err)
			return
		}
		if adminRoute(pattern) && identity.Role != apigen.Admin {
			httpx.WriteProblem(w, httpx.NewProblem(http.StatusForbidden, "", ""))
			return
		}
		ctx := identity.WithContext(r.Context())
		authenticated := r.WithContext(httpx.WithProfile(ctx, identity.Profile))
		// Every API body is small JSON, so bound all of them, not a list of
		// routes that a new operation could be left out of.
		if r.Method != http.MethodGet && r.Method != http.MethodHead && !limitJSONBody(w, authenticated) {
			return
		}
		defer func() { r.Pattern = authenticated.Pattern }()
		next.ServeHTTP(w, authenticated)
	})
}

// maxJSONBody bounds API request bodies. Media uploads, if they ever exist,
// need their own route and limit.
const maxJSONBody = 64 * 1024

func limitJSONBody(w http.ResponseWriter, r *http.Request) bool {
	if r.ContentLength > maxJSONBody {
		httpx.WriteProblem(w, httpx.NewProblem(http.StatusRequestEntityTooLarge, "", ""))
		return false
	}
	if r.Body == nil || r.Body == http.NoBody {
		return true
	}
	// The generated decoder reads one JSON value and may leave trailing bytes
	// unread. Bound the entire body before an operation can change state.
	body, err := io.ReadAll(http.MaxBytesReader(w, r.Body, maxJSONBody))
	if err != nil {
		httpx.BadRequest(w, r, err)
		return false
	}
	r.Body = io.NopCloser(bytes.NewReader(body))
	return true
}

func (a api) StartLibraryScan(ctx context.Context, req apigen.StartLibraryScanRequestObject) (apigen.StartLibraryScanResponseObject, error) {
	var response apigen.StartLibraryScanResponseObject
	err := a.identities.WithAdmin(ctx, func() error {
		var err error
		response, err = a.HTTPHandlers.StartLibraryScan(ctx, req)
		return err
	})
	return response, err
}

func handlerError(w http.ResponseWriter, r *http.Request, err error) {
	if _, denied := errors.AsType[household.AdminRequired](err); denied {
		httpx.WriteProblem(w, httpx.NewProblem(http.StatusForbidden, "", ""))
		return
	}
	httpx.InternalError(w, r, err)
}

// New routes require a profile by default. Add admin-only routes here using
// the generated mux's "METHOD /api/v1/path" pattern.
func adminRoute(pattern string) bool {
	switch pattern {
	case "POST " + APIBase + "/library/scans",
		"GET " + APIBase + "/profiles",
		"POST " + APIBase + "/profiles",
		"PATCH " + APIBase + "/profiles/{profileId}",
		"DELETE " + APIBase + "/profiles/{profileId}",
		"GET " + APIBase + "/devices",
		"DELETE " + APIBase + "/devices/{deviceId}":
		return true
	}
	return false
}

func writeUnauthorized(w http.ResponseWriter) {
	w.Header().Set("WWW-Authenticate", "Bearer")
	httpx.WriteProblem(w, httpx.NewProblem(http.StatusUnauthorized, "", ""))
}
