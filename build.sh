#!/bin/bash
# Self-contained non-Gradle APK build for SCAN APP FOR EPSON PERF 1270.
# IMPORTANT: git commit+push runs ONLY at the very end, after build+sign+verify succeed.
set -euo pipefail
SELF="$(cd "$(dirname "$0")" && pwd)"
SDK="${ANDROID_SDK_ROOT:-/workspace/Android_build_tools/sdk}"
BT="$SDK/build-tools/36.0.0"
ANDROID_JAR="${ANDROID_JAR:-$SDK/platforms/android-34/android.jar}"

for f in "$SELF/assets/rootfs.tar.gz" \
         "$SELF/jniLibs/arm64-v8a/libproot_exec.so" \
         "$SELF/jniLibs/arm64-v8a/libproot_loader.so"; do
    [ -f "$f" ] || { echo "Missing required file: $f" >&2; exit 2; }
done

BUILD="$SELF/build"
mkdir -p "$BUILD" "$SELF/dist"
printf '%s\n' "$(md5sum "$SELF/assets/rootfs.tar.gz" | awk '{print $1}')" > "$SELF/assets/rootfs.version"

# Verify rootfs carries required binaries/firmware (avoid pipefail SIGPIPE trap).
LIST="$BUILD/rootfs_list.txt"
tar -tzf "$SELF/assets/rootfs.tar.gz" > "$LIST"
for must in rootfs/usr/bin/scanimage rootfs/usr/bin/usbfd_exec rootfs/usr/bin/pnm2img rootfs/usr/share/sane/snapscan/esfw3e.bin rootfs/usr/lib/aarch64-linux-gnu/sane/libsane-snapscan.so.1.2.1; do
    grep -q "^$must$" "$LIST" || { echo "rootfs missing $must" >&2; exit 3; }
done

# Copy executables to local /tmp so Android SELinux app_data_file categories never block exec.
TOOLTMP="$(mktemp -d "${TMPDIR:-/tmp}/epson-build.XXXXXX")"
trap 'rm -rf "$TOOLTMP"' EXIT
AAPT2_SRC="${AAPT2:-$SDK/build-tools/debian/aapt2.orig.219}"
if [ -f "$AAPT2_SRC" ]; then
    cp "$AAPT2_SRC" "$TOOLTMP/aapt2"; chmod 755 "$TOOLTMP/aapt2"
else
    AAPT2_SRC="$BT/aapt2"
fi
if [ -f "$SDK/build-tools/debian/aapt2.orig.219" ]; then
    cp "$SDK/build-tools/debian/aapt2.orig.219" "$TOOLTMP/aapt2" && AAPT2="$TOOLTMP/aapt2" || AAPT2="$AAPT2_SRC"
else
    AAPT2="$AAPT2_SRC"
fi
cp "$BT/zipalign" "$TOOLTMP/zipalign" && chmod 755 "$TOOLTMP/zipalign"
ZIPALIGN="$TOOLTMP/zipalign"
[ -x "$AAPT2" ] || AAPT2="$BT/aapt2"

echo '[0/6] build libusbfd.so (JNI sendmsg)'
NDK_DIR="$SDK/ndk/28.2.13676358"
PREB="$NDK_DIR/toolchains/llvm/prebuilt/linux-x86_64"
SYSROOT="$PREB/sysroot"
BUILTINS=$(find "$PREB" -name "libclang_rt.builtins-aarch64-android.a" | head -1)
clang --target=aarch64-linux-android24 --sysroot="$SYSROOT" \
  -shared -fPIC -O2 -nodefaultlibs -fuse-ld=/usr/bin/ld.lld \
  "$SELF/usbfd_jni.c" "$BUILTINS" \
  -L"$SYSROOT/usr/lib/aarch64-linux-android/24" -lc \
  -o "$SELF/jniLibs/arm64-v8a/libusbfd.so"
clang --target=aarch64-linux-android21 -nostdlib -static -fuse-ld=/usr/bin/ld.lld -Wl,-e,_start -Wl,--build-id=none -O2 "$SELF/jobexec.c" -o "$SELF/jniLibs/arm64-v8a/libjobexec.so"

