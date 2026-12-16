#!/usr/bin/env bash
# Builds libfetch_re2.a: Google's RE2 and fetch_re2.cc, for one Apple platform (or this machine).
#
#   build-re2.sh <tvos|tvos-simulator|host> <output dir> <download cache dir>
#
# RE2's source comes from the `re2` npm package 1.19.2, which carries Google's RE2 (from the last
# releases before RE2 needed Abseil) as a git submodule in vendor/. The tarball is checked against
# the SHA-256 below before anything in it is used. Without Abseil, RE2 is a couple of dozen C++
# files that clang builds directly, for tvOS as for anything else.
set -euo pipefail

platform="$1"
out="$2"
cache="$3"

RE2_TARBALL_URL="https://registry.npmjs.org/re2/-/re2-1.19.2.tgz"
RE2_TARBALL_SHA256="ade4e920e33efbb6ba8c697d4fd42176bd9d29d6e9719a76d1cf5ceff28b00b8"
TVOS_MIN="17.0"

here="$(cd "$(dirname "$0")" && pwd)"
mkdir -p "$out" "$cache"

tarball="$cache/re2-1.19.2.tgz"
if [ ! -f "$tarball" ] || ! echo "$RE2_TARBALL_SHA256  $tarball" | shasum -a 256 -c - >/dev/null 2>&1; then
  curl -fsSL --retry 3 -o "$tarball.part" "$RE2_TARBALL_URL"
  mv "$tarball.part" "$tarball"
fi
echo "$RE2_TARBALL_SHA256  $tarball" | shasum -a 256 -c - >/dev/null || {
  echo "build-re2.sh: $RE2_TARBALL_URL doesn't match its pinned SHA-256" >&2
  exit 1
}

src="$cache/re2-1.19.2"
if [ ! -f "$src/.unpacked" ]; then
  rm -rf "$src"
  mkdir -p "$src"
  tar -xzf "$tarball" -C "$src" --strip-components=2 package/vendor
  touch "$src/.unpacked"
fi

case "$platform" in
  tvos)
    cxx=(xcrun -sdk appletvos clang++ -target "arm64-apple-tvos$TVOS_MIN")
    ;;
  tvos-simulator)
    cxx=(xcrun -sdk appletvsimulator clang++ -target "arm64-apple-tvos$TVOS_MIN-simulator")
    ;;
  host)
    cxx=("${CXX:-c++}" -fPIC)
    ;;
  *)
    echo "build-re2.sh: unknown platform $platform" >&2
    exit 2
    ;;
esac

# RE2's library sources (its Makefile's RE2_OFILES), and the shim.
sources=(
  util/rune.cc util/strutil.cc
  re2/bitmap256.cc re2/bitstate.cc re2/compile.cc re2/dfa.cc re2/filtered_re2.cc
  re2/mimics_pcre.cc re2/nfa.cc re2/onepass.cc re2/parse.cc re2/perl_groups.cc
  re2/prefilter.cc re2/prefilter_tree.cc re2/prog.cc re2/re2.cc re2/regexp.cc re2/set.cc
  re2/simplify.cc re2/stringpiece.cc re2/tostring.cc re2/unicode_casefold.cc
  re2/unicode_groups.cc
)

objects="$out/obj"
rm -rf "$objects"
mkdir -p "$objects"
flags=(-std=c++11 -O2 -DNDEBUG -fvisibility=hidden -I "$src" -I "$here")
for file in "${sources[@]}"; do
  "${cxx[@]}" "${flags[@]}" -c "$src/$file" -o "$objects/$(echo "$file" | tr / _).o"
done
"${cxx[@]}" "${flags[@]}" -c "$here/fetch_re2.cc" -o "$objects/fetch_re2.o"

rm -f "$out/libfetch_re2.a"
if [ "$platform" = host ]; then
  ar rcs "$out/libfetch_re2.a" "$objects"/*.o
else
  xcrun libtool -static -o "$out/libfetch_re2.a" "$objects"/*.o
fi
echo "build-re2.sh: $out/libfetch_re2.a"
