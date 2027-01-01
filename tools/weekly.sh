#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
umask 077
export GIT_TERMINAL_PROMPT=0
export KDECONNECT_TOOLS=$PWD/.build
state=$PWD/.build/weekly
case ${1:-} in
    --check|'') ;;
    *) echo 'Usage: tools/weekly.sh [--check]' >&2; exit 2 ;;
esac
if [[ ${1:-} != --check ]]; then
    mkdir -p "$state"
    exec 9>"$state/lock"
    flock -n 9 || { echo 'Weekly build already running' >&2; exit 1; }
fi
revision=$(git rev-parse HEAD)
pins=$(git show "$revision:upstream.env")
desktop_tag=$(sed -n 's/^desktop_tag=//p' <<<"$pins")
android_tag=$(sed -n 's/^android_tag=//p' <<<"$pins")
android_revision=$(sed -n 's/^android_revision=//p' <<<"$pins")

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
# Count successful builds even before the user adopts the new pins. Also honor
# the last paired build from before desktop and Android had separate outputs.
new_release() {
    local platform=$1 base=$2 latest=$3 file previous
    for file in "$state/latest/upstream.env" "$state/$platform/latest/upstream.env"; do
        [[ -f $file ]] || continue
        previous=$(sed -n "s/^${platform}_tag=//p" "$file") || exit 1
        base=$(printf '%s\n' "$base" "$previous" | sort -V | tail -1) || exit 1
    done
    echo "$platform: last $base, latest stable $latest"
    [[ $latest != "$base" ]] && printf '%s\n' "$base" "$latest" | sort -VC
}

updates=()
if new_release desktop "$desktop_tag" "$latest_desktop"; then
    installed=v$(kdeconnect-cli --version | awk '{print $NF}')
    if [[ $installed == "$latest_desktop" ]]; then
        updates+=(desktop)
    else
        echo "Pending $latest_desktop: installed $installed does not match the newest desktop ABI."
    fi
fi
if new_release android "$android_tag" "$latest_android"; then
    updates+=(android)
fi
if (( ${#updates[@]} == 0 )); then
    echo 'No eligible new release tags.'
    if [[ ${1:-} == --check ]]; then exit 3; fi
    exit 0
fi
echo "New tags ready for: ${updates[*]}"
if [[ ${1:-} == --check ]]; then exit 0; fi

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
build_release() (
    set -e
    platform=$1
    output=$state/$platform
    work=$output/work
    rm -rf "$work"
    mkdir -p "$work/.build" "$work/result"
    git archive "$revision" "$platform" build.sh | tar -x -C "$work"
    if [[ $platform == android ]]; then
        mkdir -p .signing
        ln -s "$PWD/.signing" "$work/.signing"
    fi
    cd "$work"
    if [[ $platform == desktop ]]; then
        rebase_overlay desktop "$desktop_url" "$desktop_tag" "$latest_desktop" plugins/clipboard clipboard.patch
        printf 'desktop_tag=%s\n' "$latest_desktop" >upstream.env
        ./build.sh --desktop-only
        cp .build/linux/kdeconnect_{clipboard,llm}.so result/
    else
        rebase_overlay android "$android_url" "$android_revision" "$latest_android" '' kdeconnect.patch clipboard.patch
        android_revision=$(git -C .build/android rev-parse "refs/tags/$latest_android^{commit}")
        printf 'android_tag=%s\nandroid_revision=%s\n' "$latest_android" "$android_revision" >upstream.env
        ./build.sh --android-only
        cp .build/app/build/outputs/apk/debug/kdeconnect-android-debug.apk result/
    fi
    cp upstream.env "$platform"/*.patch result/
    printf '%s\n' "$revision" >result/extension-commit
    rm -rf "$output/previous"
    if [[ -d $output/latest ]]; then mv "$output/latest" "$output/previous"; fi
    mv result "$output/latest"
    echo "Tests passed; review $output/latest before installing."
)

# Run sequentially to limit memory. Keep errexit inside each isolated build
# while collecting failures so a conflict cannot block the other platform.
failed=0
for platform in "${updates[@]}"; do
    build_release "$platform" &
    wait "$!" || failed=1
done
exit "$failed"
