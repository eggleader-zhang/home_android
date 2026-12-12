#!/usr/bin/env bash
# Runs on the trusted deployment runner. Does not run Gradle or take key material from the build job.
set -euo pipefail
umask 077
test "$GITHUB_REPOSITORY" = eggleader/home_android
tag="${GITHUB_REF#refs/tags/}"
[[ "$tag" =~ ^v[0-9]+\.[0-9]+\.[0-9]+$ ]]
base="$HOME/.config/home-android"
test -f "$base/allowed_signers"
git -c gpg.ssh.allowedSignersFile="$base/allowed_signers" verify-tag "$tag"
commit=$(git rev-parse "$tag^{commit}")
test "$commit" = "$(git rev-parse HEAD)"
test "$commit" = "$(git rev-parse origin/main)"
test "$commit" = "$(cat candidate/REVISION)"
python3 ci/check-version.py
# Use the same independently checksummed SDK build tools as the Android builder.
if [[ ! -x "$base/tools/android-16/aapt" ]]; then
    tmp=$(mktemp -d "$base/install.XXXXX")
    trap 'rm -rf "$tmp"' EXIT
    curl -fsSL --retry 3 --connect-timeout 15 -o "$tmp/tools.zip" https://dl.google.com/android/repository/build-tools_r36_linux.zip
    echo "b0b6376977657e8ad9b969bacf4093601da2c6fb  $tmp/tools.zip"|sha1sum -c -
    python3 -m zipfile -e "$tmp/tools.zip" "$tmp/out"
    aapt=$(find "$tmp/out" -type f -name aapt -print -quit)
    chmod 700 "$aapt"
    mkdir -p "$base/tools"
    mv "$(dirname "$aapt")" "$base/tools/android-16"
fi
"$base/tools/android-16/aapt" dump badging candidate/app-release-unsigned.apk > candidate/badging
echo "Validated tag $tag on $commit"
