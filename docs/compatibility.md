# Compatibility baseline

- mihomo behavior and configuration format are the baseline; the Rust
  rule-matching module is gated by golden-corpus differential tests
  (100% required) against mihomo engine output.
- Unsupported constructs fail loading explicitly; the host falls back
  to the Go engine for the whole rule set. Never silent mismatch.
- Dual-stack baseline: DNS v4+v6 answers, fake-ip range + range6,
  TUN v6 gateway/route/DNS, nameserver lists with v6 entries.
- Routing invariant: China direct, non-China proxied, MATCH -> proxy;
  a selected proxy never falls back to direct (China domestic and
  explicit DIRECT options excepted); true chain entry -> exit end to end.
