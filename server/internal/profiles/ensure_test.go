package profiles

import (
	"errors"
	"testing"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

func TestEnsureTxCreatesReusesAndNeverDemotes(t *testing.T) {
	service, database := openService(t)
	ctx := t.Context()
	inTx := func(fn func(*db.Tx) error) error {
		tx, err := database.BeginTx(ctx, nil)
		if err != nil {
			return err
		}
		defer func() { _ = tx.Rollback() }()
		if err := fn(tx); err != nil {
			return err
		}
		return tx.Commit()
	}

	err := inTx(func(tx *db.Tx) error {
		_, _, err := EnsureTx(ctx, tx, "Mom", Member, time.UnixMilli(5))
		return err
	})
	if !errors.Is(err, ErrAdminRequired) {
		t.Fatalf("member before any admin: err = %v, want ErrAdminRequired", err)
	}
	owner, err := service.Create(ctx, "Owner", Admin)
	if err != nil {
		t.Fatal(err)
	}
	kid, err := service.Create(ctx, "Kid", Member)
	if err != nil {
		t.Fatal(err)
	}

	var mom, again, promoted, kept Profile
	var created, createdAgain bool
	err = inTx(func(tx *db.Tx) error {
		var err error
		if mom, created, err = EnsureTx(ctx, tx, " Mom ", Member, time.UnixMilli(5)); err != nil {
			return err
		}
		if again, createdAgain, err = EnsureTx(ctx, tx, "MOM", Member, time.UnixMilli(9)); err != nil {
			return err
		}
		if promoted, _, err = EnsureTx(ctx, tx, "kid", Admin, time.Now()); err != nil {
			return err
		}
		kept, _, err = EnsureTx(ctx, tx, "owner", Member, time.Now())
		return err
	})
	if err != nil {
		t.Fatal(err)
	}
	if !created || mom.DisplayName != "Mom" || mom.Role != Member || mom.CreatedAt.UnixMilli() != 5 {
		t.Errorf("created = %v, %+v; want a new member Mom created at 5 ms", created, mom)
	}
	if createdAgain || again.ID != mom.ID {
		t.Errorf("MOM created a second profile: %+v", again)
	}
	if promoted.ID != kid.ID || promoted.Role != Admin {
		t.Errorf("kid = %+v, want promoted to admin", promoted)
	}
	if kept.ID != owner.ID || kept.Role != Admin {
		t.Errorf("owner = %+v, want still admin", kept)
	}

	err = inTx(func(tx *db.Tx) error {
		_, _, err := EnsureTx(ctx, tx, "bad\x00name", Admin, time.Now())
		return err
	})
	if !errors.Is(err, ErrInvalidName) {
		t.Errorf("invalid name: err = %v, want ErrInvalidName", err)
	}
}
