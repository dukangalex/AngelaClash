# Architecture

Layers:
- `app` — Kotlin + Jetpack Compose client (five screens, twelve themes).
- Kernel parts — Rust rule-matching module from angelaclash-core, embedded
  as a prebuilt `.so` per ABI behind a small JNI bridge (`app/src/main/cpp`).
  Switchable; load failure falls back to the Go engine for the whole set.
- Go core — mihomo via JNI c-shared (mature ClashMetaForAndroid route;
  subprocess execution is rejected: Android W^X restrictions). Packaging
  is stage 2; stage 1 validates the TUN/config path and reports honestly
  instead of black-holing traffic.
- Conversion — local, in-app: subscription parse + config generation
  (see `docs/converter.md`). Hosted scripts run locally; no external
  conversion service is contacted.

TUN is dual-stack: v4+v6 addresses, default routes, and DNS servers are
handed to the system; generated config carries fake-ip v4+v6 ranges and
v6 nameserver entries.
