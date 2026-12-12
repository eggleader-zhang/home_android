#!/usr/bin/env bash
# A disposable emulator per API. No repository checkout, host folders, network or credentials in the VM container.
set -euo pipefail
cd "$(dirname "$0")/.."
image=egg-home-device:37-1
sdk=egg-home-sdk-37r6-26r1-emu16970787
docker build --pull=false -t "$image" - < ci/emulator.Dockerfile
docker run --rm -i -v "$sdk:/sdk" "$image" bash -s < ci/emulator-sdk.sh
mkdir -p device-results
tid=""
cleanup() {
    if [[ -n "$tid" ]]; then
        docker cp "$tid:/results/." device-results/ || true
        docker rm -f "$tid" >/dev/null
    fi
}
trap cleanup EXIT
for api in 37.0 26; do
    tid=$(docker create --device /dev/kvm --network none --memory 6g --cpus 4 -v "$sdk:/sdk:ro" "$image" bash device-test.sh "$api")
    docker cp ci/start-emulator.sh "$tid:/device/"
    docker cp ci/device-test.sh "$tid:/device/"
    if [[ $# -ge 1 ]]; then
        docker cp "$1" "$tid:/device/signed.apk"
        if [[ $# -ge 2 ]]; then docker cp "$2" "$tid:/device/previous.apk"; fi
    else
        docker cp app/build/outputs/apk/debug/app-debug.apk "$tid:/device/debug.apk"
        docker cp app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk "$tid:/device/tests.apk"
    fi
    docker start -a "$tid"
    cleanup
    tid=""
done
