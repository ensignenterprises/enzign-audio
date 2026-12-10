package app

import (
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/household"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/httpx"
)

func TestHouseholdAccessThroughGeneratedRouter(t *testing.T) {
	srv, database := newServer(t)
	base := srv.URL + APIBase
	householdRequest(t, http.MethodPost, base+"/profiles", "", "", http.StatusUnauthorized, nil)
	admin := firstAdminToken(t, database)
	var guest apigen.Profile
	householdRequest(t, http.MethodPost, base+"/profiles", admin, `{"displayName":"Fixture Guest","role":"member"}`, http.StatusCreated, &guest)
	guestToken, err := issueToken(t, household.New(database), guest.Id, "Fixture Phone")
	if err != nil {
		t.Fatal(err)
	}

	for _, route := range []struct{ method, path string }{
		{http.MethodGet, "/profiles"},
		{http.MethodPost, "/profiles"},
		{http.MethodPatch, "/profiles/" + guest.Id},
		{http.MethodDelete, "/profiles/" + guest.Id},
		{http.MethodGet, "/devices"},
		{http.MethodDelete, "/devices/unknown"},
		{http.MethodPost, "/library/scans?full=invalid"},
		{http.MethodPost, "/library/%73cans"},
	} {
		householdRequest(t, route.method, base+route.path, "", "", http.StatusUnauthorized, nil)
		householdRequest(t, route.method, base+route.path, guestToken, "", http.StatusForbidden, nil)
	}
	householdRequest(t, http.MethodGet, base+"/library/albums", "", "", http.StatusUnauthorized, nil)
	var albums apigen.LibraryAlbumPage
	householdRequest(t, http.MethodGet, base+"/library/albums", guestToken, "", http.StatusOK, &albums)
	if albums.Items == nil {
		t.Fatal("empty catalog has null items")
	}
	householdRequest(t, http.MethodGet, base+"/library/albums", "invalid", "", http.StatusUnauthorized, nil)

	householdRequest(t, http.MethodPatch, base+"/profiles/"+guest.Id, admin, `{"role":"admin"}`, http.StatusOK, &guest)
	householdRequest(t, http.MethodGet, base+"/profiles", guestToken, "", http.StatusOK, nil)
	householdRequest(t, http.MethodPatch, base+"/profiles/"+guest.Id, admin, `{"role":"member"}`, http.StatusOK, &guest)
	householdRequest(t, http.MethodGet, base+"/profiles", guestToken, "", http.StatusForbidden, nil)
}

func TestHouseholdManagementThroughGeneratedRouter(t *testing.T) {
	srv, database := newServer(t)
	base := srv.URL + APIBase
	admin := firstAdminToken(t, database)
	var profiles apigen.ProfileList
	householdRequest(t, http.MethodGet, base+"/profiles", admin, "", http.StatusOK, &profiles)
	if len(profiles.Items) != 1 || profiles.Items[0].Role != apigen.Admin {
		t.Fatalf("profiles = %+v", profiles.Items)
	}
	adminURL := base + "/profiles/" + profiles.Items[0].Id
	householdRequest(t, http.MethodDelete, adminURL, admin, "", http.StatusConflict, nil)
	householdRequest(t, http.MethodPatch, adminURL, admin, `{"role":"member"}`, http.StatusConflict, nil)
	var renamed apigen.Profile
	householdRequest(t, http.MethodPatch, adminURL, admin, `{"displayName":"Renamed Admin"}`, http.StatusOK, &renamed)
	if renamed.DisplayName != "Renamed Admin" || renamed.Role != apigen.Admin {
		t.Fatalf("renamed admin = %+v", renamed)
	}
	householdRequest(t, http.MethodPatch, adminURL, admin, `{}`, http.StatusBadRequest, nil)
	householdRequest(t, http.MethodPost, base+"/profiles", admin, `{"displayName":"Fixture","role":"owner"}`, http.StatusBadRequest, nil)
	householdRequest(t, http.MethodDelete, base+"/profiles/unknown", admin, "", http.StatusNotFound, nil)

	var member apigen.Profile
	householdRequest(t, http.MethodPost, base+"/profiles", admin, `{"displayName":"Fixture Member","role":"member"}`, http.StatusCreated, &member)
	identities := household.New(database)
	phone, err := issueToken(t, identities, member.Id, "Fixture Phone")
	if err != nil {
		t.Fatal(err)
	}
	tablet, err := issueToken(t, identities, member.Id, "Fixture Tablet")
	if err != nil {
		t.Fatal(err)
	}
	householdRequest(t, http.MethodGet, base+"/library/books", phone, "", http.StatusOK, nil)
	householdRequest(t, http.MethodGet, base+"/library/books", tablet, "", http.StatusOK, nil)

	var devices apigen.DeviceList
	householdRequest(t, http.MethodGet, base+"/devices", admin, "", http.StatusOK, &devices)
	phoneID, _, _ := strings.Cut(phone, ".")
	if len(devices.Items) != 3 || devices.Items[1].Id != phoneID || devices.Items[1].ProfileId != member.Id ||
		devices.Items[1].LastSeenAt == nil || devices.Items[1].RevokedAt != nil {
		t.Fatalf("devices = %+v", devices.Items)
	}
	phoneURL := base + "/devices/" + phoneID
	householdRequest(t, http.MethodDelete, phoneURL, admin, "", http.StatusNoContent, nil)
	householdRequest(t, http.MethodDelete, phoneURL, admin, "", http.StatusNoContent, nil)
	householdRequest(t, http.MethodGet, base+"/library/books", phone, "", http.StatusUnauthorized, nil)
	householdRequest(t, http.MethodGet, base+"/devices", admin, "", http.StatusOK, &devices)
	if len(devices.Items) != 3 || devices.Items[1].RevokedAt == nil {
		t.Fatalf("devices after revocation = %+v", devices.Items)
	}
	householdRequest(t, http.MethodDelete, base+"/profiles/"+member.Id, admin, "", http.StatusNoContent, nil)
	householdRequest(t, http.MethodGet, base+"/library/books", tablet, "", http.StatusUnauthorized, nil)
	householdRequest(t, http.MethodGet, base+"/devices", admin, "", http.StatusOK, &devices)
	if len(devices.Items) != 1 || devices.Items[0].ProfileId != renamed.Id {
		t.Fatalf("devices after deleting profile = %+v", devices.Items)
	}
}

