#!/usr/bin/env bash
# Rebuilds libmediainfo.so inside app/libs/nextlib-mediainfo-local.aar, keeping its Java classes.
# Frame rate matching opens the video's address with it, so FFmpeg and Mbed TLS read data from
# whatever server the stream is on and have to follow their security releases: raise the tags and
# commits below to the newest release of each series (https://ffmpeg.org/security.html,
# https://github.com/Mbed-TLS/mbedtls/releases), run this, and update app/libs/README.md.
#
# Sources, each checked against its commit:
#   - nextlib's mediainfo JNI at NEXTLIB_COMMIT, the last with the functions the AAR's classes call
#   - FFmpeg 6.1 (the AAR was built with 6.0, and the JNI is written for that API) and Mbed TLS 3.6,
#     linked statically, with the decoders, containers and protocols the original library had
#
# Needs: git, make, cmake, ninja, nasm, unzip, zip and the NDK in $ANDROID_NDK_HOME (r28+; r29 was used).
# Usage: scripts/rebuild_mediainfo_natives.sh [workdir]
set -euo pipefail

NEXTLIB_COMMIT=edc237a62763ac3bad83c95b20950efae0fd24fa
FFMPEG_TAG=n6.1.7
FFMPEG_COMMIT=64f08760e20e4b48b5278f1cc1f8829f3c198f5c
MBEDTLS_TAG=v3.6.8
MBEDTLS_COMMIT=82e69999f91126589a28b70dd75b69fbcabe2711
MIN_SDK=24
ABIS=(armeabi-v7a arm64-v8a x86 x86_64)
DECODERS=vorbis,opus,flac,alac,pcm_mulaw,pcm_alaw,mp3,amrnb,amrwb,aac,ac3,eac3,dca,mlp,truehd,h264,hevc,mpeg2video,mpegvideo,vp8,vp9
PROTOCOLS=file,http,https,mmsh,mmst,pipe,rtmp,rtmps,rtmpt,rtmpts,rtp,tls

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
AAR="$ROOT/app/libs/nextlib-mediainfo-local.aar"
WORK="${1:-$(mktemp -d)}"
NDK="${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME to an NDK r28 or newer}"
BIN="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
JOBS="$(nproc)"

mkdir -p "$WORK"
cd "$WORK"

# fetch <directory> <repository> <ref> <commit>
fetch() {
  if [ ! -d "$1" ]; then
    git init -q "$1"
    git -C "$1" fetch -q --depth 1 "$2" "$3"
    git -C "$1" -c advice.detachedHead=false checkout -q FETCH_HEAD
    git -C "$1" submodule --quiet update --init --depth 1
  fi
  if [ "$(git -C "$1" rev-parse HEAD)" != "$4" ]; then
    echo "$1: $3 is not $4: the tag moved, or the wrong source was fetched" >&2
    exit 1
  fi
}
fetch nextlib https://github.com/anilbeesetti/nextlib.git "$NEXTLIB_COMMIT" "$NEXTLIB_COMMIT"
fetch ffmpeg https://github.com/FFmpeg/FFmpeg.git "refs/tags/$FFMPEG_TAG" "$FFMPEG_COMMIT"
fetch mbedtls https://github.com/Mbed-TLS/mbedtls.git "refs/tags/$MBEDTLS_TAG" "$MBEDTLS_COMMIT"

symbols() { "$BIN/llvm-nm" "$@" 2> /dev/null | awk '{ print $NF }' | sort -u; }
# The functions the AAR's Java classes call, which the new library has to export too.
exports() { symbols -D --defined-only "$1" | grep -E '^(Java_|JNI_)'; }

