#!/usr/bin/env bash
# Rebuilds the screen reader bridge the Linux app bundles: desktop/libs/java-atk-wrapper.jar and
# desktop/resources/linux-x64/libatk-wrapper.so. Java on Linux has no bridge of its own to AT-SPI,
# which Orca reads, and the app's bundled runtime can't see one installed on the system.
#
# Source, pinned: GNOME's java-atk-wrapper 0.44.0 (LGPL 2.1 or later), with three changes made below:
#   - AtkWrapper no longer runs xprop and dbus-send to decide whether to start. Fetch decides that
#     itself (accessibility/ScreenReader.kt) and names the library in fetch.atk.library.
#   - dispatchFocusEvent is public, for accessibility/FocusAnnouncer.kt.
#   - announce(context, text) is new: it has the reader say a message that isn't on a control, for
#     ScreenReader.announce. It does nothing where ATK has no "announcement" signal (before 2.46).
#
# Built against an old GLib API and checked for new symbols, so it loads on Debian 12 and
# Ubuntu 22.04 too.
#
# Needs: a JDK 17 or newer in $JAVA_HOME, gcc, pkg-config, curl, python3 and the headers
# (libatk-bridge2.0-dev on Debian and Ubuntu).
# Usage: scripts/rebuild_atk_wrapper.sh [workdir]
set -euo pipefail

VERSION=0.44.0
SHA256=93d304831660972d5f5b8081c361be80283defe248924ef6c90db90e972ebb44
MAX_GLIBC=2.35

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
JAVA_HOME="${JAVA_HOME:?Set JAVA_HOME to a JDK 17 or newer}"
WORK="${1:-$(mktemp -d)}"
mkdir -p "$WORK"
cd "$WORK"
WORK="$PWD"

tarball="java-atk-wrapper-$VERSION.tar.gz"
[ -f "$tarball" ] || curl -fsSLO "https://download.gnome.org/sources/java-atk-wrapper/${VERSION%.*}/$tarball"
echo "$SHA256  $tarball" | sha256sum -c -
rm -rf "java-atk-wrapper-$VERSION" classes
tar -xzf "$tarball"
cd "java-atk-wrapper-$VERSION"

python3 - <<'PY'
import re
src = "wrapper/org/GNOME/Accessibility/AtkWrapper.java"
text = open(src + ".in").read()
text, loads = re.subn(r'System\.loadLibrary\("atk-wrapper"\);', 'System.load(System.getProperty("fetch.atk.library"));', text)
text, probes = re.subn(r'      Process p = Runtime.*?(?=      java\.util\.List<GarbageCollectorMXBean>)', '      initAtk();\n\n', text, flags=re.S)
text, focus = re.subn(r'  static void dispatchFocusEvent', '  public static void dispatchFocusEvent', text)
text, announce = re.subn(r'(?=  public native static void focusNotify)', '  public native static void announce(AccessibleContext ac, byte[] utf8);\n\n', text)
assert (loads, probes, focus, announce) == (1, 1, 1, 1), "AtkWrapper.java.in changed: check the edits in this script"
open(src, "w").write(text)

native = "jni/src/AtkWrapper.c"
code = open(native).read()
assert all(name in code for name in ("alloc_callback_para", "queue_free_callback_para", "jni_main_idle_add")), \
    "AtkWrapper.c changed: check the edits in this script"
open(native, "w").write(code + r'''
typedef struct _AnnouncePara {
  CallbackPara *para;
  gchar *text;
} AnnouncePara;

static gboolean
announce_handler (gpointer p)
{
  AnnouncePara *announce = (AnnouncePara*)p;
  g_signal_emit_by_name(ATK_OBJECT(announce->para->jaw_impl), "announcement", announce->text);
  queue_free_callback_para(announce->para);
  g_free(announce->text);
  g_free(announce);
  return G_SOURCE_REMOVE;
}

/* The text comes as bytes: JNI's own strings aren't valid UTF-8 for every character. */
JNIEXPORT void
JNICALL Java_org_GNOME_Accessibility_AtkWrapper_announce(JNIEnv *jniEnv,
                                                         jclass jClass,
                                                         jobject jAccContext,
                                                         jbyteArray jUtf8)
{
  if (!jAccContext || !jUtf8 || !g_signal_lookup("announcement", ATK_TYPE_OBJECT))
    return;
  callback_para_process_frees();
  CallbackPara *para = alloc_callback_para(jniEnv, jAccContext);
  if (para == NULL)
    return;
  jsize length = (*jniEnv)->GetArrayLength(jniEnv, jUtf8);
  AnnouncePara *announce = g_new(AnnouncePara, 1);
  announce->para = para;
  announce->text = g_malloc0((gsize)length + 1);
  (*jniEnv)->GetByteArrayRegion(jniEnv, jUtf8, 0, length, (jbyte*)announce->text);
  jni_main_idle_add(announce_handler, announce);
}
''')
PY

# --release 17: the bundled runtime's version.
"$JAVA_HOME/bin/javac" --release 17 -nowarn -d ../classes wrapper/org/GNOME/Accessibility/*.java
# Both stay in the work folder until the checks at the end pass.
jar="$WORK/java-atk-wrapper.jar"
so="$WORK/libatk-wrapper.so"
"$JAVA_HOME/bin/jar" --create --date=2025-01-01T00:00:00Z --file "$jar" -C ../classes org

# shellcheck disable=SC2046
gcc -shared -fPIC -O2 -s -o "$so" jni/src/*.c \
    -DGLIB_VERSION_MIN_REQUIRED=GLIB_VERSION_2_56 -DGLIB_VERSION_MAX_ALLOWED=GLIB_VERSION_2_56 \
    -Wl,-z,defs -Wl,-z,now -Wl,--as-needed -Wno-deprecated-declarations \
    -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/linux" \
    $(pkg-config --cflags --libs atk atk-bridge-2.0 gobject-2.0 glib-2.0)

symbols="$(objdump -T "$so")"
newest="$(grep -oE 'GLIBC_[0-9.]+' <<<"$symbols" | sort -uV | tail -n 1)"
if [ "$(printf '%s\n' "GLIBC_$MAX_GLIBC" "$newest" | sort -V | tail -n 1)" != "GLIBC_$MAX_GLIBC" ]; then
  echo "The library needs $newest; build it on an older system." >&2
  exit 1
fi
if grep -qE 'g_once_init_(enter|leave)_pointer' <<<"$symbols"; then
  echo "The library needs GLib 2.80." >&2
  exit 1
fi
install -D -m 644 "$jar" "$ROOT/desktop/libs/java-atk-wrapper.jar"
install -D -m 755 "$so" "$ROOT/desktop/resources/linux-x64/libatk-wrapper.so"
sha256sum "$ROOT/desktop/libs/java-atk-wrapper.jar" "$ROOT/desktop/resources/linux-x64/libatk-wrapper.so"
