#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
root=$PWD
sdk=${ANDROID_HOME:-"$root/.tools/android"}
tools=${ANDROID_BUILD_TOOLS:-"$sdk/build-tools/35.0.0"}
platform=${ANDROID_PLATFORM_JAR:-"$sdk/platforms/android-35/android.jar"}
zxing=${ZXING_JAR:-"$root/.tools/java/zxing-core.jar"}
if [[ -z ${ANDROID_BUILD_TOOLS:-} && -d "$sdk/android-15" ]]; then tools="$sdk/android-15"; fi
if [[ -z ${ANDROID_PLATFORM_JAR:-} && -f "$sdk/android-35/android.jar" ]]; then platform="$sdk/android-35/android.jar"; fi
if [[ -z ${JAVA_HOME:-} && -d "$root/.tools/jdk-linux" ]]; then export JAVA_HOME="$root/.tools/jdk-linux"; fi
if [[ -n ${JAVA_HOME:-} ]]; then export PATH="$JAVA_HOME/bin:$PATH"; fi
work="$root/build/android"
mkdir -p "$root/dist" "$work/generated" "$work/classes" "$work/dex"
test -f "$zxing" || { echo "Set ZXING_JAR to ZXing core 3.5.3."; exit 1; }
"$tools/aapt2" compile --dir android/res -o "$work/resources.zip"
"$tools/aapt2" link -o "$work/base.apk" -I "$platform" --manifest android/AndroidManifest.xml "$work/resources.zip" --java "$work/generated"
mapfile -t java_sources < <(find android/src "$work/generated" -name '*.java' -type f | sort)
javac --release 17 -classpath "$platform:$zxing" -d "$work/classes" "${java_sources[@]}"
jar cf "$work/classes.jar" -C "$work/classes" .
"$tools/d8" --release --min-api 30 --lib "$platform" --output "$work/dex" "$work/classes.jar" "$zxing"
if unzip -Z1 "$zxing" | awk '$0=="META-INF/LICENSE" { found=1 } END { exit !found }'; then
  unzip -p "$zxing" META-INF/LICENSE > "$work/dex/ZXING-LICENSE.txt"
else
  cp android/ZXING-LICENSE.txt "$work/dex/ZXING-LICENSE.txt"
fi
if unzip -Z1 "$zxing" | awk '$0=="META-INF/NOTICE" { found=1 } END { exit !found }'; then
  unzip -p "$zxing" META-INF/NOTICE > "$work/dex/ZXING-NOTICE.txt"
fi
(cd "$work/dex" && zip -q "$work/base.apk" classes*.dex ZXING-*.txt)
"$tools/zipalign" -f -p 4 "$work/base.apk" "$work/aligned.apk"
umask 077
if [[ -z ${RELAY_ANDROID_KEYSTORE:-} ]]; then
  mkdir -p "$root/.keys"
  RELAY_ANDROID_KEYSTORE="$root/.keys/relay-android.p12"
  passfile="$root/.keys/android-pass"
  if [[ ! -f "$RELAY_ANDROID_KEYSTORE" ]]; then
    openssl rand -hex 24 > "$passfile"
    keytool -genkeypair -keystore "$RELAY_ANDROID_KEYSTORE" -storetype PKCS12 -storepass:file "$passfile" -alias relay -keyalg RSA -keysize 3072 -validity 10000 -dname "CN=MyPhoneLink Android Test" >/dev/null
  fi
  RELAY_ANDROID_KEY_PASS="file:$passfile"
fi
: "${RELAY_ANDROID_KEY_PASS:?Set an apksigner password source such as env:ANDROID_SIGN_PASSWORD}"
"$tools/apksigner" sign --ks "$RELAY_ANDROID_KEYSTORE" --ks-key-alias "${RELAY_ANDROID_KEY_ALIAS:-relay}" --ks-pass "$RELAY_ANDROID_KEY_PASS" \
  --v4-signing-enabled false --out "$root/dist/MyPhoneLink-Android.apk" "$work/aligned.apk"
"$tools/apksigner" verify --verbose --print-certs "$root/dist/MyPhoneLink-Android.apk"
chmod 644 "$root/dist/MyPhoneLink-Android.apk"
