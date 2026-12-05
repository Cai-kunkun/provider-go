# AUR packaging

`PKGBUILD` builds `provider-go` from the matching GitHub release tarball and
installs:

- `/usr/bin/provider-go` — wrapper that runs the app with the system JRE
- `/usr/lib/provider-go/` — application jars (from `:composeApp:distLibs`)
- `/usr/share/applications/provider-go.desktop`
- `/usr/share/licenses/provider-go/{LICENSE,NOTICE}`

A wrapper script is used instead of the Compose Desktop jpackage launcher, which
terminates the JVM uncleanly on exit.

## Verification performed

- `makepkg -sf` builds `provider-go-0.1.3-1-any.pkg.tar.zst` successfully.
- The package was extracted and run: the GUI starts, the gateway listens on
  `127.0.0.1:8787`, and the gateway keeps running after the GUI is terminated.
- `provider-go help`, `provider-go status` and `provider-go stop` work from the
  installed jar set.

Not verified: `pacman -U` installation, which requires root.

## Publishing to the AUR

Registration is currently closed (`HTTP 503`, "New account registration is
temporarily closed"), so this package has not been pushed to the AUR yet.

Once you have an AUR account with your SSH key registered, publish with:

```bash
./packaging/aur/publish.sh 0.1.3
```

The script clones `ssh://aur@aur.archlinux.org/provider-go.git`, computes the
release checksum, writes `PKGBUILD`, generates `.SRCINFO`, and pushes.

`PKGBUILD` and `.SRCINFO` here are the source of truth for the AUR copy.
