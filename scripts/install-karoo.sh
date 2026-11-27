#!/bin/sh
# Install the signed fork build on a connected Karoo.
# If the old Kamerad package is present, it is removed after a confirmation prompt:
# both apps use the same Karoo extension id and must not be installed together.
set -eu
cd "$(dirname "$0")/.."

APK="${1:-distribution/kamerad.apk}"
OLD_PACKAGE="at.tellioglu.kamerad"
NEW_PACKAGE="com.fraczekkrzysztof.kamerad"

if [ ! -f "$APK" ] && [ -f app/build/outputs/apk/release/app-release.apk ]; then
    APK="app/build/outputs/apk/release/app-release.apk"
fi

if [ ! -f "$APK" ]; then
    echo "APK not found: $APK" >&2
    echo "Build it with ./gradlew clean assembleRelease." >&2
    exit 1
fi

adb wait-for-device

if adb shell pm list packages | grep -qx "package:$OLD_PACKAGE"; then
    printf 'The old Kamerad app (%s) is installed. Remove it? [y/N] ' "$OLD_PACKAGE"
    read -r answer
    case "$answer" in
        y|Y) adb uninstall "$OLD_PACKAGE" ;;
        *) echo "Aborted. Nothing was changed."; exit 1 ;;
    esac
fi

adb install -r "$APK"
adb shell am start -n "$NEW_PACKAGE/.MainActivity"
echo "Installed $NEW_PACKAGE. Pair the camera again in the Kamerad app."
