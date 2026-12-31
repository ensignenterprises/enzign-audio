package privatedir

import (
	"errors"
	"fmt"
	"io/fs"
	"os"
	"unsafe"

	"golang.org/x/sys/windows"
)

// private is an access list of its own (protected from inherited entries):
// full access for the system, the administrators and this user, passed on to
// files and folders inside.
func private() (*windows.SECURITY_DESCRIPTOR, error) {
	user, err := windows.GetCurrentProcessToken().GetTokenUser()
	if err != nil {
		return nil, fmt.Errorf("find the signed-in user: %w", err)
	}
	return windows.SecurityDescriptorFromString("D:P(A;OICI;FA;;;SY)(A;OICI;FA;;;BA)(A;OICI;FA;;;" + user.User.Sid.String() + ")")
}

func create(path string) error {
	descriptor, err := private()
	if err != nil {
		return err
	}
	name, err := windows.UTF16PtrFromString(path)
	if err != nil {
		return err
	}
	attributes := &windows.SecurityAttributes{SecurityDescriptor: descriptor}
	attributes.Length = uint32(unsafe.Sizeof(*attributes))
	if err := windows.CreateDirectory(name, attributes); err != nil {
		return &fs.PathError{Op: "mkdir", Path: path, Err: err}
	}
	return nil
}

// renew replaces an empty folder with a private one. Changing the folder that
// is there would leave its owner the right to change it back.
func renew(path string) error {
	info, err := os.Lstat(path)
	if err != nil {
		return err
	}
	if !info.IsDir() {
		return errors.New("this folder is a link to another one; choose that one instead")
	}
	if err := os.Remove(path); err != nil { // which fails once it has a file in it
		return fmt.Errorf("make the empty folder private: %w", err)
	}
	return create(path)
}
