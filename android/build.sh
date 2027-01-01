#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
root=$PWD
source upstream.env
revision=$android_revision
if [[ ! -d .build/android/.git ]]; then
    git init -q .build/android
fi
if ! git -C .build/android cat-file -e "$revision^{commit}" 2>/dev/null; then
    git -C .build/android fetch --depth 1 https://github.com/KDE/kdeconnect-android.git "$revision"
fi
# Never carry a deleted upstream source or overlay into a new build.
rm -rf .build/app
mkdir -p .build/app
git -C .build/android archive "$revision" | tar -x -C .build/app
(cd .build/app && git apply --no-index "$root/android/kdeconnect.patch" "$root/android/clipboard.patch")
cp -R android/src/. .build/app/src/
if [[ ! -f .signing/llm.keystore ]]; then
    mkdir -m 700 -p .signing
    (umask 077; keytool -genkeypair -keystore .signing/llm.keystore -storepass android \
        -keypass android -alias androiddebugkey -keyalg RSA -keysize 3072 -validity 10000 \
        -dname 'CN=KDE Connect AI local build')
fi
cd .build/app
version=$(sed -nE 's@^distributionUrl=.*/gradle-([0-9.]+)-bin.zip$@\1@p' gradle/wrapper/gradle-wrapper.properties)
local_gradle=${KDECONNECT_TOOLS:-$root/.build}/gradle-$version/bin/gradle
if [[ -n $version && -x $local_gradle ]]; then GRADLE=${GRADLE:-$local_gradle}; fi
"${GRADLE:-./gradlew}" --max-workers=3 testDebugUnitTest \
    --tests 'org.kde.kdeconnect.plugins.llm.*' --tests 'org.kde.kdeconnect.plugins.clipboard.*' assembleDebug "$@"
