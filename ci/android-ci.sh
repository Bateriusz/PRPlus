#!/usr/bin/env bash
set -euo pipefail

mode=${1:?usage: android-ci.sh build|instrumentation}
case "$mode" in build|instrumentation) ;; *) exit 2 ;; esac
root=${RUNNER_TEMP:?RUNNER_TEMP is required}/prplus-ci
mkdir -p "$root"
phase=setup
emulator_pid=''
gradle=(./gradlew --no-daemon --console=plain)
serial=emulator-5554
adb=("${ANDROID_HOME:?ANDROID_HOME is required}/platform-tools/adb" -s "$serial")

finish() {
    local rc=$?
    trap - EXIT INT TERM
    set +e
    python3 ci/android-report.py "$mode" "$root" "$phase" "$rc"
    local report_rc=$?
    if ((rc == 0 && report_rc != 0)); then
        rc=$report_rc
    fi
    if [[ "$mode" == instrumentation && -n "$emulator_pid" ]]; then
        if ((rc != 0)); then
            if timeout 5s "${adb[@]}" get-state >/dev/null 2>&1; then
                timeout 15s "${adb[@]}" logcat -d -v threadtime -t 1200 \
                    > "$root/logcat.txt" 2> "$root/logcat-error.txt"
                if timeout 15s "${adb[@]}" exec-out screencap -p \
                    > "$root/failure.png.part" 2> "$root/screenshot-error.txt" &&
                    [[ -s "$root/failure.png.part" ]]; then
                    mv "$root/failure.png.part" "$root/failure.png"
                else
                    rm -f -- "$root/failure.png.part"
                fi
                # This fixed-name synthetic diagnostic is written by the
                # actual menu regression at the failing assertion, before teardown.
                if timeout 10s "${adb[@]}" exec-out run-as pl.prplus.archive cat files/prplus-search-menu-diagnostic.png \
                    > "$root/search-menu-diagnostic.png.part" 2>/dev/null &&
                    python3 ci/android-report.py validate-ui-image "$root/search-menu-diagnostic.png.part" >/dev/null 2>&1; then
                    mv "$root/search-menu-diagnostic.png.part" "$root/search-menu-diagnostic.png"
                else
                    rm -f -- "$root/search-menu-diagnostic.png.part"
                fi
                # Fixed-name synthetic frames captured in the failing test, before its Activity closes.
                local image output
                for image in artwork-display-diagnostic mini-touch-diagnostic; do
                    output="$root/$image.png"
                    if timeout 10s "${adb[@]}" exec-out run-as pl.prplus.archive cat "files/prplus-ui-$image.png" \
                        > "$output.part" 2>/dev/null &&
                        python3 ci/android-report.py validate-ui-image "$output.part" >/dev/null 2>&1; then
                        mv "$output.part" "$output"
                    else
                        rm -f -- "$output.part"
                    fi
                done
            else
                echo "Device offline or unreachable; no logcat or screenshot could be retrieved." \
                    >> "$root/device.txt"
            fi
        fi
        kill "$emulator_pid" 2>/dev/null
        for ((attempt = 0; attempt < 5; attempt++)); do
            kill -0 "$emulator_pid" 2>/dev/null || break
            sleep 1
        done
        kill -KILL "$emulator_pid" 2>/dev/null
        wait "$emulator_pid" 2>/dev/null
    fi
    exit "$rc"
}
trap finish EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

# One scratch Android home for both APK build/signing and the connected run.
export ANDROID_USER_HOME="$RUNNER_TEMP/prplus-android-user"
mkdir -p "$ANDROID_USER_HOME"
python3 ci/android-report.py prepare "$mode" "$root"

{
    printf 'event=%s\n' "${GITHUB_EVENT_NAME:-local}"
    printf 'tested_checkout=%s\n' "$(git rev-parse HEAD)"
    printf 'tested_tree=%s\n' "$(git rev-parse 'HEAD^{tree}')"
    printf 'event_head=%s\n' "${PRPLUS_EVENT_HEAD:-unknown}"
    printf 'event_base=%s\n' "${PRPLUS_EVENT_BASE:-not-a-pr}"
    printf 'runner=%s\n' "${RUNNER_OS:-Linux}"
} | tee "$root/provenance.txt"

if [[ "$mode" == build ]]; then
    phase=gradle-build
    timeout --kill-after=20s 16m "${gradle[@]}" \
        :app:assembleDebug :app:testDebugUnitTest :app:lintDebug 2>&1 | tee "$root/gradle.log"
    phase=finished
    exit 0
fi

phase=kvm
if [[ ! -c /dev/kvm ]]; then
    echo 'The GitHub-hosted runner did not expose /dev/kvm; cannot run accelerated Android tests.' | tee "$root/device.txt"
    exit 1
fi
# The restricted grant is to the current job user on an ephemeral hosted VM.
if [[ ! -r /dev/kvm || ! -w /dev/kvm ]]; then
    if [[ "${GITHUB_ACTIONS:-}" != true || "${RUNNER_ENVIRONMENT:-}" != github-hosted ]]; then
        echo 'Configure KVM access for this user before running on a local or shared host.' | tee "$root/device.txt"
        exit 1
    fi
    sudo chown "$(id -u)" /dev/kvm
    sudo chmod u+rw /dev/kvm
