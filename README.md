# provider-go

Cross-platform desktop application that manages AI API providers and exposes a
local, OpenAI-compatible HTTP gateway for agent tools (Claude Code, OpenCode,
Codex, DeepSeek Harness, and any OpenAI-compatible client).

Desktop only: **Linux, Windows, macOS**.

---

## What it does

```
Agent tool ──► http://127.0.0.1:8787/v1/chat/completions ──► provider-go gateway
                                                                    │
                                                    model mapping, key selection,
                                                    provider failover
                                                                    ▼
                                                        upstream provider (OpenAI-compatible)
```

- **Provider management** — name, base URL, optional default model, custom
  headers, enabled/disabled, multiple API keys, preferred key.
- **Secure credential storage** — macOS Keychain, Windows Credential Manager,
  Linux Secret Service. A documented encrypted-file fallback is used only when
  no OS service is available, and the UI says so.
- **Transparent Chat Completions proxy** — `POST /v1/chat/completions`, streaming
  and non-streaming, request/response bodies preserved.
- **True SSE streaming** — chunks are flushed to the client as they arrive.
- **Model mapping** — global `source → target` mappings; unmapped models pass
  through unchanged; provider default model used when the request omits one.
- **Two-level failover** — ordered API-key selection within a provider, then
  ordered provider fallback. Retry eligibility is explicit and conservative.
- **Three languages** — English, Traditional Chinese, Simplified Chinese;
  follows the OS locale unless overridden in Settings.
- **Independent gateway** — runs as its own process (or in-process in packaged
  builds), survives window close, re-attaches on relaunch via an instance file.

## Quick start

```bash
./gradlew :composeApp:run      # developer run (spawns a separate gateway JVM)
./gradlew :gateway:run         # headless gateway only
./gradlew build                # compile + all tests
```

Point an agent at:

```
base_url = http://127.0.0.1:8787/v1
api_key  = any value (the gateway injects the real provider key)
```

## Gateway API

| Method | Path                   | Purpose                                        |
|--------|------------------------|------------------------------------------------|
| POST   | `/v1/chat/completions` | OpenAI Chat Completions transparent proxy      |
| GET    | `/health`              | Liveness probe (no secrets)                    |
| GET    | `/_admin/health`       | Management info (bearer token from instance file) |

Not implemented (by design): OpenAI Responses API, Anthropic protocol
conversion, load balancing beyond ordered failover.

## Documentation

- [BUILDING.md](BUILDING.md) — prerequisites, build, packaging per platform
- [ARCHITECTURE.md](ARCHITECTURE.md) — modules, data flow, lifecycle, security
- [DEVELOPMENT.md](DEVELOPMENT.md) — dev workflow, testing, debugging
- [IMPLEMENTATION_STATUS.md](IMPLEMENTATION_STATUS.md) — what is verified and what is not

## Security defaults

- Gateway binds to `127.0.0.1` unless you deliberately change it.
- API keys never live in SQLite; only a 4-character display hint is stored.
- Keys are redacted from relayed upstream error bodies.
- The management API requires a per-run bearer token stored in a `0600` instance file.
- No credentials are logged.

## Platform status

| Platform | Build | Runtime | Notes |
|----------|-------|---------|-------|
| Linux    | ✅ verified | ✅ verified | app image + full flow tested on this machine |
| Windows  | config prepared | ⚠️ not tested | MSI via `packageMsi`; needs a Windows host |
| macOS    | config prepared | ⚠️ not tested | DMG via `packageDmg`; needs a macOS host |

`.deb`/`.rpm` packaging requires `dpkg-deb`/`rpmbuild`, which were not present on
the build machine; the portable app image was verified instead.

## License

Copyright 2026 provider-go contributors.

Licensed under the Apache License, Version 2.0. See [LICENSE](LICENSE) and
[NOTICE](NOTICE).
