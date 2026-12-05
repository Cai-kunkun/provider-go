# AUR packaging

`PKGBUILD` builds `provider-go` from the GitHub release tarball and installs:

- `/usr/bin/provider-go` — wrapper that runs the app with the system JRE
- `/usr/lib/provider-go/` — application jars (`:composeApp:distLibs`)
- `/usr/share/applications/provider-go.desktop`
- `/usr/share/licenses/provider-go/{LICENSE,NOTICE}`

The wrapper is used instead of the Compose Desktop jpackage launcher because that
launcher terminates the JVM uncleanly on exit.

## Local build

```bash
makepkg -sf
```

## Publishing to the AUR

AUR account registration was closed (`HTTP 503`, "New account registration is
temporarily closed") when this package was prepared, so it has not been pushed.
Once registration reopens:

1. Register at <https://aur.archlinux.org/register> and add your SSH public key.
2. Clone the (empty) package repository:

   ```bash
   git clone ssh://aur@aur.archlinux.org/provider-go.git
   ```

3. Copy `PKGBUILD` in, generate `.SRCINFO` and push:

   ```bash
   cd provider-go
   cp /path/to/packaging/aur/PKGBUILD .
   makepkg --printsrcinfo > .SRCINFO
   git add PKGBUILD .SRCINFO
   git commit -m "Initial import"
   git push
   ```

Note the AUR repository is separate from the GitHub repository; `PKGBUILD` here
is the source of truth for the AUR copy.
