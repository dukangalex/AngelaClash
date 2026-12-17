// Command clash_core is the c-shared entry point: it exports the C ABI
// consumed by the Android app via JNI (libclash_core.so). All logic lives
// in internal/core; this file is only the cgo boundary.
//
// ABI (see README.md for the full contract):
//
//	const char* clash_core_version(void);     // static, do not free
//	int clash_core_start(const char* config_path, const char* home_dir, int tun_fd);
//	int clash_core_stop(void);
//	int clash_core_is_running(void);          // 1/0
//	const char* clash_core_last_error(void);  // copy before next call, do not free
//	int clash_core_delay_test(const char* name, const char* url, int timeout_ms); // ms or -1
//	int clash_core_traffic(long long* up_bps, long long* down_bps); // 0 ok, -1 not running
package main

/*
#include <stdlib.h>
*/
import "C"

import (
	"sync"
	"unsafe"

	"io.chainbox.clash/core/internal/core"
)

var (
	versionCStr = C.CString(core.Version()) // intentionally never freed

	errMu   sync.Mutex
	errCStr *C.char
)

//export clash_core_version
func clash_core_version() *C.char { return versionCStr }

//export clash_core_start
func clash_core_start(configPath, homeDir *C.char, tunFd C.int) C.int {
	if configPath == nil || homeDir == nil {
		return C.int(core.CodeInvalidArg)
	}
	return C.int(core.Start(C.GoString(configPath), C.GoString(homeDir), int(tunFd)))
}

//export clash_core_stop
func clash_core_stop() C.int { return C.int(core.Stop()) }

//export clash_core_is_running
func clash_core_is_running() C.int {
	if core.IsRunning() {
		return 1
	}
	return 0
}

//export clash_core_last_error
func clash_core_last_error() *C.char {
	errMu.Lock()
	defer errMu.Unlock()
	if errCStr != nil {
		C.free(unsafe.Pointer(errCStr))
	}
	errCStr = C.CString(core.LastError())
	return errCStr
}

//export clash_core_delay_test
func clash_core_delay_test(name, url *C.char, timeoutMs C.int) C.int {
	if name == nil || url == nil {
		return -1
	}
	return C.int(core.DelayTest(C.GoString(name), C.GoString(url), int(timeoutMs)))
}

//export clash_core_traffic
func clash_core_traffic(upBps, downBps *C.longlong) C.int {
	if upBps == nil || downBps == nil {
		return -1
	}
	up, down, ok := core.Traffic()
	if !ok {
		return -1
	}
	*upBps = C.longlong(up)
	*downBps = C.longlong(down)
	return 0
}

func main() {}
