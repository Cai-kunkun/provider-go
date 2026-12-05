#!/usr/bin/env bash
# Publish provider-go to the AUR.
#
# Prerequisites:
#   1. An AUR account (registration at https://aur.archlinux.org/register).
#   2. Your SSH public key registered in that AUR account.
#
# Usage:
#   ./packaging/aur/publish.sh <pkgver>
#
# The script clones the AUR package repository, writes the PKGBUILD appropriate
# for <pkgver> (computing the source checksum), generates .SRCINFO and pushes.
set -euo pipefail

PKGVER="${1:-}"
if [[ -z "$PKGVER" ]]; then
  echo "usage: $0 <pkgver>   e.g. $0 0.1.3" >&2
  exit 2
fi

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
pkgbuild="$repo_root/packaging/aur/PKGBUILD"
workdir="$(mktemp -d)"
trap 'rm -rf "$workdir"' EXIT

echo "==> cloning AUR repository"
git clone "ssh://aur@aur.archlinux.org/provider-go.git" "$workdir/provider-go"

echo "==> computing source checksum for v$PKGVER"
url="https://github.com/Cai-kunkun/provider-go/archive/refs/tags/v$PKGVER.tar.gz"
sha="$(curl -fsSL "$url" | sha256sum | cut -d' ' -f1)"
echo "    sha256=$sha"

echo "==> writing PKGBUILD"
sed -e "s/^pkgver=.*/pkgver=$PKGVER/" \
    -e "s/^sha256sums=.*/sha256sums=('$sha')/" \
    "$pkgbuild" > "$workdir/provider-go/PKGBUILD"

pushd "$workdir/provider-go" >/dev/null
echo "==> generating .SRCINFO"
makepkg --printsrcinfo > .SRCINFO

echo "==> committing"
git add PKGBUILD .SRCINFO
git commit -m "Update to $PKGVER"

echo "==> pushing"
git push origin master || git push origin main
popd >/dev/null

echo "done: https://aur.archlinux.org/packages/provider-go"
