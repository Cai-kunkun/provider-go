# Building

## Prerequisites

- **JDK 21** (the build uses a Gradle Java toolchain; a JDK 21 must be available
  or auto-downloadable).
- No system Gradle needed — use the wrapper (`./gradlew`).
- Network access to Maven Central on first build.

## Build and test

```bash
./gradlew clean build      # compile all modules and run all tests
./gradlew test             # tests only
./gradlew :core:test       # one module
```

Test reports: `<module>/build/reports/tests/test/index.html`.

## Run

```bash
./gradlew :composeApp:run  # desktop app (spawns a gateway child JVM)
./gradlew :gateway:run     # headless gateway on 127.0.0.1:8787
```

Override the gateway address:

```bash
./gradlew :gateway:run --args="127.0.0.1 9000"
PROVIDER_GO_GATEWAY_PORT=9000 ./gradlew :gateway:run
```

## Packaging

`composeApp` is configured with Compose Desktop `nativeDistributions`:
`Dmg`, `Msi`, `Deb`. Each installer must be produced **on its target OS**.

```bash
# Portable app image (no installer tooling required) — works everywhere
./gradlew :composeApp:createDistributable
# → composeApp/build/compose/binaries/main/app/provider-go/bin/provider-go

# Native installers (host OS required)
./gradlew :composeApp:packageDistributionForCurrentOS
```

### Linux

- `.deb` needs `dpkg-deb` and `fakeroot` on the host.
- `.rpm` (if enabled) needs `rpm-build`.
- On distributions without those tools, `createDistributable` produces a
  runnable image and `packageDistributionForCurrentOS` will fail with
  `Invalid or unsupported type: [deb]`.

Verified on this machine: **portable app image launches, gateway starts, proxy
responds.** The `.deb` installer was not buildable here because `dpkg-deb` is
absent (Arch-family system).

### Windows

- Produce an MSI on Windows: `gradlew.bat :composeApp:packageMsi`.
- `jpackage` ships with the JDK; WiX 3.x is required for MSI creation.
- Credential storage uses Windows Credential Manager via JNA (`advapi32`).
- **Not built or run on Windows in this environment.**

### macOS

- Produce a DMG on macOS: `./gradlew :composeApp:packageDmg`.
- Signing/notarization are not configured; add them for distribution.
- Credential storage uses the Keychain (`security` CLI).
- **Not built or run on macOS in this environment.**

### Runtime modules

`nativeDistributions.modules(...)` lists the JDK modules jlink keeps:
`java.base, java.desktop, java.logging, java.management, java.naming,
java.net.http, java.prefs, java.sql, java.xml, jdk.unsupported`. If a platform
throws `NoClassDefFoundError` at runtime, suspect a missing module first.

## Jpackage runtime note

A jpackage image contains **no `bin/java`**. `GatewaySupervisor` detects this and
hosts the gateway in-process instead of forking a child. Under `./gradlew
:composeApp:run` a real JDK is present, so the gateway runs as a separate process.
