//go:build unix

package worker

import (
	"fmt"
	"os"
	"syscall"
)

func diskUsage(path string) (freeBytes int64, totalBytes int64, err error) {
	var st syscall.Statfs_t
	if err := syscall.Statfs(path, &st); err != nil {
		return 0, 0, err
	}
	bsize := uint64(st.Bsize)
	freeBytes = int64(st.Bavail * bsize)
	totalBytes = int64(st.Blocks * bsize)
	return freeBytes, totalBytes, nil
}

// verifyExternalMount checks that requireMount exists and is on a different filesystem
// than root "/", preventing accidental writes to internal flash/tmpfs if a USB drive disconnects.
func verifyExternalMount(mountPath string) error {
	if mountPath == "" {
		return nil
	}
	mInfo, err := os.Stat(mountPath)
	if err != nil {
		return fmt.Errorf("mount path %s unavailable: %w", mountPath, err)
	}
	if !mInfo.IsDir() {
		return fmt.Errorf("mount path %s is not a directory", mountPath)
	}
	rInfo, err := os.Stat("/")
	if err != nil {
		return nil
	}
	mStat, ok1 := mInfo.Sys().(*syscall.Stat_t)
	rStat, ok2 := rInfo.Sys().(*syscall.Stat_t)
	if ok1 && ok2 && mStat.Dev == rStat.Dev {
		return fmt.Errorf("external drive not mounted at %s (shares root filesystem)", mountPath)
	}
	return nil
}
