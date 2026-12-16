// Package core wraps the mihomo kernel (MetaCubeX/mihomo, GPL-3.0) behind a
// small lifecycle API used by the c-shared C ABI in the parent package and by
// the desktop smoke binary in cmd/smoke.
//
// TUN contract: the caller (Android VpnService) owns routing. When Start is
// given a TUN fd > 0, core dups the fd, forces tun.enable=true,
// tun.file-descriptor=<dup>, tun.auto-route=false and
// tun.auto-detect-interface=false, and takes ownership of the dup only; the
// caller's fd stays the caller's to close. All other tun fields (stack, mtu,
// dns-hijack, ...) come from the config file, falling back to mihomo
// defaults (stack=mips, dns-hijack=0.0.0.0:53). When tunFd <= 0 the TUN
// listener is forced off and the config's mixed-port (if any) is the entry.
package core

import (
	"context"
	"errors"
	"fmt"
	"os"
	"sync"
	"syscall"
	"time"

	C "github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/hub/executor"
	"github.com/metacubex/mihomo/listener"
	LC "github.com/metacubex/mihomo/listener/config"
	"github.com/metacubex/mihomo/tunnel"
)

// Error codes returned by Start/Stop; mirrored by the C ABI.
const (
	CodeOK             = 0
	CodeInvalidArg     = -1
	CodeAlreadyRunning = -2
	CodeConfig         = -3
	CodeTunStart       = -4
	CodeNotRunning     = -5
	CodeProxyNotFound  = -6
	CodeDelayFailed    = -7
)

// Version of this wrapper; the mihomo version is injected at build time via
// -ldflags -X github.com/metacubex/mihomo/constant.Version=<tag>.
const wrapperVersion = "0.1.0"

var (
	mu       sync.Mutex
	running  bool
	errMu    sync.Mutex
	lastErr  string
	versionS = fmt.Sprintf("clash_core %s (mihomo %s)", wrapperVersion, C.Version)
)

func Version() string { return versionS }

func LastError() string {
	errMu.Lock()
	defer errMu.Unlock()
	return lastErr
}

func setErr(err error) {
	errMu.Lock()
	defer errMu.Unlock()
	if err == nil {
		lastErr = ""
	} else {
		lastErr = err.Error()
	}
}

func IsRunning() bool {
	mu.Lock()
	defer mu.Unlock()
	return running
}

// Start loads configPath and applies it. homeDir is mihomo's working
// directory (cache.db, geo data); it is created if missing. tunFd > 0
// enables the TUN listener on a dup of that fd (see package contract);
// tunFd <= 0 runs without TUN (mixed-port mode). Start while already
// running fails with CodeAlreadyRunning; call Stop first.
func Start(configPath, homeDir string, tunFd int) int {
	mu.Lock()
	defer mu.Unlock()
	if running {
		setErr(errors.New("core already running; stop first"))
		return CodeAlreadyRunning
	}
	if configPath == "" || homeDir == "" {
		setErr(errors.New("config_path and home_dir must be non-empty"))
		return CodeInvalidArg
	}
	if err := os.MkdirAll(homeDir, 0o700); err != nil {
		setErr(fmt.Errorf("create home_dir: %w", err))
		return CodeConfig
	}
	C.SetHomeDir(homeDir)
	C.SetConfig(configPath)

	cfg, err := executor.ParseWithPath(configPath)
	if err != nil {
		setErr(fmt.Errorf("parse config: %w", err))
		return CodeConfig
	}

	if tunFd > 0 {
		dupFd, err := syscall.Dup(tunFd)
		if err != nil {
			setErr(fmt.Errorf("dup tun fd %d: %w", tunFd, err))
			return CodeTunStart
		}
		cfg.General.Tun.Enable = true
		cfg.General.Tun.FileDescriptor = dupFd
		// VpnService owns routes and interface selection on Android.
		cfg.General.Tun.AutoRoute = false
		cfg.General.Tun.AutoDetectInterface = false
		cfg.General.Tun.StrictRoute = false
	} else {
		cfg.General.Tun.Enable = false
		cfg.General.Tun.FileDescriptor = 0
	}

	executor.ApplyConfig(cfg, true)

	if tunFd > 0 && !listener.GetTunConf().Enable {
		// ReCreateTun swallows the start error into the log and records a
		// disabled LastTunConf; that is the detectable failure signal.
		shutdownLocked()
		setErr(errors.New("tun listener failed to start (see core log)"))
		return CodeTunStart
	}

	running = true
	setErr(nil)
	return CodeOK
}

// Stop shuts down TUN and all inbound listeners. Idempotent: stopping a
// stopped core returns CodeOK. The dup'd TUN fd is closed by mihomo; the
// caller's original fd is untouched.
func Stop() int {
	mu.Lock()
	defer mu.Unlock()
	if !running {
		return CodeOK
	}
	shutdownLocked()
	running = false
	setErr(nil)
	return CodeOK
}

func shutdownLocked() {
	// ReCreateTun with a disabled config also resets LastTunConf, so a
	// later Start with an identical config+fd is not mistaken for
	// "unchanged" and skipped (listener.ReCreateTun Equal check).
	listener.ReCreateTun(LC.Tun{Enable: false}, tunnel.Tunnel)
	listener.ReCreateMixed(0, tunnel.Tunnel)
	listener.ReCreateHTTP(0, tunnel.Tunnel)
	listener.ReCreateSocks(0, tunnel.Tunnel)
	listener.ReCreateRedir(0, tunnel.Tunnel)
	listener.ReCreateTProxy(0, tunnel.Tunnel)
	listener.PatchInboundListeners(nil, tunnel.Tunnel, true)
	listener.PatchTunnel(nil, tunnel.Tunnel)
	executor.Shutdown()
}

// DelayTest measures name (a proxy or group name from the running config)
// against url and returns milliseconds, or -1 with LastError set. For a
// group, mihomo tests through the group's current selection. timeoutMs
// <= 0 defaults to 5000. Safe to call concurrently with itself; it does
// not block Start/Stop beyond the running check.
func DelayTest(name, url string, timeoutMs int) int {
	if name == "" || url == "" {
		setErr(errors.New("name and url must be non-empty"))
		return -1
	}
	mu.Lock()
	isRunning := running
	mu.Unlock()
	if !isRunning {
		setErr(errors.New("core not running"))
		return -1
	}
	proxy, ok := tunnel.Proxies()[name]
	if !ok {
		setErr(fmt.Errorf("proxy or group %q not found", name))
		return -1
	}
	if timeoutMs <= 0 {
		timeoutMs = 5000
	}
	ctx, cancel := context.WithTimeout(context.Background(), time.Duration(timeoutMs)*time.Millisecond)
	defer cancel()
	delay, err := proxy.URLTest(ctx, url, nil)
	if err != nil {
		setErr(fmt.Errorf("delay test %q: %w", name, err))
		return -1
	}
	setErr(nil)
	return int(delay)
}
