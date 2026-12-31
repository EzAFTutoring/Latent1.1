#!/bin/bash
# Creates and starts an emulated tablet on a GitHub Linux machine.
set -euo pipefail
trap 'echo "--- emulator log"; tail -60 /tmp/emulator.log || true; df -h /home /tmp | cat; touch /tmp/emulator-failed' ERR
# Large tools for other languages that this throwaway machine comes with. The tablet needs the space.
sudo rm -rf /usr/share/dotnet /usr/local/.ghcup /usr/share/swift
echo 'KERNEL=="kvm", GROUP="kvm", MODE="0666", OPTIONS+="static_node=kvm"' | sudo tee /etc/udev/rules.d/99-kvm.rules > /dev/null
sudo udevadm control --reload-rules
sudo udevadm trigger --name-match=kvm

# The two tools below look in different places unless they are told.
export ANDROID_AVD_HOME="$HOME/.android/avd"
mkdir -p "$ANDROID_AVD_HOME"

image="system-images;android-35;google_apis;x86_64"
tools="$ANDROID_HOME/cmdline-tools/latest/bin"
yes 2> /dev/null | "$tools/sdkmanager" --licenses > /dev/null || true
# Google's server sometimes sends a broken file, so try more than once.
for attempt in 1 2 3; do
  if "$tools/sdkmanager" --install "$image" emulator platform-tools > /dev/null && [ -d "$ANDROID_HOME/${image//;//}" ]; then break; fi
  [ $attempt -lt 3 ]
  sleep 10
done
echo no | "$tools/avdmanager" create avd --force --name phone --package "$image" --device pixel_7 > /dev/null
sed -i '/^disk.dataPartition.size/d' "$ANDROID_AVD_HOME/phone.avd/config.ini"
echo "disk.dataPartition.size=3G" >> "$ANDROID_AVD_HOME/phone.avd/config.ini"
until [ -f /tmp/build-done ]; do sleep 2; done
nohup "$ANDROID_HOME/emulator/emulator" -avd phone -no-window -no-audio -no-boot-anim -no-snapshot -camera-back emulated -camera-front emulated \
  -gpu swiftshader_indirect -memory 4096 -cores 4 > /tmp/emulator.log 2>&1 &

adb="$ANDROID_HOME/platform-tools/adb"
sleep 8
pgrep -f "qemu-system" > /dev/null || { echo "The emulator stopped by itself"; false; }
timeout 300 "$adb" wait-for-device
timeout 300 bash -c "until [ \"\$('$adb' shell getprop sys.boot_completed 2> /dev/null | tr -d '\r')\" = 1 ]; do sleep 2; done"
"$adb" shell settings put global hide_error_dialogs 1
"$adb" shell settings put system screen_off_timeout 3600000
"$adb" shell svc power stayon true
"$adb" shell settings put global device_provisioned 1
"$adb" shell settings put secure user_setup_complete 1
for scale in window_animation_scale transition_animation_scale animator_duration_scale; do "$adb" shell settings put global $scale 0; done
"$adb" shell input keyevent 82
"$adb" shell wm size
sleep 25 # The first minute after starting is busy with Android's own chores.
"$adb" shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS > /dev/null || true
touch /tmp/emulator-ready
