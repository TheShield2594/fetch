#!/usr/bin/env bash
# Rebuilds the native libraries of the AV1, FFmpeg and MPEG-H decoder AARs in app/libs from pinned
# sources (#1728) and compares them with the ones checked in. With --write it puts them in the AARs.
# The Java classes are kept: app/libs/README.md says where they come from.
#
# Sources:
#   av1     androidx/media 1.8.0 (the JNI wrapper), libgav1 main at a0774c7, cpu_features, Abseil
#   mpegh   androidx/media 1.8.0 (the JNI wrapper), Fraunhofer mpeghdec r4.0.1
#   ffmpeg  ffmpeg-decoder-downmix/src/main/jni in this repo, FFmpeg 7.1: keep it on the series' newest release,
#           which has its security fixes (https://ffmpeg.org/security.html)
#
# The comparison leaves out the build ID and the compiler's name, which don't affect the code.
#
# Needs: git, curl, cmake, ninja, make, zip, unzip, and NDK 27.0.12077973 (av1, mpegh) and
# 29.0.14206865 (ffmpeg) in $ANDROID_HOME/ndk.
# Usage: scripts/rebuild_media3_decoders.sh [--write] [av1|mpegh|ffmpeg ...]   ($WORK: build folder)
set -euo pipefail

MEDIA3_COMMIT=b7bbc6e2bc3e45ff3ed99884c114c50f03bba5c9 # 1.8.0
LIBGAV1_COMMIT=a0774c7f2b727de2bf028f61e9e9318ea7b9212c # main, December 2026
CPU_FEATURES_COMMIT=d3b2440fcfc25fe8e6d0d4a85f06d68e98312f5b # v0.10.1
ABSEIL_COMMIT=273292d1cfc0a94a65082ee350509af1d113344d # 20220623.0
MPEGHDEC_COMMIT=4448b69738da2fa5f2f2f2b0ce29eea32509e046 # r4.0.1
FFMPEG_VERSION=7.1.6
FFMPEG_SHA256=1a7aae86579728e9516fd3736771f513d25643fd205beb0feda7672bd06be7d8
FFMPEG_DECODERS=(vorbis opus flac alac pcm_mulaw pcm_alaw mp3 amrnb amrwb aac ac3 eac3 dca mlp truehd)
ABIS=(armeabi-v7a arm64-v8a x86 x86_64)

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
NDK27="${ANDROID_HOME:?Set ANDROID_HOME to the Android SDK}/ndk/27.0.12077973"
NDK29="$ANDROID_HOME/ndk/29.0.14206865"
WRITE=false
if [ "${1:-}" = --write ]; then WRITE=true; shift; fi
LIBS=("$@")
[ ${#LIBS[@]} -gt 0 ] || LIBS=(av1 mpegh ffmpeg)
WORK="${WORK:-$(mktemp -d)}"
mkdir -p "$WORK"
WORK="$(cd "$WORK" && pwd)"
cd "$WORK"

checkout() { # url, commit, folder
  [ -d "$3/.git" ] || git init -q "$3"
  git -C "$3" cat-file -e "$2^{commit}" 2>/dev/null || git -C "$3" fetch -q --depth 1 "$1" "$2"
  git -C "$3" checkout -q "$2"
}

build() { # library, ndk, target, api, cmake arguments...
  local lib=$1 ndk=$2 target=$3 api=$4 abi so="lib$3.so"
  shift 4
  for abi in "${ABIS[@]}"; do
    cmake -S "$lib/jni" -B "$lib/build-$abi" -G Ninja \
      -DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake" \
      -DANDROID_ABI="$abi" -DANDROID_PLATFORM="android-$api" "$@"
    ninja -C "$lib/build-$abi" "$target"
    mkdir -p "$lib/out/jni/$abi"
    "$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip" --strip-unneeded \
      -o "$lib/out/jni/$abi/$so" "$lib/build-$abi/$so"
  done
}

prepare_av1() {
  cp -r media/libraries/decoder_av1/src/main/jni av1/jni
  checkout https://chromium.googlesource.com/codecs/libgav1 "$LIBGAV1_COMMIT" av1/jni/libgav1
  checkout https://github.com/google/cpu_features.git "$CPU_FEATURES_COMMIT" av1/jni/cpu_features
  checkout https://github.com/abseil/abseil-cpp.git "$ABSEIL_COMMIT" av1/jni/libgav1/third_party/abseil-cpp
}
build_av1() {
  build av1 "$NDK27" gav1JNI 21 -DCMAKE_BUILD_TYPE=Release -DBUILD_TESTING=OFF
}

prepare_mpegh() {
  cp -r media/libraries/decoder_mpegh/src/main/jni mpegh/jni
  checkout https://github.com/Fraunhofer-IIS/mpeghdec.git "$MPEGHDEC_COMMIT" mpegh/jni/libmpegh
}
build_mpegh() {
  # The prefix keeps mpeghdec apart from a libfdk-aac in the same binary. There is none here, and
  # r4.0.1 looks for its header in the wrong folder when it is built as part of another project.
  build mpegh "$NDK27" mpeghJNI 21 -DCMAKE_BUILD_TYPE=RelWithDebInfo -Dmpeghdec_SYMBOL_PREFIX=OFF
}

prepare_ffmpeg() {
  cp -r "$ROOT/ffmpeg-decoder-downmix/src/main/jni" ffmpeg/jni
  [ -f ffmpeg.tar.gz ] || curl -fsSL --retry 3 -o ffmpeg.tar.gz "https://ffmpeg.org/releases/ffmpeg-$FFMPEG_VERSION.tar.gz"
  echo "$FFMPEG_SHA256  ffmpeg.tar.gz" | sha256sum -c --quiet -
  tar -xzf ffmpeg.tar.gz -C ffmpeg/jni
  mv "ffmpeg/jni/ffmpeg-$FFMPEG_VERSION" ffmpeg/jni/ffmpeg
}
build_ffmpeg() {
  bash ffmpeg/jni/build_ffmpeg.sh "$WORK/ffmpeg" "$NDK29" linux-x86_64 24 "${FFMPEG_DECODERS[@]}"
  build ffmpeg "$NDK29" ffmpegJNI 24 -DCMAKE_BUILD_TYPE=RelWithDebInfo \
    -DFFMPEG_SOURCE_DIR="$WORK/ffmpeg/jni/ffmpeg" -DFFMPEG_BUILD_DIR="$WORK/ffmpeg/jni/ffmpeg/android-libs"
}

checkout https://github.com/androidx/media.git "$MEDIA3_COMMIT" media
pids=()
for lib in "${LIBS[@]}"; do
  rm -rf "$lib" && mkdir "$lib"
  "prepare_$lib"
  (set -e; "build_$lib") > "$lib.log" 2>&1 &
  pids+=($!)
done
for i in "${!LIBS[@]}"; do
  wait "${pids[$i]}" || { tail -30 "${LIBS[$i]}.log" >&2; echo "${LIBS[$i]} failed" >&2; exit 1; }
done

code_only() { # file, output
  "$NDK29/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-objcopy" \
    --remove-section=.comment --remove-section=.note.gnu.build-id "$1" "$2"
}
different=0
for lib in "${LIBS[@]}"; do
  aar="$ROOT/app/libs/lib-decoder-$lib-release.aar"
  unzip -q "$aar" 'jni/*' -d "$lib/old"
  for new in "$lib"/out/jni/*/*.so; do
    old="$lib/old/${new#"$lib/out/"}"
    code_only "$old" old.so
    code_only "$new" new.so
    if cmp -s old.so new.so; then echo "same      ${new#"$lib/out/jni/"}"; else echo "different ${new#"$lib/out/jni/"}"; different=1; fi
  done
  if $WRITE; then
    find "$lib/out" -exec env TZ=UTC touch -d '1980-01-01 00:00:00' {} +
    (cd "$lib/out" && TZ=UTC zip -q -X "$aar" jni/*/*.so)
    python3 "$ROOT/scripts/check_16kb_alignment.py" "$aar"
    sha256sum "$aar"
  fi
done
$WRITE || exit "$different"
