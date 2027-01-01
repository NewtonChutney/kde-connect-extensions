#!/usr/bin/env bash
set -euo pipefail
shopt -s inherit_errexit
cd "$(dirname "$0")/.."
umask 077
export GIT_TERMINAL_PROMPT=0
export KDECONNECT_TOOLS=$PWD/.build
state=$PWD/.build/weekly
case ${1:-} in
    --check|'') ;;
    *) echo 'Usage: tools/weekly.sh [--check]' >&2; exit 2 ;;
esac
mkdir -p "$state"
exec 9>"$state/lock"
flock -n 9 || { echo 'Weekly build already running; skipping duplicate.'; exit 3; }

# Orca's terminal snapshot may contain only OMP's status bar. Keep the actual
# command output, and alert from the script even if the precheck never starts OMP.
log=$(mktemp "$state/run.XXXXXX")
stage='checking release tags'
skip=false
workspace_report() {
    [[ -n ${ORCA_CLI_COMMAND:-} ]] || return 0
    local comment args=()
    comment=$(timeout 5 "$ORCA_CLI_COMMAND" worktree show --worktree active --json | jq -r '.result.worktree.comment // ""') || return 1
    if [[ -z $comment || $comment == 'KDE Connect release:'* ]]; then
        args+=(--comment "KDE Connect release: $1")
    fi
    if [[ ${2:-} == failure ]]; then args+=(--unread); fi
    if (( ${#args[@]} )); then
        timeout 5 "$ORCA_CLI_COMMAND" worktree set --worktree active "${args[@]}" --json >/dev/null
    fi
}

finish() {
    local status=$?
    exec >&3 2>&1
    if $skip || [[ $status == 0 && ${1:-} == --check ]]; then
        cat "$log"
        rm -f "$log"
    else
        local report=$state/last-run.log
        mv "$log" "$report"
        if (( status != 0 )); then
            ln -f "$report" "$state/last-failure.log"
            printf 'Failed: %s (exit %s). See %s/last-failure.log\n' "$stage" "$status" "$state" >>"$report"
            timeout 5 notify-send --urgency=critical --app-name='KDE Connect extensions' \
                'KDE Connect release failed' "$stage. See $state/last-failure.log" || echo 'Desktop notification unavailable.' >>"$report"
            workspace_report "failed $stage. See .build/weekly/last-failure.log" failure || :
        else
            workspace_report "published ${updates[*]}. See .build/weekly/last-run.log" || :
        fi
        cat "$report"
    fi
    # Git maintenance can outlive its caller with an inherited descriptor.
    flock -u 9
    exit "$status"
}
exec 3>&1 >"$log" 2>&1
trap 'finish "${1:-}"' EXIT
date --iso-8601=seconds
source tools/releases.sh
revision=$(git rev-parse HEAD)
pins=$(git show "$revision:upstream.env")
desktop_tag=$(sed -n 's/^desktop_tag=//p' <<<"$pins")
android_tag=$(sed -n 's/^android_tag=//p' <<<"$pins")
android_revision=$(sed -n 's/^android_revision=//p' <<<"$pins")

desktop_url=https://github.com/KDE/kdeconnect-kde.git
android_url=https://github.com/KDE/kdeconnect-android.git
# KDE Gear uses .80/.90 development tags. Android has its own release numbering.
tags() {
    timeout 15 git ls-remote --tags --refs "$1" | sed -nE 's@.*refs/tags/(v[0-9]+\.[0-9]+\.[0-9]+)$@\1@p' | sort -V
}
desktop_tags=$(tags "$desktop_url" | awk -F. '$3 < 80')
android_tags=$(tags "$android_url")
latest_desktop=${desktop_tags##*$'\n'}
latest_android=${android_tags##*$'\n'}
[[ -n $latest_desktop && -n $latest_android ]] || { echo 'No stable release tags found' >&2; exit 1; }
# A completed build can still need uploading. A published release, even from
# another checkout, must not cause another build or launch the scheduled agent.
stage='checking private GitHub releases'
index=$(release_index)
declare -A pending=() targets=([desktop]=$latest_desktop [android]=$latest_android)
updates=()
for platform in desktop android; do
    latest=${targets[$platform]}
    if published "$platform-$latest"; then
        echo "$platform-$latest already published."
        continue
    fi
    dir=$state/$platform/latest
    if [[ -f $dir/upstream.env ]] && grep -Fxq "${platform}_tag=$latest" "$dir/upstream.env"; then
        pending[$platform]=$dir
        updates+=("$platform")
        echo "$platform-$latest ready for upload."
        continue
    fi
    base_var=${platform}_tag
    base=${!base_var}
    for file in "$state/latest/upstream.env" "$dir/upstream.env"; do
        [[ -f $file ]] || continue
        previous=$(sed -n "s/^${platform}_tag=//p" "$file")
        base=$(printf '%s\n' "$base" "$previous" | sort -V | tail -1)
    done
    echo "$platform: last $base, latest stable $latest"
    if [[ $latest == "$base" ]] || ! printf '%s\n' "$base" "$latest" | sort -VC; then continue; fi
    if [[ $platform == desktop ]]; then
        installed=v$(kdeconnect-cli --version | awk '{print $NF}')
        if [[ $installed != "$latest" ]]; then
            echo "Pending $latest: installed $installed does not match the newest desktop ABI."
            continue
        fi
    fi
    updates+=("$platform")
done
if (( ${#updates[@]} == 0 )); then
    skip=true
    echo 'No new stable tags or pending releases.'
    if [[ ${1:-} == --check ]]; then exit 3; fi
    exit 0
fi
echo "Release work ready for: ${updates[*]}"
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
        [[ -s .signing/llm.keystore ]] || { echo 'Restore the Android signing key before publishing.'; exit 1; }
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
        cp .build/app/build/outputs/apk/debug/kdeconnect-android-debug.apk "result/$(android_asset "$latest_android")"
    fi
    cp upstream.env "$platform"/*.patch result/
    printf '%s\n' "$revision" >result/extension-commit
    rm -rf "$output/previous"
    if [[ -d $output/latest ]]; then mv "$output/latest" "$output/previous"; fi
    mv result "$output/latest"
    echo "Tests passed; staged $output/latest."
)

# Run sequentially to limit memory. Keep errexit inside each isolated build
# while collecting failures so a conflict cannot block the other platform.
failures=()
for platform in "${updates[@]}"; do
    tag=${targets[$platform]}
    if [[ -z ${pending[$platform]:-} ]]; then
        stage="building $platform $tag"
        echo "$stage"
        build_release "$platform" &
        if ! wait "$!"; then
            failures+=("$stage")
            continue
        fi
    fi
    stage="publishing $platform $tag"
    echo "$stage"
    publish_release "$platform" "$tag" "$state/$platform/latest" &
    if ! wait "$!"; then failures+=("$stage"); fi
done
if (( ${#failures[@]} )); then
    stage="${failures[*]}"
    exit 1
fi
