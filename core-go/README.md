# core-go — libclash_core.so

Go c-shared wrapper around the mihomo kernel for AngelaClash. Produces
`libclash_core.so` for `arm64-v8a` and `x86_64` in
`../app/src/main/jniLibs/`. The app loads it with
`System.loadLibrary("clash_core")` and calls the C ABI below through JNI.

- Kernel: MetaCubeX/mihomo **v1.19.35** (GPL-3.0; see NOTICE), pinned by
  `go.mod` `replace` to the local audited clone at
  `../../rust-rule-match/mihomo-src` (git describe = `v1.19.35`). Dropping
  the replace builds against the published module of the same version.
- Build tags: `foss with_gvisor cmfa` (same as ClashMetaForAndroid's core
  build). `cmfa` is load-bearing on Android: without it, sing-tun tries to
  read `/data/system/packages.xml` for its package manager, the app sandbox
  denies it, and the TUN listener fails to start. Default TUN stack stays
  mihomo's default, `mips`. In TUN mode the wrapper also pins MTU 9000,
  inet4 `172.19.0.1/30`, inet6 `fdfe:dcba:9876::1/126` and dns-hijack
  `any:53` to match the VpnService builder, and mirrors the core log to
  `<home_dir>/core.log` (sandbox only, may contain node names) so TUN
  failures report the real reason.
- Wrapper logic: `internal/core` (pure Go, desktop-testable). C ABI shim:
  `main.go`. Desktop smoke: `cmd/smoke`.

## C ABI

```c
const char* clash_core_version(void);
int         clash_core_start(const char* config_path, const char* home_dir, int tun_fd);
int         clash_core_stop(void);
int         clash_core_is_running(void);   // 1 = running, 0 = stopped
const char* clash_core_last_error(void);
int         clash_core_delay_test(const char* name, const char* url, int timeout_ms);
```

Generated header: `libclash_core.h` in this directory (refreshed by
`build.sh`).

### clash_core_version
Returns a static string like `clash_core 0.1.0 (mihomo v1.19.35)`.
Never free it. Callable any time, any thread.

### clash_core_start(config_path, home_dir, tun_fd) → 0 or error code
- `config_path`: absolute path to a mihomo YAML config (the app's local
  conversion output). `home_dir`: mihomo working directory for cache/geo
  data; created if missing. Both must be non-NULL, non-empty.
- `tun_fd > 0`: TUN mode. Core **dups** the fd and injects into the parsed
  config: `tun.enable=true`, `tun.file-descriptor=<dup>`,
  `tun.auto-route=false`, `tun.auto-detect-interface=false`,
  `tun.strict-route=false` (Android `VpnService` owns routes/interface).
  Every other `tun.*` field (stack, mtu, dns-hijack, inet6-address, …)
  comes from the config file, or mihomo defaults when absent
  (stack=`mips`, dns-hijack=`0.0.0.0:53`). So the config may omit the
  `tun:` section entirely, or carry one to tune those fields; its
  `enable`/`file-descriptor`/`auto-route` values are overridden.
- `tun_fd <= 0`: no TUN; `tun.enable` is forced off and the config's
  `mixed-port` (if set) is the entry point. Used for desktop smoke and
  proxy-only mode.
- Returns `0` on success. On failure the core is left stopped and
  `clash_core_last_error()` describes why. TUN start failure is detected
  and reported (mihomo itself only logs it).
- Starting while already running returns `-2`; call stop first (config
  reload = stop + start).
- Blocks until listeners are up; call from a worker thread, not the UI
  thread. Serialized against stop/is_running internally.

### clash_core_stop() → 0
Closes the TUN listener (and the dup'd fd), mixed/http/socks/redir/tproxy
listeners, config `listeners:` and `tunnels:`. Idempotent: stopping a
stopped core returns `0`. After stop, start may be called again with the
same or a new config/fd. Blocks until teardown finishes; worker thread.

### clash_core_last_error()
Message for the most recent failure, `""` after a successful start/stop/
delay test. The pointer is owned by the library and invalidated by the
next `clash_core_last_error()` call — copy it immediately, never free it.
Note: parse errors may echo config fragments; treat as diagnostics, do
not upload verbatim.

### clash_core_delay_test(name, url, timeout_ms) → ms or -1
Measures the named proxy **or group** from the running config against
`url` (mihomo `URLTest`; for a group it tests through the group's current
selection). Returns whole milliseconds `>= 0`, or `-1` with
`clash_core_last_error()` set (not running, unknown name, timeout,
unreachable). `timeout_ms <= 0` means 5000. Blocks up to the timeout;
call from a worker thread. Concurrent delay tests are fine.

### Error codes (start/stop)
| code | meaning |
|---|---|
| 0 | ok |
| -1 | invalid argument (NULL/empty path) |
| -2 | already running |
| -3 | config unreadable or parse error (also home_dir creation) |
| -4 | TUN fd dup or TUN listener start failure |

## fd ownership
The app keeps ownership of the `VpnService` fd it passes in: core works
on a dup and closes only the dup at stop. The app may close its own fd
after stop returns (recommended order: `clash_core_stop()` → close
`ParcelFileDescriptor`). Closing the app fd while running is safe for
core (dup keeps the interface alive) but leaves the VPN interface up
until stop, so don't.

## App-side integration requirements (not in this module)
- **Exclude the app itself from the VPN** (`VpnService.Builder
  .addDisallowedApplication(packageName)`), or core's outbound sockets
  loop back into the TUN. This build has no `VpnService.protect()` hook.
- Routes/addresses/DNS servers are the app's job via `VpnService.Builder`
  (core sets `auto-route=false`); keep them consistent with the config's
  DNS/fake-ip settings.
- JNI shim (Kotlin `external fun` + C bridge, or Panama-style binding) is
  app-side; this module exports plain C symbols only.

## Build

```sh
./build.sh            # both ABIs -> ../app/src/main/jniLibs/
```

Defaults: Go at `~/go/bin/go`, NDK 28.2.13676358 at
`~/workspace/.buildtools/android-sdk/ndk/`, Android API 26. Overrides:
`GO_BIN`, `NDK_HOME`, `ANDROID_API`, `OUT_DIR`. Go caches are redirected
under `~/workspace/` (small `/tmp` tmpfs; `GOPATH` must differ from
`GOROOT` since the toolchain lives in `~/go`).

Desktop smoke (linux/amd64, mixed-port mode, synthetic credential-free
config; covers bad-config, start, proxying, delay test, stop, restart):

```sh
export GOROOT=$HOME/go GOPATH=$HOME/workspace/.gopath \
       GOCACHE=$HOME/workspace/.gocache GOTMPDIR=$HOME/workspace/.gotmp
CGO_ENABLED=0 $HOME/go/bin/go run -tags with_gvisor \
  -ldflags '-X github.com/metacubex/mihomo/constant.Version=v1.19.35' \
  ./cmd/smoke
```
