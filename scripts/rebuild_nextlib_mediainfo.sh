#!/usr/bin/env bash
# Rebuilds the native libraries inside app/libs/nextlib-mediainfo-local.aar from source (#1728),
# keeping its Java classes, which are byte for byte the ones in nextlib's published release.
#
# Upstream links libmediainfo.so against its own libavcodec.so, libavformat.so and so on. mpv ships
# libraries with the same names from another FFmpeg version, and an APK can hold only one of each, so
# here FFmpeg and mbedTLS are linked into libmediainfo.so instead.
#
# It opens stream addresses, so FFmpeg and mbedTLS have to stay on releases that still get security
# fixes: raise their versions and checksums below (https://ffmpeg.org/security.html) and run this.
#
# Sources:
#   - anilbeesetti/nextlib v1.9.1-0.11.0, mediainfo/ (its C++ code, unchanged)
#   - FFmpeg 6.1 and mbedTLS 3.6 (LTS), configured as in nextlib's ffmpeg/setup.sh, except that they
#     are static, VP8 and VP9 use FFmpeg's own decoders instead of libvpx, and assembly is off
#
# The original AAR had FFmpeg 6.0 and mbedTLS 3.4.1, and with those this gives exactly the symbols it
# exported, on every ABI. The result doesn't depend on the folder or the day it is built in, so the
# checksum in app/libs/README.md can be checked.
#
# Needs: git, curl, cmake, ninja, make, zip and NDK r25c in $ANDROID_NDK_HOME.
# Usage: scripts/rebuild_nextlib_mediainfo.sh [workdir]
set -euo pipefail

