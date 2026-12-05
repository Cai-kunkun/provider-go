# Development

## Layout

```
core/src/main/kotlin/dev/providergo/core/
  domain/        Provider, ProviderKey, Routing, model types
  settings/      AppSettings, ThemeMode
  platform/      AppPaths, OperatingSystem
  credentials/   CredentialStore + macOS/Windows/Linux/encrypted backends
  routing/       RetryPolicy, ModelResolver
database/
  src/main/sqldelight/…/generated/   AppSettings.sq, Provider.sq, migrations/1.sqm
  src/main/kotlin/…/database/        repositories + DatabaseFactory
gateway/
  …/gateway/          GatewayMain, GatewayApplication, ManagementApi, InstanceStore
  …/gateway/proxy/    RoutePlanner, ProxyEngine, ProxyResponder, snapshot providers
  …/gateway/supervisor/ GatewaySupervisor, InProcessGateway
composeApp/
  …/desktop/state/    AppState (UI source of truth)
  …/desktop/ui/       AppRoot, pages/, components/
  …/desktop/theme/    Material 3 theme + spacing
```

## Common commands

```bash
./gradlew build                       # everything
./gradlew :gateway:test               # gateway integration tests
./gradlew :core:test --tests "*RetryPolicy*"
./gradlew :database:generateMainProviderGoDatabaseInterface   # regenerate SQLDelight
./gradlew :composeApp:run             # desktop app
./gradlew :gateway:run                # headless gateway
```

## Changing the database schema

1. Edit the `.sq` file(s).
2. Add `migrations/<N>.sqm` describing the change from the previous version.
3. Regenerate the snapshot:
   `./gradlew :database:generateMainProviderGoDatabaseSchema`
4. Commit both the migration and the regenerated `.db`.
5. Run `./gradlew :database:test` — `verifyMigrations` fails on drift.

SQLDelight's bundled SQLite dialect does not accept
`INSERT … ON CONFLICT … DO UPDATE`; use `INSERT OR REPLACE` in `.sq` files.

## Testing philosophy

- **No paid APIs.** Gateway integration tests run against `MockUpstream`, a
  hand-written raw-socket HTTP server in `gateway/src/test`. It allows exact
  control of status codes, timing, and SSE chunk pacing, and records every
  request for assertions (including the reserved "no duplicate request" checks).
- Streams are asserted for *progressiveness* by measuring chunk arrival spread,
  not just final content.
- A test that needs a real child process (`GatewaySupervisorTest`) spawns the
  actual gateway JVM on a fixed port.

## Debugging

- Gateway logs: `Info` by default. Set `PROVIDER_GO_LOG_LEVEL=DEBUG`.
- Instance file: `~/.local/share/provider-go/gateway-instance.json` (Linux).
  Use the token for `/_admin/health`.
- Data directory per OS is resolved by `AppPaths` and shown under Settings.
- Headless environments: the desktop app detects `GraphicsEnvironment.isHeadless()`
  and runs the gateway only.

## Environments used for verification

- Linux (Arch-derived, Hyprland/Wayland), JDK 21.0.13, Gradle 8.14.8.
- No Secret Service daemon → the encrypted-file fallback is the active Linux
  backend on this machine (reported in the UI as not OS-protected).
