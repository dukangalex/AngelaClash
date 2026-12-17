# Local subscription conversion

Runs entirely on device; subscription text is stored only locally and
never sent to a conversion service. Hosted scripts likewise run locally.

Entries (aligned with the AngelaMihomo in-app converter baseline):
- Inputs: Clash/mihomo YAML, base64 or plain share-link lists
  (ss/vmess/vless/trojan/hysteria2/wireguard), WireGuard .conf,
  single-node YAML / YAML node list / single-node JSON, MASQUE account
  JSON. Subscription page entries: paste link, paste content, QR scan,
  file import (SAF), manual single-node add.
- Output: complete mihomo config generated locally.
- Group order: 默认代理 -> 链式落地 -> 链式入口 -> 自动优选.
- True chain: exit copies carry `dialer-proxy: 链式入口`; traffic runs
  entry -> exit end to end, no fallback around the exit.
- Dual-stack DNS/fake-ip as in `docs/compatibility.md`.

Stage 2 parity items (landed):
- MASQUE account JSON: alias spellings from WARP account tools
  (usque-style `private_key` / `endpoint_v4` / `endpoint_pub_key` /
  `ipv4` / `ipv6`, camelCase, one level of nesting) map to the mihomo
  `type: masque` fields (`private-key` / `public-key` base64 DER with
  PEM headers stripped, `ip` / `ipv6` CIDR, `mtu`, `sni`, `uri`,
  `network`, `udp`). No MASQUE sample existed in this repo's records;
  the field caliber follows the mihomo MASQUE outbound definition.
  Chain exits are forced to `network: h2` (QUIC needs entry UDP).
- Full YAML field passthrough: each node's original YAML block is kept
  verbatim (unknown and nested fields included); generation re-emits it
  untouched, only replacing `name` and adding/removing `dialer-proxy`
  (plus the MASQUE chain `network: h2` rule). Share links and WireGuard
  .conf expand to the credential/transport fields they carry.
- Rule-provider payloads: `rule-providers:` blocks pass through
  verbatim for `classical` / `domain` / `ipcidr` behaviors (inline
  payload or http/file), are stored with the subscription, emitted in
  the generated config, and referenced via `RULE-SET` before `MATCH`
  (cn/direct-named providers go DIRECT, the rest via 默认代理;
  ipcidr gets `no-resolve`).

Subscription page:
- Five entries always visible (empty state included): QR scan, file
  import, subscription link, manual node, paste content. Import
  success jumps to the proxy page.
- QR scan delegates to an installed scanner via the ZXing intent
  protocol (Apache-2.0); this build bundles no camera scanner (no
  CAMERA permission in the manifest, no scanner library), so without a
  scanner app it degrades honestly to paste/file/manual. Bundling
  CameraX + a decoder needs manifest/gradle changes.
- List shows node count, update time, remaining traffic and expiry
  from `subscription-userinfo`, per-subscription auto-update toggle
  (stale >24h subscriptions refresh when the page opens; no background
  scheduler yet), manual update (real fetch; failure keeps old nodes),
  and two-step delete confirmation.

Delay test and logs:
- Proxy page measures real delay per node (all or single). Contract
  for the Go core: `GoCore.delay(name, testUrl, timeoutMs): Long`
  (ms, -1 failure, -2 core not running). Until integrated, a local TCP
  connect to server:port is timed and labelled as such; untested nodes
  show 未测, UDP-only nodes may show 超时. No fabricated numbers.
- Connection/log page (home and settings entries): one-line connection
  status plus a local-only, always-redacted log list. Redaction covers
  subscription URLs, share links, token/password/uuid/private-key
  pairs, UUIDs, bearer tokens and long base64 blobs; a generic-sample
  self-test is built in.

Subscription fetch:
- User-Agent `clash.meta/1.19.0` (providers gate on it), manual
  redirect following including cross-protocol hops, 10s/20s
  connect/read timeouts, up to 2 retries on timeout/5xx/IO errors.
- Status codes are read from the response and shown in plain language
  (404 link gone, 403 refused/expired, timeout network down); raw
  exception class names never reach the user. Long pasted links are
  joined across line breaks; pasted content keeps its newlines.

- Selected node: effective via group order (select groups default to
  their first member). Chain on (default): 默认代理 starts with
  链式落地 and 链式落地 starts with `selected·链式`, so the picked
  node is the chain exit. Chain off (`chainEnabled=false`): 默认代理
  starts with the selected node itself.
