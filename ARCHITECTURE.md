# Architecture

## Modules

```
composeApp ──► gateway ──► database ──► core
     │            │
     └────────────┴──────► core
```

| Module | Responsibility |
|--------|----------------|
| `core` | Domain types (`Provider`, `ProviderKey`, `ModelMapping`, `RouteEntry`), settings, platform paths, credential-store implementations, retry policy, model resolution. No I/O framework dependencies. |
| `database` | SQLDelight schema, migrations, typed repositories (`ProviderRepository`, `ProviderKeyRepository`, `RoutingRepository`, `SettingsRepository`). |
| `gateway` | Ktor server application, proxy engine, failover, management API, instance file, process supervisor. |
| `composeApp` | Compose Desktop UI, application state, supervisor wiring. |

Dependency direction is one-way. `gateway` never imports Compose.

## Request path

```
POST /v1/chat/completions
        │
        ▼
 StoreSnapshotProvider.snapshot()      ← providers, keys, mappings, order, settings
        │
        ▼
 RoutePlanner.plan()
   • resolve model (mapping → passthrough → provider default)
   • order providers (route_entry.position, enabled only)
   • order keys (preferred first, then creation order)
   • bound by maxProviderAttempts / maxKeyAttemptsPerProvider
        │
        ▼
 ProxyEngine.execute()
   for each attempt:
     • load secret from CredentialStore (never SQLite)
     • inject auth header, forward body with mapped model
     • 2xx + stream → relay SSE progressively (flush per chunk)
     • 2xx plain    → relay buffered body
     │                 ▲
     │                 └── once relay starts, NO retry is possible
     • retryable (401/403/429/5xx/connect/timeout) → next attempt
     • client error (400/404/422) → relay and stop
        │
        ▼
 ProxyResponder → Ktor call
```

### Retry safety

`RetryPolicy` returns `RETRY`, `STOP`, or `ABORT`. `ProxyEngine` tracks whether
the relay callback has been invoked; if it has, a later failure is rethrown
instead of retried. This makes duplicate upstream requests and restarted
streams structurally impossible.

### Streaming

`ProxyResponder` writes SSE through `respondOutputStream` and calls
`flush()` after every chunk read from the upstream `ByteReadChannel`. The
regression test asserts chunk arrival spread ≥ 150 ms with a 150 ms upstream
pacing, which fails if the proxy buffers.

## Gateway lifecycle

```
Desktop app (composeApp)
  └─ GatewaySupervisor
       ├─ plain JDK   → ProcessBuilder spawns: java -cp … GatewayMainKt host port --instance-file … --data-dir …
       └─ packaged    → InProcessGateway.run(...)   (jpackage image has no bin/java)

Gateway writes  <data-dir>/gateway-instance.json  (0600)
  { host, port, token, pid, version }
```

- **Close window** → window hides (or minimises); gateway untouched.
- **Quit** → `supervisor.stop()` → graceful server stop → instance file removed.
- **Relaunch** → supervisor reads the instance file, probes
  `GET /_admin/health` with the token; if healthy it *adopts* the running
  gateway instead of starting a new one.

## Data model

| Table | Purpose |
|-------|---------|
| `app_settings` | key/value settings (theme, ports, timeouts, retry budgets) |
| `provider` | id, name, base_url, default_model, auth_header/prefix, headers_json, enabled, timestamps |
| `provider_key` | id, provider_id, **label + 4-char hint only**, enabled, preferred |
| `model_mapping` | source_model → target_model, enabled |
| `route_entry` | provider_id, position, enabled (failover chain) |

Schema version is 2. Migration `1.sqm` (v1→v2) adds the provider tables; the
baseline `app_settings` table is unchanged. `verifyMigrations` is enabled and a
schema snapshot (`database/src/main/sqldelight/databases/2.db`) is committed.

## Credential storage

`CredentialStore` interface with four implementations:

| Backend | Platform | Protection |
|---------|----------|------------|
| `MacOsKeychainStore` | macOS | Keychain (`security` CLI) |
| `WindowsCredentialStore` | Windows | Credential Manager (JNA/advapi32) |
| `SecretToolStore` | Linux | Secret Service (`secret-tool`) |
| `EncryptedFileCredentialStore` | fallback | AES-256-GCM, key in `master.key` (0600), `isSecure = false` |

`CredentialStoreFactory` probes Secret Service availability and only falls back
when it genuinely fails. The fallback is surfaced in the UI and Settings page —
it is never silent. Raw secrets are addressed by `provider-go:<providerId>/<keyId>`.

## Security boundaries

- Loopback bind by default; port/host configurable but warned in the UI.
- Management routes require `Authorization: Bearer <token>`; comparison is
  constant-time (`MessageDigest.isEqual`).
- Instance file permissions `0600`; directory `0700`.
- Upstream error bodies are scrubbed of the literal secret before relaying.
- Hop-by-hop headers (`Content-Length`, `Host`) are never forwarded from custom
  headers; the managed auth header cannot be overridden.
- `CallLogging` covers `/v1` path and request line only; bodies are never logged.
