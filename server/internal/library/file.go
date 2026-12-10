package library

import (
	"crypto/sha256"
	"encoding/binary"
	"encoding/hex"
	"io/fs"
	"os"
	"time"
)

func fileFingerprint(info fs.FileInfo) fingerprint {
	identity, ctime := changeToken(info)
	return fingerprint{size: info.Size(), mtime: info.ModTime().UnixNano(), ctime: ctime, identity: identity}
}

const fingerprintSampleSize = 64 * 1024

func fingerprintContent(file *os.File, size int64, duration time.Duration) (string, error) {
	hash := sha256.New()
	header := binary.LittleEndian.AppendUint64(nil, uint64(size)) // #nosec G115 -- regular file sizes are nonnegative.
	header = binary.LittleEndian.AppendUint64(header, uint64(max(0, duration)))
	_, _ = hash.Write(header)
	buf := make([]byte, min(size, fingerprintSampleSize))
	if len(buf) > 0 {
		if _, err := file.ReadAt(buf, 0); err != nil {
			return "", err
		}
		_, _ = hash.Write(buf)
	}
	if size > fingerprintSampleSize {
		if _, err := file.ReadAt(buf, size-fingerprintSampleSize); err != nil {
			return "", err
		}
		_, _ = hash.Write(buf)
	}
	return hex.EncodeToString(hash.Sum(nil)), nil
}

func sameFile(before fs.FileInfo, after fs.FileInfo, fp fingerprint) bool {
	return after.Mode().IsRegular() && os.SameFile(before, after) && fileFingerprint(after) == fp
}
