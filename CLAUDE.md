# provider-go — working notes for Claude

## Install after every change

Any change that affects behaviour must end with a real local install, not just a
build. The user runs `provider-go` from the shell and from the desktop, so a
stale install is a broken install.

```bash
# 1. bump the version in all four places (they must match)
#    build.gradle.kts            allprojects { version = "x.y.z" }
#    core/.../AppInfo.kt         VERSION
#    composeApp/build.gradle.kts packageVersion
#    gateway/src/test/.../InstanceStoreTest.kt  version literal

# 2. build and test
./gradlew clean build

# 3. tag + release (the PKGBUILD downloads the tag tarball)
git commit -am "..." && git tag -a vX.Y.Z -m "provider-go X.Y.Z"
git push origin main --tags
gh release create vX.Y.Z --title "provider-go X.Y.Z" --notes "..."

# 4. update the checksum in the PKGBUILD
SHA=$(curl -sSL https://github.com/Cai-kunkun/provider-go/archive/refs/tags/vX.Y.Z.tar.gz | sha256sum | cut -d' ' -f1)
sed -i "s/^pkgver=.*/pkgver=X.Y.Z/; s/^sha256sums=.*/sha256sums=('$SHA')/" packaging/aur/PKGBUILD

# 5. build and install system-wide
cd /tmp/aur-pkg && cp /home/arrbrants/Projects/provider-go/packaging/aur/PKGBUILD . \
  && rm -rf src pkg *.pkg.tar.* && makepkg -sf --noconfirm --nodeps
echo 'PASSWORD' | sudo -S pacman -U --noconfirm provider-go-X.Y.Z-1-any.pkg.tar.zst

# 6. commit the updated PKGBUILD
cd /home/arrbrants/Projects/provider-go && git add packaging/aur/PKGBUILD && git commit -m "AUR PKGBUILD: X.Y.Z" && git push
```

## Two install paths exist — never leave both

`/usr/bin/provider-go` (pacman) and `~/.local/bin/provider-go` (manual) both
resolve the jar directory from their own location. `~/.local/bin` comes first in
`PATH`, so a leftover manual install silently shadows the packaged one and the
user runs an old version. After installing via pacman, remove any manual copy:

```bash
rm -rf ~/.local/lib/provider-go ~/.local/bin/provider-go && hash -r
```

## Verify the running version, not the installed one

A gateway started before an upgrade keeps the old jars in memory. After
installing, restart it and check the version the running process reports:

```bash
provider-go stop
provider-go gateway 127.0.0.1 8787 \
  --instance-file ~/.local/share/provider-go/gateway-instance.json \
  --data-dir ~/.local/share/provider-go &
curl -s 127.0.0.1:8787/health     # must show the new version
```

## Notes that save time

- `sqlite3` on the data dir is the fastest way to inspect what the user configured:
  `~/.local/share/provider-go/database/provider-go.db`
  (`provider`, `provider_key`, `route_entry`, `model_mapping`, `app_settings`).
- Never read or log API key plaintext. To test an upstream, go through the
  gateway (`curl 127.0.0.1:8787/v1/models`), which uses the stored key.
- The user's shell commands run outside the repo; after `pacman -U` always
  `hash -r` mentally assumes the old binary until re-resolved.
- Discrete releases so far: 0.1.0 → 0.1.9. Keep the version bump and the
  install in the same turn as the change.
