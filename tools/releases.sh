# Sourced by weekly.sh. Never infer the publishing destination from a local remote.
repo=NewtonChutney/kde-connect-extensions
export GH_HOST=github.com GH_PROMPT_DISABLED=1

release_index() {
    local private
    private=$(timeout 15 gh api "repos/$repo" --jq .private)
    if [[ $private != true ]]; then
        echo "Refusing to publish: $repo is not private." >&2
        return 1
    fi
    timeout 25 gh api --paginate "repos/$repo/releases?per_page=100" \
        --jq '.[] | [.tag_name, .draft, .id] | @tsv'
}

published() {
    awk -v tag="$1" '$1 == tag && $2 == "false" {found=1} END {exit !found}' <<<"$index"
}

android_asset() {
    printf 'kde-connect-mod-%s.apk' "$1"
}

release_title() {
    case $1 in
        android) printf 'KDE Connect mod apk %s' "$2" ;;
        desktop) printf 'KDE Connect extensions: desktop %s' "$2" ;;
        *) return 1 ;;
    esac
}

# Resume only our own draft. Never replace a published release or overwrite an asset.
publish_release() (
    local platform=$1 tag=$2 dir=$3 name=$1-$2
    local commit id draft assets file digest title notes refs
    local -a files missing=()
    cd "$dir"
    commit=$(<extension-commit)
    [[ $commit =~ ^[0-9a-f]{40}$ ]] || { echo 'Invalid extension commit'; exit 1; }
    case $platform in
        desktop) files=(kdeconnect_clipboard.so kdeconnect_llm.so) ;;
        android) files=("$(android_asset "$tag")") ;;
        *) exit 1 ;;
    esac
    for file in "${files[@]}"; do
        [[ -s $file && -f $file && ! -L $file ]] || { echo "Missing or unsafe asset: $file"; exit 1; }
    done
    title=$(release_title "$platform" "$tag")
    notes="Built and tested against KDE Connect $tag from extension commit $commit."
    if [[ $platform == desktop ]]; then
        notes+=" Linux $(uname -m); requires the matching KDE Connect daemon."
    else
        notes+=$'\n\nInstall the signed universal APK to add KDE Connect AI alongside the store app. Open it and pair with your laptop. The Linux plugins are in the separate desktop releases.'
    fi
    notes+=$'\n\nSHA-256:\n\n'
    notes+=$(sha256sum "${files[@]}" | sed 's/^/    /')

    # Recheck visibility and release state after the build, not just at precheck time.
    index=$(release_index)
    if published "$name"; then
        echo "$name already published; not overwriting it."
        exit 0
    fi
    refs=$(gh api "repos/$repo/git/matching-refs/tags/$name" --jq ".[] | select(.ref == \"refs/tags/$name\") | .object.sha")
    [[ -z $refs || $refs == "$commit" ]] || { echo "Conflicting Git tag: $name"; exit 1; }
    id=$(awk -v name="$name" '$1 == name && $2 == "true" {print $3}' <<<"$index")
    if [[ -z $id ]]; then
        id=$(gh api "repos/$repo/releases" -f tag_name="$name" -f target_commitish="$commit" \
            -f name="$title" -f body="$notes" -F draft=true --jq .id)
    fi
    draft=$(gh api "repos/$repo/releases/$id")
    jq -e --arg commit "$commit" --arg title "$title" --arg notes "$notes" \
        '.draft and .target_commitish == $commit and .name == $title and .body == $notes' \
        <<<"$draft" >/dev/null || { echo "Unexpected draft for $name; review it on GitHub."; exit 1; }
    for file in "${files[@]}"; do
        if ! jq -e --arg file "$file" 'any(.assets[]; .name == $file)' <<<"$draft" >/dev/null; then
            missing+=("$file")
        fi
    done
    if (( ${#missing[@]} )); then
        gh release upload "$name" "${missing[@]}" --repo "$repo"
    fi
    assets=$(gh api "repos/$repo/releases/$id" --jq .assets)
    [[ $(jq length <<<"$assets") == "${#files[@]}" ]] || { echo 'Unexpected release assets'; exit 1; }
    for file in "${files[@]}"; do
        digest=$(sha256sum "$file")
        jq -e --arg file "$file" --arg digest "sha256:${digest%% *}" \
            'any(.[]; .name == $file and .state == "uploaded" and .digest == $digest)' \
            <<<"$assets" >/dev/null || { echo "Digest verification failed: $file"; exit 1; }
    done
    gh api --method PATCH "repos/$repo/releases/$id" -F draft=false |
        jq -er 'select(.draft == false) | .html_url'
)
