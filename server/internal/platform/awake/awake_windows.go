package awake

import (
	"runtime"
	"sync"

	"golang.org/x/sys/windows"
)

// Supported says whether Keep does anything on this system.
const Supported = true

const (
	continuous     = 0x80000000 // ES_CONTINUOUS
	systemRequired = 0x00000001 // ES_SYSTEM_REQUIRED
)

var (
	setState = windows.NewLazySystemDLL("kernel32.dll").NewProc("SetThreadExecutionState")
	start    sync.Once
	requests = make(chan bool)
)

// Keep asks Windows not to sleep, or takes that back. Windows ties the
// request to one thread and drops it when the server ends.
func Keep(on bool) {
	start.Do(func() {
		go func() {
			runtime.LockOSThread()
			for on := range requests {
				state := uintptr(continuous)
				if on {
					state |= systemRequired
				}
				_, _, _ = setState.Call(state)
			}
		}()
	})
	requests <- on
}
