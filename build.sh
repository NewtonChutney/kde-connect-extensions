#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
source upstream.env
# Weekly builds use fresh source/output trees but share the host toolchain and caches.
tools=${KDECONNECT_TOOLS:-$PWD/.build}
if [[ -d $tools/rpm/usr ]]; then
    export CMAKE_PREFIX_PATH="$tools/rpm/usr${CMAKE_PREFIX_PATH:+:$CMAKE_PREFIX_PATH}"
fi
if [[ -x $tools/jdk/bin/java ]]; then export JAVA_HOME=${JAVA_HOME:-$tools/jdk}; fi
if [[ -n ${JAVA_HOME:-} ]]; then export PATH="$JAVA_HOME/bin:$PATH"; fi
if [[ -d $tools/sdk ]]; then export ANDROID_HOME=${ANDROID_HOME:-$tools/sdk}; fi
export GRADLE_USER_HOME=${GRADLE_USER_HOME:-$tools/gradle-home}
export KDECONNECT_TOOLS="$tools"

if [[ ${1:-} == --android-only ]]; then
    shift
    exec ./android/build.sh --no-daemon "$@"
fi

installed=$(kdeconnect-cli --version | awk '{print $NF}')
if [[ v$installed != "$desktop_tag" ]]; then
    echo "KDE Connect $installed installed; expected $desktop_tag. Run tools/weekly.sh to refresh the pins." >&2
    exit 1
fi
if [[ ! -d .build/desktop/.git ]]; then git init -q .build/desktop; fi
if ! git -C .build/desktop rev-parse --verify --quiet "refs/tags/$desktop_tag^{commit}" >/dev/null; then
    git -C .build/desktop fetch --depth=1 https://github.com/KDE/kdeconnect-kde.git "tag" "$desktop_tag"
fi
# Work from the tag, not a possibly modified upstream checkout.
source_dir=$PWD/.build/headers
rm -rf "$source_dir"
mkdir -p "$source_dir"
git -C .build/desktop archive "$desktop_tag" core plugins/clipboard | tar -x -C "$source_dir"
cmake -S desktop -B .build/linux -DCMAKE_BUILD_TYPE=Release -DKDECONNECT_SOURCE="$source_dir" -UKDECONNECT_CORE
cmake --build .build/linux -j 3
ctest --test-dir .build/linux --output-on-failure
if [[ ${1:-} != --desktop-only ]]; then
    ./android/build.sh --no-daemon "$@"
fi
