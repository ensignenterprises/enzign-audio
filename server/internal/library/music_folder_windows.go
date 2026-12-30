package library

import "golang.org/x/sys/windows"

// musicFolder asks Windows, because people can move the folder to another
// drive or into OneDrive.
func musicFolder() (string, error) {
	return windows.KnownFolderPath(windows.FOLDERID_Music, windows.KF_FLAG_DEFAULT)
}
