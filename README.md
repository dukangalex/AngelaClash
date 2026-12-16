# AngelaClash

[简体中文](README.zh-CN.md)

AngelaClash is the exploratory ("concept car") Android client in the Angela
family. It is rebuilt in place in this repository: history, package name
(`io.chainbox.clash`), signing identity, and GPL-3.0 obligations are kept;
the interface, architecture, and kernel path are new.

- **Interface**: direction C "route" — dark only, twelve zodiac dark themes
  (muted, gentle, floating modules), default 猴 · 橄榄 (monkey · olive).
  Bottom navigation: 首页 / 代理 / 订阅 / 设置.
- **Kernel**: mihomo-compatible behavior. The rule-matching module is
  rewritten in Rust ([angelaclash-core](https://github.com/dukangalex/angelaclash-core)),
  embedded via FFI with a switch and whole-set fallback to the Go engine.
- **Conversion**: subscription conversion and hosted scripts run locally
  in the app. Subscription text never leaves the device.
- **Baseline**: IPv6/IPv4 dual-stack configuration, China direct /
  everything else proxied, true-chain entry -> exit.

## Status

Stage 1: installable client skeleton, five screens, local subscription
import and conversion, TUN path, in-app rule-match differential self-test.
Go core JNI packaging is the next stage.

## Principles

Privacy first, no telemetry, subscription data stays on device, logs are
redacted before export. Six foundations, none traded against another:
privacy, data safety, efficiency, stability, explicit capability,
out-of-the-box use.

## License

GPL-3.0. See [LICENSE](LICENSE) and [NOTICE](NOTICE).
