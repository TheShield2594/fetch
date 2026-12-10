#!/usr/bin/env bash
# Pushes the AUR's fetch-desktop-bin for a stable release (release.yml's aur job).
#
#   AUR_SSH_PRIVATE_KEY=... scripts/publish-aur.sh v1.4.0
#
# Fills desktop/packaging/aur/PKGBUILD.in with the version and the checksums (the tarball's from
# the release's SHA256SUMS), writes .SRCINFO with makepkg in the archlinux:base-devel container,
# and commits both, with the desktop entry, icon and licence, to the AUR repository over SSH.
# FETCH_AUR_DRY_RUN=1 stops before pushing and leaves the work directory for a look.
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
tag="${1:?release tag, e.g. v1.4.0}"
pkgver="${tag#v}"
[[ "$pkgver" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || { echo "Only stable tags go to the AUR (got $tag)." >&2; exit 1; }
repo="${GITHUB_REPOSITORY:-TheShield2594/fetch}"

work="$(mktemp -d)"
[[ "${FETCH_AUR_DRY_RUN:-}" == "1" ]] || trap 'rm -rf "$work"' EXIT

# The release's checksums: the tarball the PKGBUILD downloads must be the one CI built.
curl -fsSL "https://github.com/$repo/releases/download/$tag/SHA256SUMS" -o "$work/SHA256SUMS"
sha_tarball="$(awk -v f="fetch-$tag-linux-x64.tar.gz" '$2 == f || $2 == "*" f { print $1 }' "$work/SHA256SUMS")"
[[ -n "$sha_tarball" ]] || { echo "SHA256SUMS has no fetch-$tag-linux-x64.tar.gz" >&2; exit 1; }

# The AUR repository (created on first push).
mkdir -p ~/.ssh
if [[ -n "${AUR_SSH_PRIVATE_KEY:-}" ]]; then
    printf '%s\n' "$AUR_SSH_PRIVATE_KEY" > ~/.ssh/aur
    chmod 600 ~/.ssh/aur
    printf 'Host aur.archlinux.org\n  User aur\n  IdentityFile ~/.ssh/aur\n  IdentitiesOnly yes\n' >> ~/.ssh/config
fi
ssh-keyscan -t ed25519,rsa aur.archlinux.org >> ~/.ssh/known_hosts 2>/dev/null
git clone "ssh://aur@aur.archlinux.org/fetch-desktop-bin.git" "$work/aur"

cp "$root/desktop/packaging/arch/fetch.desktop" "$root/desktop/icons/fetch.png" "$root/LICENSE" "$work/aur/"
sha() { sha256sum "$1" | cut -d' ' -f1; }
sed -e "s/@PKGVER@/$pkgver/g" -e "s/@TAG@/$tag/g" \
    -e "s/@SHA_TARBALL@/$sha_tarball/" \
    -e "s/@SHA_DESKTOP@/$(sha "$work/aur/fetch.desktop")/" \
    -e "s/@SHA_ICON@/$(sha "$work/aur/fetch.png")/" \
    -e "s/@SHA_LICENSE@/$(sha "$work/aur/LICENSE")/" \
    "$root/desktop/packaging/aur/PKGBUILD.in" > "$work/aur/PKGBUILD"

# makepkg refuses root and needs Arch: write .SRCINFO in the container, as the Arch package build does.
docker run --rm -v "$work/aur:/pkg" -e HOST_UID="$(( $(id -u) == 0 ? 1000 : $(id -u) ))" archlinux:base-devel \
    bash -euc 'useradd -m -u "$HOST_UID" -o builder; cd /pkg; runuser -u builder -- makepkg --printsrcinfo > /tmp/SRCINFO; cp /tmp/SRCINFO /pkg/.SRCINFO'

cd "$work/aur"
git add PKGBUILD .SRCINFO fetch.desktop fetch.png LICENSE
if git diff --cached --quiet; then
    echo "The AUR package is already at $pkgver."
    exit 0
fi
git -c user.name="TheShield2594" -c user.email="82059300+TheShield2594@users.noreply.github.com" commit -q -m "Update to $pkgver"
if [[ "${FETCH_AUR_DRY_RUN:-}" == "1" ]]; then
    echo "Dry run: not pushed. The package is in $work/aur."
    exit 0
fi
git push origin HEAD:master