fi
emulator="$ANDROID_HOME/emulator/emulator"
"$emulator" -accel-check 2>&1 | tee "$root/device.txt"
"$emulator" -version 2>&1 | tee -a "$root/device.txt"

# Build the two APKs before starting the emulator to avoid redundant parallel host load.
phase=test-apk-build
timeout --kill-after=20s 16m "${gradle[@]}" \
    :app:assembleDebug :app:assembleDebugAndroidTest 2>&1 | tee "$root/gradle-apks.log"

phase=device-boot
export ANDROID_AVD_HOME="$ANDROID_USER_HOME/avd"
export ANDROID_SERIAL="$serial"
avd="$ANDROID_AVD_HOME/PRPlus36.avd"
mkdir -p "$avd"
printf 'avd.ini.encoding=UTF-8\npath=%s\npath.rel=avd/PRPlus36.avd\ntarget=android-36\n' "$avd" \
    > "$ANDROID_AVD_HOME/PRPlus36.ini"
cat > "$avd/config.ini" <<'CONFIG'
AvdId=PRPlus36
abi.type=x86_64
avd.ini.displayname=PRPlus Android 36
avd.ini.encoding=UTF-8
disk.dataPartition.size=1500M
hw.cpu.arch=x86_64
hw.cpu.ncore=2
hw.gpu.enabled=yes
hw.gpu.mode=swiftshader
hw.lcd.density=320
hw.lcd.height=1280
hw.lcd.width=720
hw.ramSize=2048
image.sysdir.1=system-images/android-36/default/x86_64/
tag.display=Default Android System Image
tag.id=default
CONFIG
timeout 20s "$ANDROID_HOME/platform-tools/adb" start-server
"$emulator" -avd PRPlus36 -accel on -no-metrics -no-window -no-audio -no-boot-anim \
    -no-snapshot -gpu swiftshader -memory 2048 -cores 2 -port 5554 \
    > "$root/emulator.log" 2>&1 &
emulator_pid=$!
deadline=$((SECONDS + 300))
boot=''
while ((SECONDS < deadline)); do
    if ! kill -0 "$emulator_pid" 2>/dev/null; then
        echo "Emulator exited before becoming ready; see emulator.log" | tee -a "$root/device.txt"
        exit 1
    fi
    boot=$(timeout 5s "${adb[@]}" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r' || true)
    if [[ "$boot" == 1 ]] && timeout 5s "${adb[@]}" shell pm path android >/dev/null 2>&1; then
        break
    fi
    sleep 3
done
if ((SECONDS >= deadline)); then
    echo "Emulator or Android package manager did not become ready within 300s." | tee -a "$root/device.txt"
    exit 1
fi
{
    printf 'emulator_serial=%s\n' "$serial"
    for property in ro.build.version.sdk ro.build.version.release ro.product.cpu.abi ro.build.fingerprint; do
        printf '%s=' "$property"
        timeout 10s "${adb[@]}" shell getprop "$property" | tr -d '\r'
    done
} | tee -a "$root/device.txt"
test "$(timeout 5s "${adb[@]}" shell getprop ro.build.version.sdk | tr -d '\r')" = 36
test "$(timeout 5s "${adb[@]}" shell getprop ro.product.cpu.abi | tr -d '\r')" = x86_64
timeout 10s "${adb[@]}" shell input keyevent 82
for animation in window_animation_scale transition_animation_scale animator_duration_scale; do
    timeout 10s "${adb[@]}" shell settings put global "$animation" 0
done

phase=gradle-instrumentation
# Retain these two APKs on this disposable emulator long enough for run-as.
timeout --kill-after=20s 12m "${gradle[@]}" \
    -Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true \
    :app:connectedDebugAndroidTest 2>&1 | tee "$root/gradle.log"

# Export only known fixture images after the test gate succeeds. Before this
# phase, preserve the original test/runner failure attribution and diagnostics.
phase=ui-evidence
mkdir -p "$root/ui-screenshots"
missing=0
for image in home startup-directory-index startup-home-episode-index link-preview programme-complete selected-programme-source player mini-player \
    redesign-home-active redesign-catalogue redesign-catalogue-restored redesign-search-initial redesign-search-results \
    redesign-programme redesign-favourites redesign-history redesign-full-player redesign-partial redesign-light \
    artwork-home artwork-catalogue artwork-mini artwork-full artwork-dread-full artwork-fallback artwork-light station-logo-home \
    prp14-episode-list prp14-episode-detail prp14-full-player; do
    output="$root/ui-screenshots/$image.png"
    if timeout 10s "${adb[@]}" exec-out run-as pl.prplus.archive cat "files/prplus-ui-$image.png" \
        > "$output.part" 2>> "$root/ui-screenshots/export.log" &&
        python3 ci/android-report.py validate-ui-image "$output.part"; then
        mv "$output.part" "$output"
    else
        rm -f -- "$output.part"
        printf 'UI screenshot unavailable or invalid: %s\n' "$image" >> "$root/ui-screenshots/export.log"
        missing=1
    fi
done
if ((missing)); then exit 1; fi
phase=finished
