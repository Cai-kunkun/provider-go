# provider-go

Desktop application for managing OpenAI-compatible AI providers and exposing a
local Chat Completions gateway for agent tools (Claude Code, OpenCode, Codex,
DeepSeek Harness, or any OpenAI-compatible client).

Target platforms: Linux, Windows, macOS.

## How it works

Agents send requests to the local gateway. The gateway selects a provider and an
API key, rewrites the model name if a mapping exists, and forwards the request
upstream. It relays responses unchanged, including streamed SSE responses.

```
agent -> http://127.0.0.1:8787/v1/chat/completions -> gateway -> provider
```

The gateway runs in its own process (or in-process in packaged builds) and keeps
running after the window is closed. Relaunching the app re-attaches to it.

## Requirements

- JDK 21

## Build and test

```bash
./gradlew clean build        # compile and run all tests
./gradlew :composeApp:run    # run the desktop app
./gradlew :gateway:run       # run the gateway headless
```

## Usage

1. Start the app and open **Providers**.
2. Add a provider: base URL (for example `https://host/v1`), optional default
   model, optional custom headers, and at least one API key.
3. Keys are stored in the OS credential store (Keychain, Credential Manager,
   Secret Service). Where no OS service is available, an encrypted file store is
   used and the UI states that it is not OS-protected.
4. Open **Routing** to set the provider failover order and any model mappings.
5. Open **Gateway** to start the service and see its listening address.
6. Configure your agent with the gateway URL and any placeholder API key:

```
OPENAI_BASE_URL=http://127.0.0.1:8787/v1
OPENAI_API_KEY=unused
```

The gateway injects the real provider key; client-supplied keys are ignored.

Optional environment overrides:

| Variable | Purpose |
|---|---|
| `PROVIDER_GO_GATEWAY_HOST` | listen address (default `127.0.0.1`) |
| `PROVIDER_GO_GATEWAY_PORT` | listen port (default `8787`) |
| `PROVIDER_GO_LOG_LEVEL` | application log level (default `INFO`) |

## Gateway API

| Method | Path | Auth |
|---|---|---|
| POST | `/v1/chat/completions` | none, loopback only |
| GET | `/health` | none |
| GET | `/_admin/health` | bearer token from the instance file |

Not implemented: OpenAI Responses API, Anthropic protocol conversion, load
balancing beyond ordered failover.

## Failover semantics

Requests are attempted in this order: provider order from the Routing page, then
the provider's keys (preferred first). An attempt is retried only for
authentication, rate-limit, server, connect, or timeout failures. Client errors
are returned to the caller. Nothing is retried once the response has started
streaming.

## Modules

| Module | Contents |
|---|---|
| `core` | domain model, settings, platform paths, credential stores, retry policy |
| `database` | SQLDelight schema, migrations, repositories |
| `gateway` | Ktor server, proxy engine, management API, process supervisor |
| `composeApp` | Compose Desktop UI |

Dependency direction: `composeApp -> gateway -> database -> core`. The gateway
does not depend on Compose. See [ARCHITECTURE.md](ARCHITECTURE.md).

## Development

```bash
./gradlew :core:test                 # one module
./gradlew :database:test --tests "*ProviderRepository*"
./gradlew :gateway:test              # proxy tests run against a local mock upstream
```

Schema changes require a `.sq` edit plus a numbered migration in
`database/src/main/sqldelight/.../migrations`, followed by
`./gradlew :database:generateMainProviderGoDatabaseSchema`. The build fails if
migrations and `.sq` files diverge.

UI strings live in `composeApp/src/main/kotlin/dev/providergo/desktop/i18n`.
The `Strings` interface is implemented for English, Traditional Chinese, and
Simplified Chinese; a missing translation is a compile error.

See [DEVELOPMENT.md](DEVELOPMENT.md) for the full workflow and
[BUILDING.md](BUILDING.md) for packaging.

## Packaging

```bash
./gradlew :composeApp:createDistributable   # portable app image
./gradlew :composeApp:packageDeb            # .deb (needs dpkg-deb)
./gradlew :composeApp:packageMsi            # .msi (Windows host)
./gradlew :composeApp:packageDmg            # .dmg (macOS host)
```

Native installers must be produced on their target OS.

## Status

Continuous integration runs the full test suite on Linux, Windows, and macOS.
The Linux app image is built and exercised. Windows and macOS packaging is
configured but has not been used to produce or run an installer.

See [IMPLEMENTATION_STATUS.md](IMPLEMENTATION_STATUS.md) for details.

## License

Apache License 2.0. See [LICENSE](LICENSE) and [NOTICE](NOTICE).