echo '[1/6] aapt2 compile + link' 
rm -f "$BUILD/res.zip"
"$AAPT2" compile --dir "$SELF/res" -o "$BUILD/res.zip"
rm -rf "$BUILD/gen"; mkdir -p "$BUILD/gen"
"$AAPT2" link -o "$BUILD/base.apk" -I "$ANDROID_JAR" \
  --manifest "$SELF/AndroidManifest.xml" "$BUILD/res.zip" --java "$BUILD/gen" \
  --min-sdk-version 26 --target-sdk-version 34 --version-code 7 --version-name 2.2

echo '[2/6] javac'
find "$SELF/src" "$BUILD/gen" -name '*.java' | sed 's/.*/"&"/' > "$BUILD/sources.txt"
rm -rf "$BUILD/classes"; mkdir -p "$BUILD/classes"
javac -encoding UTF-8 -source 8 -target 8 -Xlint:-options \
  -bootclasspath "$ANDROID_JAR" -d "$BUILD/classes" @"$BUILD/sources.txt"

echo '[3/6] d8'
rm -rf "$BUILD/dex"; mkdir -p "$BUILD/dex"
(cd "$BUILD" && find classes -name '*.class') > "$BUILD/classlist.txt"
(cd "$BUILD" && bash "$BT/d8" --lib "$ANDROID_JAR" --min-api 26 --output "$BUILD/dex" @"$BUILD/classlist.txt")

echo '[4/6] package + zipalign'
UNSIGNED="$BUILD/unsigned.apk"
cp -f "$BUILD/base.apk" "$UNSIGNED"
( cd "$BUILD/dex" && zip -q -u "$UNSIGNED" classes.dex )
( cd "$SELF" && zip -q -r -u "$UNSIGNED" assets )
rm -rf "$BUILD/lib"; mkdir -p "$BUILD/lib/arm64-v8a"
cp -f "$SELF/jniLibs/arm64-v8a/"*.so "$BUILD/lib/arm64-v8a/"
( cd "$BUILD" && zip -q -r -u "$UNSIGNED" lib )
ALIGNED="$BUILD/aligned.apk"
"$ZIPALIGN" -f -p 4 "$UNSIGNED" "$ALIGNED"

echo '[5/6] sign'
# Keystore priority: keystore.properties (gitignored) > workspace default release key > local debug key.
KS=""; KA=""; SP=""; KP=""
if [ -f "$SELF/keystore.properties" ]; then
    KS=$(grep '^storeFile=' "$SELF/keystore.properties" | cut -d= -f2-)
    KA=$(grep '^keyAlias=' "$SELF/keystore.properties" | cut -d= -f2-)
    SP=$(grep '^storePassword=' "$SELF/keystore.properties" | cut -d= -f2-)
    KP=$(grep '^keyPassword=' "$SELF/keystore.properties" | cut -d= -f2-)
else
    DEF_KS="/workspace/私钥（keys）/安卓安装包私钥/rxinns-release.keystore"
    if [ -f "$DEF_KS" ]; then
        KS="$DEF_KS"; KA="release"
        SP="$(cat "$(dirname "$DEF_KS")/.kspass")"; KP="$SP"
    fi
fi
if [ -z "$KS" ] || [ ! -f "$KS" ]; then
    KS="$BUILD/local-debug.keystore"
    if [ ! -f "$KS" ]; then
        keytool -genkeypair -keystore "$KS" -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 \
            -storepass android -keypass android -dname "CN=Android Debug,O=Local,C=US" >/dev/null 2>&1
    fi
    KA="androiddebugkey"; SP="android"; KP="android"
fi

OUT="$SELF/dist/SCAN APP FOR EPSON PERF 1270.apk"
bash "$BT/apksigner" sign --ks "$KS" --ks-key-alias "$KA" \
  --ks-pass "pass:$SP" --key-pass "pass:$KP" --v2-signing-enabled true --v3-signing-enabled false --out "$OUT" "$ALIGNED"
bash "$BT/apksigner" verify "$OUT"

echo '[6/6] verify APK contents'
unzip -l "$OUT" > "$BUILD/apk_list.txt"
grep -E 'classes.dex|assets/rootfs|lib/arm64-v8a/' "$BUILD/apk_list.txt"
ls -lh "$OUT"
echo "BUILD SUCCESS: $OUT"

# Publish ONLY after a fully successful build. Never reached when any build step fails.
if [ "${SKIP_PUBLISH:-0}" != "1" ]; then
    BUILD_COMMIT_MSG="${BUILD_COMMIT_MSG:-}" bash "$SELF/publish_after_build.sh" || \
        echo "Note: publish step skipped or push failed; APK build itself succeeded."
fi
