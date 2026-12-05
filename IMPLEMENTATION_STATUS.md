# provider-go — Implementation Status

Last verified: 2026-12-05, Linux (Hyprland/Wayland), JDK 21.0.13, Gradle 8.14.8.

Legend: ✅ implemented and verified · 🟡 implemented, partially verified · ⬜ not done · ⚠️ platform limitation

---

## Phase 0 — Foundation ✅
- Multi-module Gradle (core, database, gateway, composeApp) with version catalog.
- Kotlin 2.4.21, Compose MP 1.12.2 (Material3 1.9.0), Ktor 3.6.2, SQLDelight 2.4.1, coroutines 1.11.0, JNA 5.19.1.
- Desktop app launches; gateway health served over real HTTP.

## Phase 1 — Application foundation ✅
- Sidebar navigation: Overview, Providers, Routing, Gateway, Settings.
- Light/dark themes (System/Light/Dark), Material 3 tokens and 4dp spacing scale.
- Persistent settings in `app_settings`; platform data dirs via `AppPaths`.
- Gateway lifecycle via `GatewaySupervisor`: start / stop / restart, adopt-on-relaunch.
- Instance file (`0600`) carries host, port, bearer token, pid.
- Management API `/_admin/health` authenticated, constant-time token compare.
- Closing the window does not stop the gateway; Quit does.

## Phase 2 — Provider management ✅
- Provider CRUD with validation (name, absolute http(s) URL, auth header rules).
- Multiple API keys: add / edit / delete / enable / preferred; masked display (`••••••abcd`).
- Credential backends: macOS Keychain, Windows Credential Manager, Linux Secret Service.
- Encrypted-file fallback (AES-256-GCM, `master.key` 0600, dir 0700) with an
  explicit `isSecure=false` surfaced in the UI.
- Providers/keys/routes survive restart (file-backed DB test).

## Phase 3 — Gateway core ✅
- `POST /v1/chat/completions` transparent proxy, streaming and non-streaming.
- Request body preserved; only `model` is rewritten (mapping / default).
- Upstream status codes and bodies preserved; secrets redacted from error bodies.
- Progressive SSE with per-chunk flush (verified by timing test).
- Cancellation propagates through structured concurrency.

## Phase 4 — Routing and failover ✅
- Global model mapping with passthrough; provider default model fallback.
- Ordered API-key failover (preferred first).
- Ordered provider failover, bounded by `maxProviderAttempts`.
- Retry policy: retry auth/rate-limit/5xx/connect/timeout; never retry client errors;
  never retry after the first relayed byte.
- Routing UI: reorder failover chain, add/edit/delete mappings.

## Internationalisation ✅
- Three languages: English, 繁體中文 (zh-TW), 简体中文 (zh-CN).
- `Strings` interface with one object per language; a missing translation is a
  compile error, not a silent fallback.
- Selectable in Settings → Appearance → Language; `System` follows OS locale
  (zh-CN/zh-SG → simplified, other zh → traditional, else English).
- Choice persisted in `app_settings` and applied live without restart.
- Verified by screenshot on all three languages across Overview, Providers,
  Routing, Gateway and Settings pages.

## Gateway keep-alive fix ✅
Three independent causes were killing the gateway when the GUI exited:
a shutdown hook calling `stop()`, an unconditional `stop()` after the composition
ended, and the child inheriting a stdout pipe (EPIPE on GUI death). Fixed by
removing both unconditional stops, redirecting the child's output to
`<data-dir>/gateway.log`, prefixing the launch with `setsid`, and preferring an
external JVM over the in-process fallback.

Verified: SIGTERM to the GUI leaves the gateway serving (uptime continues), a
relaunch adopts the existing instance rather than spawning a second one, and
`provider-go stop` terminates it cleanly.

## CLI ✅
`provider-go` starts the UI (and the gateway), `provider-go gateway` runs headless,
`provider-go status` reports state, `provider-go stop` stops a running gateway.

## AUR packaging 🟡
- `packaging/aur/PKGBUILD`, `.SRCINFO`, `publish.sh` present and validated locally.
- `makepkg -sf` builds `provider-go-0.1.3-1-any.pkg.tar.zst`.
- Package extracted and run: GUI starts, gateway listens and survives GUI exit.
- NOT published: AUR new-account registration returns HTTP 503
  ("temporarily closed"), so no account exists to push from.
- Not verified: `pacman -U` installation (requires root).

## Phase 5 — Polish and release 🟡
- Loading/empty states, validation messages, confirmation dialogs, snackbars,
  gateway status chip. ✅
- Security review: loopback default, no keys in SQLite or logs, token auth,
  header sanitisation, redaction. ✅
- Tests: 52 automated tests, 0 failures (core 24, database 15, gateway 13). ✅
- Linux packaging: portable app image built and run; `.deb` not buildable here
  (`dpkg-deb` absent). ⚠️
- Windows/macOS packaging configured, **not built or run**. ⚠️
- Docs: README, BUILDING, ARCHITECTURE, DEVELOPMENT, this file. ✅

---

## Test results (executed)

```
./gradlew build --rerun-tasks    → BUILD SUCCESSFUL
core:      29 tests, 0 failures
database:  15 tests, 0 failures
gateway:   13 tests, 0 failures
```

Gateway integration tests cover: non-streaming forwarding + auth injection,
SSE progressiveness, model mapping + passthrough, provider default model,
key failover on 401, provider failover on 500, no-retry on 400, secret
redaction, 503 with no providers, management auth, instance-file round trip,
and real child-process spawn/adopt/stop.

## Manual verification performed

1. Standalone gateway process: health 200, admin 401→200, 503 with no providers.
2. Two seeded providers + encrypted credentials: live request proxied with
   `Authorization: Bearer <secret>`, body preserved, response relayed.
3. SSE through a real gateway process: chunk gaps ≈262/303/303 ms (upstream paces
   300 ms) → not buffered.
4. Desktop app (unpackaged): window, navigation, empty states, provider dialog
   validation, live gateway URL.
5. Packaged app image: launches, hosts gateway in-process, health 200, proxy 503
   with no providers.

## Known limitations (honest)

- **Windows and macOS were not built or run.** Configuration exists
  (`packageMsi`, `packageDmg`, Credential Manager / Keychain backends), but
  correctness on those platforms is unverified.
- **`.deb`/`.rpm` installers not produced.** The host lacks `dpkg-deb`/`rpmbuild`.
  The portable app image is the verified Linux artifact.
- **Linux credential backend on this machine is the encrypted fallback** because
  no Secret Service daemon is running. That is surfaced in the UI, not hidden.
- Text entry via synthetic AWT events did not reach Compose text fields during
  GUI automation, so provider creation through the UI dialog was not driven
  end-to-end by input simulation; persistence is covered by automated repository
  tests instead.
- No code signing / notarization is configured for macOS or Windows.
- Load balancing beyond ordered failover is intentionally not implemented.

## Deliberately not implemented

OpenAI Responses API, Anthropic protocol conversion, request logging of
bodies, authentication of `/v1` clients (agents connect to loopback), TLS on the
local gateway.
