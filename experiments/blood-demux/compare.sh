#!/usr/bin/env bash
# Checks the Blood reader against ffprobe, and with --exoplayer against Media3's own extractors.
#   experiments/blood-demux/compare.sh [--exoplayer]
# Needs Blood (see README.md) and ffmpeg; --exoplayer also needs a JDK and downloads about 145 MB once.
set -euo pipefail
cd "$(dirname "$0")"
want="0.0.28"
have="$(blood --version | awk '{print $2}')"
[ "$have" = "$want" ] || echo "note: README.md's results are from Blood $want, this is $have" >&2

out=build
mkdir -p "$out"
blood check
blood test
blood build -o "$out/blood-demux"

fail=0
same() { # same NAME EXPECTED ACTUAL
  if [ "$2" = "$3" ]; then echo "ok    $1"; else echo "DIFF  $1"; diff <(echo "$2") <(echo "$3") | head -10; fail=1; fi
}

if [ ! -f "$out/sample.mp4" ]; then
  for t in 1 2; do
    for i in $(seq 0 59); do
      printf '%d\n00:%02d:%02d,%03d --> 00:%02d:%02d,900\nTrack %d line %d\n\n' \
        $((i + 1)) $((i / 60)) $((i % 60)) $((t * 100 + i)) $((i / 60)) $((i % 60)) "$t" "$i"
    done > "$out/$t.srt"
  done
  ffmpeg -v error -y -f lavfi -i "testsrc2=s=640x360:r=24" -f lavfi -i "sine=r=48000" \
    -i "$out/1.srt" -i "$out/2.srt" -map 0:v -map 1:a -map 2 -map 3 -t 60 \
    -c:v libx264 -preset veryfast -b:v 2M -g 48 -c:a aac -b:a 96k -c:s srt "$out/sample.mkv"
  ffmpeg -v error -y -i "$out/sample.mkv" -map 0:v -map 0:a -c copy "$out/sample.mp4"
fi

for f in sample.mkv sample.mp4; do
  # Per track, video first: samples, keyframes, bytes.
  expected="$(for s in v a; do
    ffprobe -v error -select_streams $s:0 -show_entries packet=size,flags -of csv=p=0 "$out/$f" |
      awk -F, '{n++; b+=$1; if ($2 ~ /K/) k++} END {print n, k, b}'
  done)"
  actual="$("$out/blood-demux" bench "$out/$f" 1 |
    sed -nE 's/.*samples=([0-9]+) keys=([0-9]+) bytes=([0-9]+).*/\1 \2 \3/p' | head -2)"
  same "$f samples match ffprobe" "$expected" "$actual"
done
for n in 0 1; do
  same "sample.mkv subtitle track $n matches ffprobe" \
    "$(ffprobe -v error -select_streams s:$n -show_entries packet=pts_time,duration_time,size -of csv=p=0 "$out/sample.mkv")" \
    "$("$out/blood-demux" subs "$out/sample.mkv" $n)"
done

if [ "${1:-}" = "--exoplayer" ]; then
  jars="$out/jars"; mkdir -p "$jars"
  google=https://dl.google.com/dl/android/maven2/androidx
  central="${MAVEN_CENTRAL:-https://repo1.maven.org/maven2}"
  get() { # get URL FILE SHA256
    [ -f "$jars/$2" ] || curl -fsSL --retry 3 -o "$jars/$2" "$1"
    echo "$3  $jars/$2" | sha256sum -c --quiet - || { rm -f "$jars/$2"; exit 1; }
  }
  while read -r name sum; do
    if [ ! -f "$jars/media3-$name.jar" ]; then
      curl -fsSL --retry 3 -o "$out/$name.aar" "$google/media3/media3-$name/1.8.0/media3-$name-1.8.0.aar"
      unzip -p "$out/$name.aar" classes.jar > "$jars/media3-$name.jar"
    fi
    echo "$sum  $jars/media3-$name.jar" | sha256sum -c --quiet - || { rm -f "$jars/media3-$name.jar"; exit 1; }
  done <<'SUMS'
common 0b5c16eb4ef834579e3f2bb9bccfe766cee19c7a550284c4051de0e87dbb97af
container ede55527cb3389be6461bedaf41940e6e0f984fef00bb2106be22450eeae964d
database d4b0509ee93605d4d43da2d458e78bbf728f865dbcd00aa2a726f4daf91d5da2
datasource 752dce39b51bcf5c6bc63adf77b1487a868485fb94f085f1f9990d8df1a92ff0
decoder f7901ef50c1b26920192e5768be21f6f92a327720187421bb3a111a7c767a2c1
extractor 5c90a60b138263c5ec6170ba0d847a9bac823aed88dea915172d71cbdf67570e
SUMS
  get "$google/annotation/annotation-jvm/1.8.1/annotation-jvm-1.8.1.jar" annotation.jar 9aab326d9492800991854360ac248f493ce7f7c3183519309b78ace9e240f6f6
  get "$central/com/google/guava/guava/33.3.1-android/guava-33.3.1-android.jar" guava.jar 2c3e41d1b380f2044d257947a3aa82dabf3ae4b978622745254aa18b6cf89ab0
  get "$central/com/google/guava/failureaccess/1.0.2/failureaccess-1.0.2.jar" failureaccess.jar 8a8f81cf9b359e3f6dfa691a1e776985c061ef2f223c9b2c80753e1b458e8064
  get "$central/org/robolectric/android-all/14-robolectric-10818077/android-all-14-robolectric-10818077.jar" zz-android-all.jar 6be2218c6a53fe3c57bc22ebdc723edcb7270a8a6f187545708aa5c0ed813977
  # The stubs replace the few Android classes that need native code, so they come first.
  mkdir -p "$out/classes"
  find exoplayer/stubs -name '*.java' -print0 | xargs -0 javac -nowarn -d "$out/classes"
  javac -nowarn -cp "$out/classes:$jars/*" -d "$out/classes" exoplayer/ExoBench.java
  facts() { grep -oE 'samples=.*' | sed -E 's/ +$//' | head -2; }
  for f in sample.mkv sample.mp4; do
    blood_run="$("$out/blood-demux" bench "$out/$f" 25)"
    exo_run="$(java -Xmx3g -cp "$out/classes:$jars/*" ExoBench "$out/$f" 25 2>/dev/null)"
    # Counts, bytes, last timestamp and a hash of every output byte.
    same "$f output matches ExoPlayer" "$(echo "$exo_run" | facts)" "$(echo "$blood_run" | facts)"
    echo "      Blood      $(echo "$blood_run" | head -1)"
    echo "      ExoPlayer  $(echo "$exo_run" | head -1)"
  done
fi
exit $fail
