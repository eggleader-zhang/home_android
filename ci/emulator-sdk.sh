#!/usr/bin/env bash
# Only the verified SDK is persisted. AVD data and application files never enter the volume.
set -euo pipefail
cd /sdk
exec 9>.install.lock
flock 9
archive() {
    local rel=$1 sha=$2 parent=$3 item=$4
    local file="$parent/$item"
    if [[ -f "$file/.sha" && "$(cat "$file/.sha")" == "$sha" ]]; then return; fi
    mkdir -p "$parent"
    work="$(mktemp -d /sdk/install.XXXXXX)"
    trap 'rm -rf "$work"' EXIT
    curl -fsSL --retry 4 --max-time 600 --connect-timeout 20 "https://dl.google.com/android/repository/$rel" -o "$work/part.zip"
    echo "$sha  $work/part.zip" | sha1sum -c -
    unzip -q "$work/part.zip" -d "$work/"
    test -f "$work/$item/source.properties"
    echo "$sha" > "$work/$item/.sha"
    mv "$work/$item" "$file"
    rm -rf "$work"
    trap - EXIT
}
archive platform-tools_r37.0.3-linux.zip e1579b288a7ae4e9bc28dedec6a154d78b3c04ed . platform-tools
archive emulator-linux_x64-16970787.zip 5f7314368fc6c05c937f6991bb4106214dc389e7 . emulator
archive sys-img/android/x86_64-37.0_r06.zip 8842a57a6b146423debb46c1496a9c0986aa1b9e system-images/android-37.0/default x86_64
archive sys-img/android/x86_64-26_r01.zip 432f149c048bffce7f9de526ec65b336daf7a0a3 system-images/android-26/default x86_64
emulator/emulator -version |head -2