func TestAuthenticatedRequestProfile(t *testing.T) {
	_, database := newServer(t)
	token := firstAdminToken(t, database)
	mux := http.NewServeMux()
	mux.HandleFunc("GET "+APIBase+"/fixture", func(w http.ResponseWriter, r *http.Request) {
		profile, ok := httpx.ProfileFromContext(r.Context())
		if !ok || profile.DisplayName != "Fixture Admin" || profile.Role != apigen.Admin || profile.Id == "" {
			t.Errorf("request context profile = %+v, present = %v", profile, ok)
		}
		w.WriteHeader(http.StatusNoContent)
	})
	handler := authorize(mux, household.New(database))
	req := httptest.NewRequestWithContext(t.Context(), http.MethodGet, APIBase+"/fixture", nil)
	req.Header.Set("Authorization", "bEaReR  "+token)
	w := httptest.NewRecorder()
	handler.ServeHTTP(w, req)
	if w.Code != http.StatusNoContent {
		t.Fatalf("context test response = %d", w.Code)
	}
	req.Header.Add("Authorization", "Bearer "+token)
	w = httptest.NewRecorder()
	handler.ServeHTTP(w, req)
	if w.Code != http.StatusUnauthorized {
		t.Fatalf("duplicate credentials response = %d", w.Code)
	}
}

func householdRequest(t *testing.T, method, url, token, body string, status int, into any) {
	t.Helper()
	req, err := http.NewRequestWithContext(t.Context(), method, url, strings.NewReader(body))
	if err != nil {
		t.Fatal(err)
	}
	if token != "" {
		req.Header.Set("Authorization", "Bearer "+token)
	}
	if body != "" {
		req.Header.Set("Content-Type", "application/json")
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = resp.Body.Close() }()
	data, err := io.ReadAll(resp.Body)
	if err != nil {
		t.Fatal(err)
	}
	if token != "" && strings.Contains(string(data), token) {
		t.Fatal("API response exposed the requesting device credential")
	}
	if resp.StatusCode != status {
		t.Fatalf("%s %s: status %d, want %d", method, url, resp.StatusCode, status)
	}
	if status >= 400 {
		var problem apigen.Problem
		if err := json.Unmarshal(data, &problem); err != nil || problem.Status != status || resp.Header.Get("Content-Type") != "application/problem+json" {
			t.Fatalf("%s %s: invalid problem response %+v, %v", method, url, problem, err)
		}
	}
	if status == http.StatusUnauthorized && resp.Header.Get("WWW-Authenticate") != "Bearer" {
		t.Fatal("401 response is missing its Bearer challenge")
	}
	if into != nil {
		if err := json.Unmarshal(data, into); err != nil {
			t.Fatal(err)
		}
	}
}

// Request bodies are bounded before the generated decoder buffers them.
func TestOversizedRequestBodyIsRejected(t *testing.T) {
	srv, database := newServer(t)
	admin := firstAdminToken(t, database)
	huge := `{"displayName":"` + strings.Repeat("x", 70*1024) + `","role":"member"}`
	householdRequest(t, http.MethodPost, srv.URL+APIBase+"/profiles", admin, huge, http.StatusRequestEntityTooLarge, nil)
}
