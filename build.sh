#!/usr/bin/env bash
# Builds HoloMeCompanion.apk without Gradle (aapt2 -> javac -> d8 -> zipalign -> apksigner), the
# same way as avatar-kiosk/build.sh. Runs on this Mac and in GitHub Actions
# (.github/workflows/release.yml), which publishes every push to main as a release the app
# updates itself from.
#
# Optional settings (the workflow sets them):
#   VERSION_CODE, VERSION_NAME  override the manifest's version (the app label follows the name)
#   KEYSTORE, KS_PASS            signing key (default: debug.keystore here, password "android")
#   PAGE_DIR                     also copy the APK to this download page (default: the :8000 page)
set -euo pipefail
cd "$(dirname "$0")"

[ -d /opt/homebrew/opt/openjdk@21/bin ] && export PATH="/opt/homebrew/opt/openjdk@21/bin:$PATH"
SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-/opt/homebrew/share/android-commandlinetools}}"
BT="$SDK/build-tools/37.0.0"   # build-tools 34's d8 crashes on these classes
JAR="$SDK/platforms/android-34/android.jar"
PAGE_DIR="${PAGE_DIR-../avatar-kiosk/public}"
KEYSTORE="${KEYSTORE:-debug.keystore}"
KS_PASS="${KS_PASS:-android}"

MANIFEST_CODE=$(sed -nE 's/.*android:versionCode="([0-9]+)".*/\1/p' AndroidManifest.xml)
MANIFEST_NAME=$(sed -nE 's/.*android:versionName="([^"]+)".*/\1/p' AndroidManifest.xml)
VERSION_CODE="${VERSION_CODE:-$MANIFEST_CODE}"
VERSION_NAME="${VERSION_NAME:-$MANIFEST_NAME}"

# The app name shows the version (home screen, 智能跟随 list), so the label must end with it.
grep -q "android:label=\"[^\"]* $MANIFEST_NAME\"" AndroidManifest.xml \
  || { echo "android:label must end with the version $MANIFEST_NAME" >&2; exit 1; }

rm -rf build
mkdir -p build/classes build/dex public
sed -E \
  -e "s/android:versionCode=\"[0-9]+\"/android:versionCode=\"$VERSION_CODE\"/" \
  -e "s/android:versionName=\"[^\"]+\"/android:versionName=\"$VERSION_NAME\"/" \
  -e "s/(android:label=\"[^\"]*) $MANIFEST_NAME\"/\1 $VERSION_NAME\"/" \
  AndroidManifest.xml > build/AndroidManifest.xml

# Target SDK 30 on purpose: from 31 on, Android refuses to let apps read settings keys it
# doesn't know, and the launcher keeps its follow state in two such keys (see FINDINGS.md).
"$BT/aapt2" link -o build/unsigned.apk -I "$JAR" --manifest build/AndroidManifest.xml \
  --min-sdk-version 26 --target-sdk-version 30

javac --release 8 -nowarn -Xlint:-options -classpath "$JAR" -d build/classes $(find src -name '*.java')

"$BT/d8" --release --min-api 26 --lib "$JAR" --output build/dex $(find build/classes -name '*.class')
(cd build/dex && zip -q ../unsigned.apk classes.dex)

"$BT/zipalign" -f 4 build/unsigned.apk build/aligned.apk

# The signing key has to stay the same for every build, or Android refuses the update. It is
# never committed: GitHub Actions gets it from the KEYSTORE_B64 secret.
if [ ! -f "$KEYSTORE" ]; then
  if [ -n "${CI:-}" ]; then echo "No signing key at $KEYSTORE" >&2; exit 1; fi
  keytool -genkeypair -keystore "$KEYSTORE" -storepass "$KS_PASS" -keypass "$KS_PASS" \
    -alias holomecompanion -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=HoloMe Companion" >/dev/null 2>&1
fi
"$BT/apksigner" sign --ks "$KEYSTORE" --ks-pass "pass:$KS_PASS" --key-pass "pass:$KS_PASS" \
  --out public/HoloMeCompanion.apk build/aligned.apk

# On the :8000 download page, beside Avatar Kiosk.
if [ -n "$PAGE_DIR" ] && [ -d "$PAGE_DIR" ]; then
  cp public/HoloMeCompanion.apk "$PAGE_DIR/HoloMeCompanion.apk"
  sed -E "s#(<span class=\"companion-version\">)[^<]*#\1$VERSION_NAME#" "$PAGE_DIR/index.html" > build/index.html
  cat build/index.html > "$PAGE_DIR/index.html"
fi
echo "HoloMe Companion $VERSION_NAME ($VERSION_CODE)"
ls -l public/HoloMeCompanion.apk
