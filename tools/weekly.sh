#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
umask 077
export GIT_TERMINAL_PROMPT=0
export KDECONNECT_TOOLS=$PWD/.build
state=$PWD/.build/weekly
work=$state/work
mkdir -p "$state" .signing
exec 9>"$state/lock"
flock -n 9 || { echo 'Weekly build already running' >&2; exit 1; }
rm -rf "$work"
mkdir -p "$work/.build"
revision=$(git rev-parse HEAD)
git archive "$revision" android desktop build.sh upstream.env | tar -x -C "$work"
ln -s "$PWD/.signing" "$work/.signing"
cd "$work"
source upstream.env

desktop_url=https://github.com/KDE/kdeconnect-kde.git
android_url=https://github.com/KDE/kdeconnect-android.git
# KDE Gear uses .80/.90 development tags. Android has its own release numbering.
tags() {
    git ls-remote --tags --refs "$1" | sed -nE 's@.*refs/tags/(v[0-9]+\.[0-9]+\.[0-9]+)$@\1@p' | sort -V
}
desktop_tags=$(tags "$desktop_url" | awk -F. '$3 < 80')
android_tags=$(tags "$android_url")
latest_desktop=${desktop_tags##*$'\n'}
latest_android=${android_tags##*$'\n'}
[[ -n $latest_desktop && -n $latest_android ]] || { echo 'No stable release tags found' >&2; exit 1; }
installed=v$(kdeconnect-cli --version | awk '{print $NF}')
echo "Desktop: base $desktop_tag, installed $installed, newest $latest_desktop"
echo "Android: base $android_tag ($android_revision), newest $latest_android"
if ! grep -Fxq "$installed" <<<"$desktop_tags" || ! printf '%s\n' "$desktop_tag" "$installed" | sort -VC; then
    echo 'Refusing an unknown desktop ABI or downgrade' >&2
    exit 1
fi
if [[ $installed != "$latest_desktop" ]]; then
    echo "Pending $latest_desktop: update the system KDE Connect package before targeting its private API."
fi
if ! printf '%s\n' "$android_tag" "$latest_android" | sort -VC; then
    echo 'Refusing an Android downgrade' >&2
    exit 1
fi

# Turn the standalone diffs into a temporary commit stack against the old base.
# Rebase in this disposable repository only, then export one diff per original patch.
rebase_overlay() (
    local platform=$1 url=$2 old=$3 target=$4 prefix=$5
    shift 5
    local repo=$work/.build/$platform patch base next index
    local -a directory=()
    [[ -z $prefix ]] || directory=("--directory=$prefix")
    git init -q "$repo"
    cd "$repo"
    git config user.name 'KDE Connect overlay builder'
    git config user.email 'overlay@localhost'
    git config commit.gpgSign false
    git config rerere.enabled false
    for ref in "$old" "$target"; do
        if git rev-parse --verify --quiet "$ref^{commit}" >/dev/null; then continue; fi
        if [[ $ref == v* ]]; then
            git fetch -q --depth=1 --no-tags "$url" "refs/tags/$ref:refs/tags/$ref"
        else
            git fetch -q --depth=1 --no-tags "$url" "$ref"
        fi
    done
    base=$(git rev-parse "$old^{commit}")
    next=$(git rev-parse "$target^{commit}")
    git switch -q --detach "$base"
    for patch in "$@"; do
        { printf 'From overlay@localhost Mon Sep 17 00:00:00 2001\nFrom: Overlay <overlay@localhost>\nSubject: %s\n\n---\n' "$patch"; cat "$work/$platform/$patch"; } |
            git am -q --patch-format=mbox "${directory[@]}"
    done
    git rebase --force-rebase --empty=stop --onto "$next" "$base"
    if [[ $base != "$next" ]]; then
        index=$#
        for patch in "$@"; do
            git -C "${prefix:-.}" diff --relative --no-renames "HEAD~$index" "HEAD~$((index-1))" -- . >"$work/$platform/$patch"
            test -s "$work/$platform/$patch"
            index=$((index-1))
        done
    fi
    git switch -q --detach "$next"
)
rebase_overlay desktop "$desktop_url" "$desktop_tag" "$installed" plugins/clipboard clipboard.patch
android_target=$android_revision
if [[ $android_tag != "$latest_android" ]]; then android_target=$latest_android; fi
rebase_overlay android "$android_url" "$android_revision" "$android_target" '' kdeconnect.patch clipboard.patch
android_revision=$(git -C .build/android rev-parse HEAD)
printf 'desktop_tag=%s\nandroid_tag=%s\nandroid_revision=%s\n' "$installed" "$latest_android" "$android_revision" >upstream.env
./build.sh

# Publish only complete pairs; leave the last successful artifacts alone on failure.
mkdir -p result/{android,desktop}
cp upstream.env result/
cp android/*.patch result/android/
cp desktop/*.patch result/desktop/
cp .build/app/build/outputs/apk/debug/kdeconnect-android-debug.apk .build/linux/kdeconnect_*.so result/
printf '%s\n' "$revision" >result/extension-commit
rm -rf "$state/previous"
if [[ -d $state/latest ]]; then mv "$state/latest" "$state/previous"; fi
mv result "$state/latest"
echo "Tests passed; review $state/latest before installing."
