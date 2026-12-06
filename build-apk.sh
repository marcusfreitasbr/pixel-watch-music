#!/usr/bin/env bash
# Linux/macOS port of build-apk.ps1: builds one app's APK without Gradle (aapt2 -> javac -> d8 -> zipalign -> apksigner).
# Signs with the Android debug key into <app>.apk, or with --release into <app>-release.apk (kept apart, so a
# release build is never installed over a debug one by mistake).
#   ./build-apk.sh music-player [--release]
# Environment (all optional except the release ones):
#   ANDROID_HOME           SDK folder (default ~/Android/Sdk)
#   BUILD_TOOLS            build-tools version (default: the newest installed)
#   ANDROID_PLATFORM       platform folder, e.g. android-36 (default: the newest installed)
#   DEBUG_KEYSTORE         debug key (default ~/.android/debug.keystore; password "android")
#   RELEASE_KEYSTORE       --release: path to the .jks
#   RELEASE_KEYSTORE_PASS  --release: its password (also the key's)
#   RELEASE_KEY_ALIAS      --release: optional, default "release"
set -euo pipefail

[ $# -ge 1 ] || { echo "usage: $0 <app folder> [--release]" >&2; exit 2; }
root=$(cd "$1" && pwd)
release=; [ "${2:-}" = --release ] && release=1
name=$(basename "$root")
out="$root/build"

sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}
newest() { ls "$1" 2>/dev/null | sort -V | tail -n 1; }
bt="$sdk/build-tools/${BUILD_TOOLS:-$(newest "$sdk/build-tools")}"
jar="$sdk/platforms/${ANDROID_PLATFORM:-$(newest "$sdk/platforms")}/android.jar"
[ -x "$bt/aapt2" ] || { echo "No build-tools in $sdk (set ANDROID_HOME)" >&2; exit 1; }
[ -f "$jar" ] || { echo "No platform android.jar in $sdk (set ANDROID_HOME)" >&2; exit 1; }

if [ -n "$release" ]; then
    : "${RELEASE_KEYSTORE:?--release needs RELEASE_KEYSTORE}" "${RELEASE_KEYSTORE_PASS:?--release needs RELEASE_KEYSTORE_PASS}"
    # env: makes apksigner read the password itself, so it never appears on a command line
    sign=(--ks "$RELEASE_KEYSTORE" --ks-pass env:RELEASE_KEYSTORE_PASS
          --ks-key-alias "${RELEASE_KEY_ALIAS:-release}" --key-pass env:RELEASE_KEYSTORE_PASS)
    apk="$root/$name-release.apk"
else
    sign=(--ks "${DEBUG_KEYSTORE:-$HOME/.android/debug.keystore}" --ks-pass pass:android
          --ks-key-alias androiddebugkey --key-pass pass:android)
    apk="$root/$name.apk"
fi

rm -rf "$out"
mkdir -p "$out/classes" "$out/dex" "$out/gen"

"$bt/aapt2" compile --dir "$root/res" -o "$out/res.zip"
"$bt/aapt2" link -I "$jar" --manifest "$root/AndroidManifest.xml" --java "$out/gen" -o "$out/base.apk" "$out/res.zip"

# Plain read loops, not mapfile: macOS still ships bash 3.2.
sources=(); while IFS= read -r f; do sources+=("$f"); done < <(find "$root/src" "$out/gen" -name '*.java')
javac -encoding UTF-8 -source 11 -target 11 -Xlint:-options -classpath "$jar" -d "$out/classes" "${sources[@]}"

classes=(); while IFS= read -r f; do classes+=("$f"); done < <(find "$out/classes" -name '*.class')
"$bt/d8" --release --min-api 33 --lib "$jar" --output "$out/dex" "${classes[@]}"

jar -uMf "$out/base.apk" -C "$out/dex" classes.dex
"$bt/zipalign" -f -p 4 "$out/base.apk" "$out/aligned.apk"
"$bt/apksigner" sign "${sign[@]}" --out "$apk" "$out/aligned.apk"
echo "Built $apk"
