# Local subscription conversion

Runs entirely on device; subscription text is stored only locally and
never sent to a conversion service. Hosted scripts likewise run locally.

Entries (aligned with the AngelaMihomo in-app converter baseline):
- Inputs: Clash/mihomo YAML, base64 or plain share-link lists
  (ss/vmess/vless/trojan/hysteria2), WireGuard .conf, single-node YAML
  or single share link.
- Output: complete mihomo config generated locally.
- Group order: 默认代理 -> 链式落地 -> 链式入口 -> 自动优选.
- True chain: exit copies carry `dialer-proxy: 链式入口`; traffic runs
  entry -> exit end to end, no fallback around the exit.
- Dual-stack DNS/fake-ip as in `docs/compatibility.md`.
- Pending parity items: MASQUE account JSON input, full proxy field
  passthrough (uuid/password/tls options) from YAML, rule-provider
  payloads. Tracked for stage 2.
