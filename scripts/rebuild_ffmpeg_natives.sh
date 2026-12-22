#!/usr/bin/env bash
# Rebuilds the native libraries inside app/libs/lib-decoder-ffmpeg-release.aar from a newer FFmpeg,
# keeping its Java classes. FFmpeg decodes audio out of whatever file is played, so it has to
# follow FFmpeg's security releases: raise FFMPEG_TAG and FFMPEG_COMMIT to the newest release of
# the series (https://ffmpeg.org/security.html), run this, and update app/libs/README.md.
#
# Sources:
#   - FFmpeg at FFMPEG_TAG, checked against FFMPEG_COMMIT
#   - ffmpeg-decoder-downmix/src/main/jni in this repo (the patched Media3 JNI wrapper)
#
# Needs: git, make, cmake, ninja, unzip, zip and the NDK in $ANDROID_NDK_HOME (r28+; r29 was used).
# Usage: scripts/rebuild_ffmpeg_natives.sh [workdir]
set -euo pipefail

FFMPEG_TAG=n7.1.6
FFMPEG_COMMIT=bfc1195a2bc9b3d88cd4d1fddfb23193a6ef08ee
MIN_SDK=24
ABIS=(armeabi-v7a arm64-v8a x86 x86_64)
DECODERS=(vorbis opus flac alac pcm_mulaw pcm_alaw mp3 amrnb amrwb aac ac3 eac3 dca mlp truehd)

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
AAR="$ROOT/app/libs/lib-decoder-ffmpeg-release.aar"
JNI="$ROOT/ffmpeg-decoder-downmix/src/main/jni"
WORK="${1:-$(mktemp -d)}"
NDK="${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME to an NDK r28 or newer}"
BIN="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"

mkdir -p "$WORK/jni"
cd "$WORK"
if [ ! -d jni/ffmpeg ]; then
  git -c advice.detachedHead=false clone -q --depth 1 --branch "$FFMPEG_TAG" https://github.com/FFmpeg/FFmpeg.git jni/ffmpeg
fi
if [ "$(git -C jni/ffmpeg rev-parse HEAD)" != "$FFMPEG_COMMIT" ]; then
  echo "$FFMPEG_TAG is not $FFMPEG_COMMIT: the tag moved, or the wrong source was fetched" >&2
  exit 1
fi

bash "$JNI/build_ffmpeg.sh" "$WORK" "$NDK" linux-x86_64 "$MIN_SDK" "${DECODERS[@]}" > ffmpeg-build.log 2>&1 \
  || { tail -30 ffmpeg-build.log >&2; exit 1; }

# The functions the AAR's Java classes call, which the new library has to export too.
exports() { "$BIN/llvm-nm" -D --defined-only "$1" | awk '$3 ~ /^(Java_|JNI_)/ { print $3 }' | sort; }

rm -rf out && mkdir -p out/jni old
unzip -qo "$AAR" 'jni/*' -d old
for abi in "${ABIS[@]}"; do
  cmake -S "$JNI" -B "build-$abi" -G Ninja \
    -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI="$abi" -DANDROID_PLATFORM="android-$MIN_SDK" -DCMAKE_BUILD_TYPE=Release \
    -DFFMPEG_SOURCE_DIR="$WORK/jni/ffmpeg" -DFFMPEG_BUILD_DIR="$WORK/jni/ffmpeg/android-libs" > /dev/null
  ninja -C "build-$abi" ffmpegJNI > /dev/null
  mkdir -p "out/jni/$abi"
  "$BIN/llvm-strip" --strip-unneeded -o "out/jni/$abi/libffmpegJNI.so" "build-$abi/libffmpegJNI.so"
  if ! diff <(exports "old/jni/$abi/libffmpegJNI.so") <(exports "out/jni/$abi/libffmpegJNI.so"); then
    echo "$abi: the rebuilt library doesn't export what the AAR's classes call" >&2
    exit 1
  fi
done

(cd out && zip -q -X "$AAR" jni/*/libffmpegJNI.so)
python3 "$ROOT/scripts/check_16kb_alignment.py" "$AAR"
sha256sum "$AAR"
