// Command smoke exercises internal/core on desktop Linux: config-error
// path, mixed-port start, delay test against DIRECT, stop, and restart.
// It uses a synthetic config with no credentials and a loopback-only
// mixed port, and prints one PASS/FAIL line per check.
package main

import (
	"fmt"
	"net"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"time"

	"io.chainbox.clash/core/internal/core"
)

const configYAML = `
mixed-port: 17890
allow-lan: false
mode: rule
log-level: warning
ipv6: false
dns:
  enable: false
proxies: []
proxy-groups:
  - name: PROXY
    type: select
    proxies: [DIRECT]
rules:
  - MATCH,PROXY
`

func check(name string, ok bool, detail string) bool {
	status := "PASS"
	if !ok {
		status = "FAIL"
	}
	fmt.Printf("%s %s %s\n", status, name, detail)
	return ok
}

func main() {
	allOK := true
	fmt.Println("version:", core.Version())

	dir, err := os.MkdirTemp("", "clash-core-smoke-")
	if err != nil {
		panic(err)
	}
	defer os.RemoveAll(dir)
	home := filepath.Join(dir, "home")
	good := filepath.Join(dir, "config.yaml")
	bad := filepath.Join(dir, "bad.yaml")
	if err := os.WriteFile(good, []byte(configYAML), 0o600); err != nil {
		panic(err)
	}
	if err := os.WriteFile(bad, []byte("mixed-port: [not-a-port\n"), 0o600); err != nil {
		panic(err)
	}

	// 1. Config error path: bad YAML must fail with CodeConfig, not run.
	code := core.Start(bad, home, 0)
	allOK = check("bad-config-rejected", code == core.CodeConfig && !core.IsRunning(),
		fmt.Sprintf("code=%d err=%q", code, core.LastError())) && allOK

	// 2. Missing file path.
	code = core.Start(filepath.Join(dir, "nope.yaml"), home, 0)
	allOK = check("missing-config-rejected", code == core.CodeConfig,
		fmt.Sprintf("code=%d err=%q", code, core.LastError())) && allOK

	// 3. Delay test before start must fail cleanly.
	d := core.DelayTest("DIRECT", "http://127.0.0.1/", 1000)
	allOK = check("delay-before-start", d == -1, fmt.Sprintf("d=%d err=%q", d, core.LastError())) && allOK

	// 4. Normal start (mixed-port mode, no TUN).
	code = core.Start(good, home, 0)
	allOK = check("start", code == core.CodeOK && core.IsRunning(),
		fmt.Sprintf("code=%d err=%q", code, core.LastError())) && allOK

	// 5. Double start rejected.
	code = core.Start(good, home, 0)
	allOK = check("double-start-rejected", code == core.CodeAlreadyRunning,
		fmt.Sprintf("code=%d", code)) && allOK

	// 6. Mixed port accepts TCP and proxies HTTP to a loopback origin.
	origin, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		panic(err)
	}
	defer origin.Close()
	go http.Serve(origin, http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		fmt.Fprint(w, "ok")
	}))
	originURL := "http://" + origin.Addr().String() + "/"

	proxyAddr, _ := url.Parse("http://127.0.0.1:17890")
	client := &http.Client{Timeout: 5 * time.Second,
		Transport: &http.Transport{Proxy: http.ProxyURL(proxyAddr)}}
	resp, err := client.Get(originURL)
	bodyOK := false
	if err == nil {
		buf := make([]byte, 16)
		n, _ := resp.Body.Read(buf)
		resp.Body.Close()
		bodyOK = resp.StatusCode == 200 && string(buf[:n]) == "ok"
	}
	allOK = check("mixed-port-proxy", bodyOK, fmt.Sprintf("err=%v", err)) && allOK

	// 7. Delay test: DIRECT and the PROXY group against the loopback origin.
	d = core.DelayTest("DIRECT", originURL, 3000)
	allOK = check("delay-direct", d >= 0, fmt.Sprintf("d=%dms err=%q", d, core.LastError())) && allOK
	d = core.DelayTest("PROXY", originURL, 3000)
	allOK = check("delay-group", d >= 0, fmt.Sprintf("d=%dms err=%q", d, core.LastError())) && allOK
	d = core.DelayTest("NOPE", originURL, 3000)
	allOK = check("delay-unknown-name", d == -1, fmt.Sprintf("d=%d err=%q", d, core.LastError())) && allOK

	// 8. Stop, port released, idempotent second stop.
	code = core.Stop()
	_, dialErr := net.DialTimeout("tcp", "127.0.0.1:17890", 500*time.Millisecond)
	allOK = check("stop", code == core.CodeOK && !core.IsRunning() && dialErr != nil,
		fmt.Sprintf("code=%d dialErr=%v", code, dialErr)) && allOK
	code = core.Stop()
	allOK = check("stop-idempotent", code == core.CodeOK, fmt.Sprintf("code=%d", code)) && allOK

	// 9. Restart after stop with the same config.
	code = core.Start(good, home, 0)
	allOK = check("restart", code == core.CodeOK && core.IsRunning(),
		fmt.Sprintf("code=%d err=%q", code, core.LastError())) && allOK
	core.Stop()

	if !allOK {
		fmt.Println("SMOKE FAILED")
		os.Exit(1)
	}
	fmt.Println("SMOKE OK")
}

