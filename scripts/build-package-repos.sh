#!/usr/bin/env bash
# Builds Fetch's APT and RPM repositories for GitHub Pages (pages.yml) from the newest stable
# releases' Linux packages.
#
#   GH_TOKEN=... FETCH_REPO_GPG_PRIVATE_KEY="$(cat key.asc)" scripts/build-package-repos.sh <site-dir>
#
# Into <site-dir> (the Pages root, https://theshield2594.github.io/fetch):
#   dists/stable/…, pool/main/f/fetch/*.deb   the APT repository (suite stable, component main)
#   rpm/*.rpm, rpm/repodata/…, rpm/fetch.repo  the RPM repository for dnf and zypper
#   fetch.gpg, fetch.asc                       the signing key, binary (apt) and armored (rpm)
#   fetch.sources                              the deb822 entry apt users drop in sources.list.d
#
# Both repositories' metadata is signed with FETCH_REPO_GPG_PRIVATE_KEY (armored; its passphrase,
# if any, in FETCH_REPO_GPG_PASSPHRASE). The desktop app's update check recognises these
# repositories by their URL (UpdateChecker.APT_REPO_HOST). Pages caps a site at 1 GB, hence only
# the newest FETCH_REPO_RELEASES (default 2) stable releases.
set -euo pipefail

out="${1:?site directory}"
mkdir -p "$out"
out="$(realpath "$out")"
repo="${GITHUB_REPOSITORY:-TheShield2594/fetch}"
keep="${FETCH_REPO_RELEASES:-2}"
base_url="${FETCH_REPO_URL:-https://theshield2594.github.io/fetch}"
: "${FETCH_REPO_GPG_PRIVATE_KEY:?the repository signing key (armored)}"

export GNUPGHOME="$(mktemp -d)"
trap 'rm -rf "$GNUPGHOME"' EXIT
printf '%s\n' "$FETCH_REPO_GPG_PRIVATE_KEY" | gpg --batch --quiet --import
key_id="$(gpg --batch --list-secret-keys --with-colons | awk -F: '$1 == "fpr" { print $10; exit }')"
[[ -n "$key_id" ]] || { echo "No secret key in FETCH_REPO_GPG_PRIVATE_KEY" >&2; exit 1; }
sign() { gpg --batch --yes --pinentry-mode loopback --passphrase "${FETCH_REPO_GPG_PASSPHRASE:-}" --local-user "$key_id" "$@"; }

# The newest stable releases that carry Linux packages.
tags="$(gh api "repos/$repo/releases?per_page=30" --jq '
    [.[] | select(.draft | not) | select(.prerelease | not)
         | select(.tag_name | test("^v[0-9]+\\.[0-9]+\\.[0-9]+$"))
         | select(any(.assets[]; .name | endswith("-linux-amd64.deb")))
    ] | .[].tag_name' | head -n "$keep")"
[[ -n "$tags" ]] || echo "::warning::No stable release with Linux packages yet; the repositories are empty."

pool="$out/pool/main/f/fetch"
mkdir -p "$pool" "$out/rpm"
# Downloads release [tag]'s asset [name] into [dir]; fails if there's none (unless [optional]).
fetch_asset() {
    local tag="$1" pattern="$2" dir="$3" optional="${4:-}" url
    url="$(gh api "repos/$repo/releases/tags/$tag" --jq ".assets[] | select(.name | test(\"$pattern\")) | .browser_download_url" | head -n 1)"
    if [[ -z "$url" ]]; then
        [[ -n "$optional" ]] && return 1
        echo "Release $tag has no asset matching $pattern" >&2
        exit 1
    fi
    (cd "$dir" && curl -fsSLO "$url")
}

for tag in $tags; do
    echo "Adding $tag"
    fetch_asset "$tag" '-linux-amd64\\.deb$' "$pool"
    fetch_asset "$tag" '-linux-x86_64\\.rpm$' "$out/rpm"
    # The checksums CI wrote, where the release has them (releases before SHA256SUMS don't).
    rm -f "$GNUPGHOME/SHA256SUMS"
    if fetch_asset "$tag" '^SHA256SUMS$' "$GNUPGHOME" optional; then
        (cd "$pool" && grep -- "fetch-$tag-linux-amd64.deb\$" "$GNUPGHOME/SHA256SUMS" | sha256sum -c -)
        (cd "$out/rpm" && grep -- "fetch-$tag-linux-x86_64.rpm\$" "$GNUPGHOME/SHA256SUMS" | sha256sum -c -)
    fi
done

# APT: Packages for amd64, then a signed Release (InRelease, and Release.gpg for old apt).
dist="$out/dists/stable"
mkdir -p "$dist/main/binary-amd64"
(cd "$out" && apt-ftparchive packages pool/main > "dists/stable/main/binary-amd64/Packages")
gzip -9kf "$dist/main/binary-amd64/Packages"
apt-ftparchive \
    -o APT::FTPArchive::Release::Origin="Fetch" \
    -o APT::FTPArchive::Release::Label="Fetch" \
    -o APT::FTPArchive::Release::Suite="stable" \
    -o APT::FTPArchive::Release::Codename="stable" \
    -o APT::FTPArchive::Release::Architectures="amd64" \
    -o APT::FTPArchive::Release::Components="main" \
    -o APT::FTPArchive::Release::Description="Fetch for desktop" \
    release "$dist" > "$GNUPGHOME/Release"
mv "$GNUPGHOME/Release" "$dist/Release"
sign --clearsign --output "$dist/InRelease" "$dist/Release"
sign --armor --detach-sign --output "$dist/Release.gpg" "$dist/Release"

gpg --batch --export "$key_id" > "$out/fetch.gpg"
gpg --batch --armor --export "$key_id" > "$out/fetch.asc"
cat > "$out/fetch.sources" <<SOURCES
Types: deb
URIs: $base_url
Suites: stable
Components: main
Architectures: amd64
Signed-By: /etc/apt/keyrings/fetch.gpg
SOURCES

# RPM: repodata with a signed repomd.xml. The packages themselves aren't signed (jpackage builds
# them); repo_gpgcheck covers them, as the signed metadata carries each package's checksum.
createrepo_c --quiet "$out/rpm"
sign --armor --detach-sign --output "$out/rpm/repodata/repomd.xml.asc" "$out/rpm/repodata/repomd.xml"
cat > "$out/rpm/fetch.repo" <<REPO
[fetch]
name=Fetch
baseurl=$base_url/rpm
enabled=1
gpgcheck=0
repo_gpgcheck=1
gpgkey=$base_url/fetch.asc
REPO

du -sh "$out"
find "$out/pool" "$out/rpm" -name '*.deb' -o -name '*.rpm' | sort
