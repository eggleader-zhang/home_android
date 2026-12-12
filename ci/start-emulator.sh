#!/usr/bin/env bash
set -eu
: "${ANDROID_HOME:?}"
: "${ANDROID_AVD_HOME:?}"
api="${1:-37.0}"
abi="${2:-x86_64}"
name=Home${api%.*}
avd="$ANDROID_AVD_HOME/$name.avd"
mkdir -p "$avd"
cat > "$ANDROID_AVD_HOME/$name.ini" <<INI
avd.ini.encoding=UTF-8
path=$avd
target=android-$api
INI
cat > "$avd/config.ini" <<INI
AvdId=$name
avd.ini.encoding=UTF-8
avd.ini.displayname=$name
abi.type=$abi
hw.cpu.arch=${abi%-v8a}
hw.cpu.ncore=4
hw.ramSize=3072
hw.gpu.enabled=yes
hw.gpu.mode=auto
hw.keyboard=yes
hw.lcd.width=1080
hw.lcd.height=2400
hw.lcd.density=420
hw.sensors.orientation=yes
hw.audioInput=no
hw.audioOutput=yes
hw.mainKeys=no
hw.camera.back=none
hw.camera.front=none
disk.dataPartition.size=3584M
image.sysdir.1=system-images/android-$api/default/$abi/
tag.display=Default
tag.id=default
showDeviceFrame=no
fastboot.forceColdBoot=yes
INI
exec "$ANDROID_HOME/emulator/emulator" -avd "$name" -port "${HOME_EMU_PORT:-5554}" -no-window -no-snapshot -no-boot-anim -no-metrics -gpu swiftshader_indirect -noaudio -camera-back none -camera-front none -accel on