rm -rf out && mkdir -p out/jni old
unzip -qo "$AAR" 'jni/*' -d old
for abi in "${ABIS[@]}"; do
  case "$abi" in
    armeabi-v7a) target=armv7a-linux-androideabi arch=arm cpu=armv7-a extra=() ;;
    arm64-v8a) target=aarch64-linux-android arch=aarch64 cpu=armv8-a extra=() ;;
    x86) target=i686-linux-android arch=x86 cpu=i686 extra=(--disable-asm) ;;
    x86_64) target=x86_64-linux-android arch=x86_64 cpu=x86-64 extra=() ;;
  esac
  prefix="$WORK/prefix/$abi"
  log="$WORK/build-$abi.log"
  echo "Building $abi (log: $log)"
  {
    cmake -S mbedtls -B "mbedtls-$abi" -G Ninja \
      -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
      -DANDROID_ABI="$abi" -DANDROID_PLATFORM="android-$MIN_SDK" -DCMAKE_BUILD_TYPE=Release \
      -DCMAKE_INSTALL_PREFIX="$prefix" -DCMAKE_POSITION_INDEPENDENT_CODE=ON \
      -DENABLE_TESTING=OFF -DENABLE_PROGRAMS=OFF
    ninja -C "mbedtls-$abi" install

    mkdir -p "ffmpeg-$abi"
    (
      cd "ffmpeg-$abi"
      ../ffmpeg/configure \
        --prefix="$prefix" --enable-cross-compile --target-os=android --arch="$arch" --cpu="$cpu" \
        --cc="$BIN/$target$MIN_SDK-clang" --cxx="$BIN/$target$MIN_SDK-clang++" \
        --nm="$BIN/llvm-nm" --ar="$BIN/llvm-ar" --ranlib="$BIN/llvm-ranlib" --strip="$BIN/llvm-strip" \
        --extra-cflags="-O3 -fPIC -I$prefix/include" --extra-ldflags="-L$prefix/lib" \
        --enable-static --disable-shared --enable-pic \
        --disable-doc --disable-programs --disable-debug --disable-everything --disable-vulkan \
        --disable-avdevice --disable-postproc --disable-avfilter --disable-symver \
        --enable-parsers --enable-demuxers --enable-swresample --enable-avformat \
        --enable-protocol="$PROTOCOLS" --enable-decoder="$DECODERS" \
        --enable-version3 --enable-mbedtls \
        ${extra[@]+"${extra[@]}"}
      make -j"$JOBS" install
    )

    # -Bsymbolic: FFmpeg's assembly addresses its own data directly. Nothing but the JNI functions
    # is exported, so this FFmpeg can't be mixed up with the one mpv brings.
    mkdir -p "out/jni/$abi"
    cpp=nextlib/mediainfo/src/main/cpp
    "$BIN/$target$MIN_SDK-clang++" -shared -fPIC -O2 -I"$prefix/include" -o "$WORK/libmediainfo-$abi.so" \
      "$cpp"/{main,mediainfo,utils,frame_loader_context,frame_extractor}.cpp \
      -Wl,-soname,libmediainfo.so -Wl,-Bsymbolic -Wl,--exclude-libs,ALL -Wl,--no-undefined \
      -Wl,-z,max-page-size=16384 -static-libstdc++ \
      -L"$prefix/lib" -lavformat -lavcodec -lswscale -lswresample -lavutil \
      -lmbedtls -lmbedx509 -lmbedcrypto -llog -ljnigraphics -lz -lm
    "$BIN/llvm-strip" --strip-unneeded -o "out/jni/$abi/libmediainfo.so" "$WORK/libmediainfo-$abi.so"
  } > "$log" 2>&1 || { tail -30 "$log" >&2; exit 1; }

  if ! diff <(exports "old/jni/$abi/libmediainfo.so") <(exports "out/jni/$abi/libmediainfo.so"); then
    echo "$abi: the rebuilt library doesn't export what the AAR's classes call" >&2
    exit 1
  fi
done

(cd out && zip -q -X "$AAR" jni/*/libmediainfo.so)
python3 "$ROOT/scripts/check_16kb_alignment.py" "$AAR"
sha256sum "$AAR"
