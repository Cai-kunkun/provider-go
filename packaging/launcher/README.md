# Launcher

`provider-go` is the single launcher installed by every packaging path. It
resolves the jar directory from its own location, so the same file works for:

- a system install: `/usr/bin/provider-go` + jars in `/usr/lib/provider-go`
- a per-user install: `~/.local/bin/provider-go` + jars in `~/.local/lib/provider-go`

Install per-user without root:

```bash
./gradlew :composeApp:distLibs
mkdir -p ~/.local/bin ~/.local/lib/provider-go
cp composeApp/build/dist-libs/*.jar ~/.local/lib/provider-go/
install -m755 packaging/launcher/provider-go ~/.local/bin/provider-go
```

`PKGBUILD` inlines this same script, so the two cannot drift.