NEXTLIB_COMMIT=302adbfa91adfc12f04a3eeb74341ba7c629bbf3
FFMPEG_VERSION=6.1.7
FFMPEG_SHA256=6925269db03c59a50600d93c1fe6454ec4e75437d8e43e1e6e9340dd371d72b0
MBEDTLS_VERSION=3.6.8
MBEDTLS_SHA256=bc54b818e87f49c0b3281dd85d24adaede0e63b4e822e3fbd49c005a38b9595b
NDK_REVISION=25.2.9519653
API=23
ABIS=(armeabi-v7a arm64-v8a x86 x86_64)
DECODERS=(vorbis opus flac alac pcm_mulaw pcm_alaw mp3 amrnb amrwb aac ac3 eac3 dca mlp truehd
  h264 hevc mpeg2video mpegvideo vp8 vp9)

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
AAR="$ROOT/app/libs/nextlib-mediainfo-local.aar"
WORK="${1:-$(mktemp -d)}"
NDK="${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME to NDK r25c}"
grep -q "Pkg.Revision = $NDK_REVISION" "$NDK/source.properties" || { echo "Needs NDK $NDK_REVISION (r25c)" >&2; exit 1; }
BIN="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
JOBS=$(( ($(nproc) + ${#ABIS[@]} - 1) / ${#ABIS[@]} ))

mkdir -p "$WORK"
WORK="$(cd "$WORK" && pwd)"
cd "$WORK"

fetch() { # url, sha256, file
  [ -f "$3" ] || curl -fsSL --retry 3 -o "$3" "$1"
  echo "$2  $3" | sha256sum -c --quiet -
  tar -xf "$3"
}
fetch "https://ffmpeg.org/releases/ffmpeg-$FFMPEG_VERSION.tar.gz" "$FFMPEG_SHA256" ffmpeg.tar.gz
fetch "https://github.com/Mbed-TLS/mbedtls/releases/download/mbedtls-$MBEDTLS_VERSION/mbedtls-$MBEDTLS_VERSION.tar.bz2" "$MBEDTLS_SHA256" mbedtls.tar.bz2
[ -d nextlib ] || git clone -q https://github.com/anilbeesetti/nextlib.git nextlib
git -C nextlib checkout -q "$NEXTLIB_COMMIT"

build_abi() {
  local abi=$1 triple arch cpu
  case $abi in
    armeabi-v7a) triple=armv7a-linux-androideabi arch=arm cpu=armv7-a ;;
    arm64-v8a) triple=aarch64-linux-android arch=aarch64 cpu=armv8-a ;;
    x86) triple=i686-linux-android arch=i686 cpu=i686 ;;
    x86_64) triple=x86_64-linux-android arch=x86_64 cpu=x86-64 ;;
  esac
  local out="$WORK/$abi" cc="$BIN/$triple$API-clang"
  rm -rf "$out" && mkdir -p "$out/ffmpeg"

  cmake -S "mbedtls-$MBEDTLS_VERSION" -B "$out/mbedtls" -G Ninja \
    -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI="$abi" -DANDROID_PLATFORM="android-$API" -DCMAKE_BUILD_TYPE=Release \
    -DCMAKE_C_FLAGS="-ffile-prefix-map=$WORK=." \
    -DCMAKE_INSTALL_PREFIX="$out/deps" -DENABLE_TESTING=OFF -DENABLE_PROGRAMS=OFF
  ninja -C "$out/mbedtls" -j "$JOBS" install

  (
    cd "$out/ffmpeg"
    "$WORK/ffmpeg-$FFMPEG_VERSION/configure" --prefix="$out/deps" \
      --enable-cross-compile --target-os=android --arch="$arch" --cpu="$cpu" \
      --cc="$cc" --cxx="$cc++" --nm="$BIN/llvm-nm" --ar="$BIN/llvm-ar" \
      --ranlib="$BIN/llvm-ranlib" --strip="$BIN/llvm-strip" --pkg-config=false \
      --extra-cflags="-O3 -fPIC -ffile-prefix-map=$WORK=. -I$out/deps/include" --extra-ldflags="-L$out/deps/lib" \
      --enable-static --disable-shared --enable-pic --disable-doc --disable-programs --disable-debug \
      --disable-everything --disable-vulkan --disable-avdevice --disable-postproc --disable-avfilter \
      --disable-symver --enable-parsers --enable-demuxers --enable-swresample --enable-avformat \
      --enable-protocol=file,http,https,mmsh,mmst,pipe,rtmp,rtmps,rtmpt,rtmpts,rtp,tls \
      --enable-version3 --enable-mbedtls --disable-asm "${DECODERS[@]/#/--enable-decoder=}"
    make -j "$JOBS" install
  )

  # The archives reference each other, hence the group. -Bsymbolic keeps the library on its own
  # FFmpeg, never mpv's, at run time.
  local cpp="$WORK/nextlib/mediainfo/src/main/cpp"
  mkdir -p "$WORK/out/jni/$abi"
  "$cc++" -shared -fPIC -O2 -DNDEBUG -ffile-prefix-map="$WORK"=. -static-libstdc++ -I"$out/deps/include" \
    "$cpp"/{main,mediainfo,utils,frame_loader_context,frame_extractor}.cpp \
    -Wl,--start-group "$out"/deps/lib/lib{avformat,avcodec,swresample,swscale,avutil,mbedtls,mbedx509,mbedcrypto}.a -Wl,--end-group \
    -llog -ljnigraphics -landroid -lz -lm \
    -Wl,-soname,libmediainfo.so -Wl,-Bsymbolic -Wl,--no-undefined -Wl,--build-id=sha1 -Wl,-z,max-page-size=16384 \
    -o "$out/libmediainfo.so"
  "$BIN/llvm-strip" --strip-unneeded -o "$WORK/out/jni/$abi/libmediainfo.so" "$out/libmediainfo.so"
}

rm -rf out
pids=()
for abi in "${ABIS[@]}"; do
  build_abi "$abi" > "$WORK/$abi.log" 2>&1 &
  pids+=($!)
done
for i in "${!ABIS[@]}"; do
  wait "${pids[$i]}" || { tail -30 "$WORK/${ABIS[$i]}.log" >&2; echo "${ABIS[$i]} failed" >&2; exit 1; }
done

find out -exec env TZ=UTC touch -d '1980-01-01 00:00:00' {} +
(cd out && TZ=UTC zip -q -X "$AAR" jni/*/libmediainfo.so)
python3 "$ROOT/scripts/check_16kb_alignment.py" "$AAR"
sha256sum "$AAR"
