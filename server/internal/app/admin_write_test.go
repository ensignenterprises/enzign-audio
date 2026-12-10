package app

import (
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/household"
)

func TestAdminWritesRecheckAccessAfterReadingBody(t *testing.T) {
	srv, database := newServer(t)
	base := srv.URL + APIBase
	admin := firstAdminToken(t, database)
	var actor apigen.Profile
	householdRequest(t, http.MethodPost, base+"/profiles", admin, `{"displayName":"Fixture Editor","role":"admin"}`, http.StatusCreated, &actor)
	token, err := issueToken(t, household.New(database), actor.Id, "Fixture Editor Device")
	if err != nil {
		t.Fatal(err)
	}
	deviceID, _, _ := strings.Cut(token, ".")
	profilePath := "/profiles/" + actor.Id

	assertForbidden := func(method, path, body string, beforeRead func()) {
		t.Helper()
		req := httptest.NewRequestWithContext(t.Context(), method, APIBase+path, &deferredBody{
			Reader: strings.NewReader(body),
			before: beforeRead,
		})
		req.Header.Set("Authorization", "Bearer "+token)
		req.Header.Set("Content-Type", "application/json")
		w := httptest.NewRecorder()
		srv.Config.Handler.ServeHTTP(w, req)
		if w.Code != http.StatusForbidden || w.Header().Get("Content-Type") != "application/problem+json" {
			t.Fatalf("%s %s = %d, want a 403 problem", method, path, w.Code)
		}
	}

	assertForbidden(http.MethodPatch, profilePath, `{"role":"admin"}`, func() {
		householdRequest(t, http.MethodPatch, base+profilePath, admin, `{"role":"member"}`, http.StatusOK, nil)
	})
	householdRequest(t, http.MethodGet, base+"/profiles", token, "", http.StatusForbidden, nil)
	householdRequest(t, http.MethodPatch, base+profilePath, admin, `{"role":"admin"}`, http.StatusOK, nil)

	assertForbidden(http.MethodPost, "/profiles", `{"displayName":"Fixture Extra","role":"admin"}`, func() {
		householdRequest(t, http.MethodDelete, base+"/devices/"+deviceID, admin, "", http.StatusNoContent, nil)
	})
	var profiles apigen.ProfileList
	householdRequest(t, http.MethodGet, base+"/profiles", admin, "", http.StatusOK, &profiles)
	if len(profiles.Items) != 2 {
		t.Fatal("a profile was created after the actor's credential was revoked")
	}
}

type deferredBody struct {
	io.Reader
	before func()
}

func (b *deferredBody) Read(p []byte) (int, error) {
	if b.before != nil {
		b.before()
		b.before = nil
	}
	return b.Reader.Read(p)
}

func TestAdminChangesKeepAnActiveAdminDevice(t *testing.T) {
	srv, database := newServer(t)
	base := srv.URL + APIBase
	admin := firstAdminToken(t, database)
	service := household.New(database)
	first, err := service.Authenticate(t.Context(), admin)
	if err != nil {
		t.Fatal(err)
	}
	var second apigen.Profile
	householdRequest(t, http.MethodPost, base+"/profiles", admin, `{"displayName":"Fixture Backup","role":"admin"}`, http.StatusCreated, &second)
	firstDeviceID, _, _ := strings.Cut(admin, ".")
	firstDevice := base + "/devices/" + firstDeviceID
	firstProfile := base + "/profiles/" + first.Id

	householdRequest(t, http.MethodDelete, firstDevice, admin, "", http.StatusConflict, nil)
	householdRequest(t, http.MethodDelete, firstProfile, admin, "", http.StatusConflict, nil)
	householdRequest(t, http.MethodPatch, firstProfile, admin, `{"role":"member"}`, http.StatusConflict, nil)

	backup, err := issueToken(t, service, second.Id, "Fixture Backup Device")
	if err != nil {
		t.Fatal(err)
	}
	householdRequest(t, http.MethodDelete, firstDevice, backup, "", http.StatusNoContent, nil)
	householdRequest(t, http.MethodGet, base+"/profiles", admin, "", http.StatusUnauthorized, nil)
	householdRequest(t, http.MethodPatch, firstProfile, backup, `{"role":"member"}`, http.StatusOK, nil)
	householdRequest(t, http.MethodDelete, firstProfile, backup, "", http.StatusNoContent, nil)
}

func TestAuthenticatedReadCompletesWhileSQLiteWriterIsBusy(t *testing.T) {
	srv, database := newServer(t)
	token := firstAdminToken(t, database)
	tx, err := database.BeginTx(t.Context(), nil)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = tx.Rollback() }()

	req := httptest.NewRequestWithContext(t.Context(), http.MethodGet, APIBase+"/library/albums", nil)
	req.Header.Set("Authorization", "Bearer "+token)
	finished := make(chan int, 1)
	go func() {
		w := httptest.NewRecorder()
		srv.Config.Handler.ServeHTTP(w, req)
		finished <- w.Code
	}()

	select {
	case status := <-finished:
		if status != http.StatusOK {
			t.Fatalf("authenticated read under writer lock returned %d", status)
		}
	case <-time.After(time.Second):
		t.Fatal("authenticated read waited for the SQLite writer lock")
	}
}
