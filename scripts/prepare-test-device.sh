#!/usr/bin/env bash
set -euo pipefail

: "${ANDROID_SERIAL:?A disposable emulator serial is required}"
: "${SNAPPER_TEST_DEVICE_PIN:?The disposable emulator PIN is required}"
[[ "$ANDROID_SERIAL" == emulator-* && "$SNAPPER_TEST_DEVICE_PIN" =~ ^[0-9]{6}$ ]]

# Capture the whole dump before parsing: piping adb into an awk that exits early can SIGPIPE adb,
# which pipefail plus set -e would turn into a spurious script failure.
read_keyguard_state() {
    local policy
    policy=$(adb shell dumpsys window policy)
    awk '
        { sub(/\r$/, "") }
        $1 == "KeyguardServiceDelegate" { active = 1; next }
        active { print }
        active && /^ *interactiveState=/ { exit }
    ' <<< "$policy"
}

adb shell svc power stayon true
adb shell settings put system screen_off_timeout 2147483647
# Android 17 ignores lockscreen.disabled while a PIN is set; extend the re-lock grace timeout instead.
adb shell settings put secure lock_screen_lock_after_timeout 2147483647
adb shell input keyevent KEYCODE_WAKEUP

deadline=$((SECONDS + 60))
pin_submissions=0
next_pin_attempt=0
stable=0
keyguard=""
while ((SECONDS < deadline)); do
    keyguard=$(read_keyguard_state)
    if grep -qx ' *showing=false' <<< "$keyguard" &&
        grep -qx ' *inputRestricted=false' <<< "$keyguard" &&
        grep -qx ' *screenState=SCREEN_STATE_ON' <<< "$keyguard" &&
        grep -qx ' *interactiveState=INTERACTIVE_STATE_AWAKE' <<< "$keyguard"; then
        stable=$((stable + 1))
        if ((stable == 3)); then break; fi
    else
        stable=0
        # Wake whenever the screen state is unconfirmed (the #76 dump had no screen lines at all),
        # and independently dismiss and enter the PIN whenever the keyguard is showing.
        if ! grep -qx ' *screenState=SCREEN_STATE_ON' <<< "$keyguard" ||
            ! grep -qx ' *interactiveState=INTERACTIVE_STATE_AWAKE' <<< "$keyguard"; then
            adb shell input keyevent KEYCODE_WAKEUP
        fi
        if ((pin_submissions < 4 && SECONDS >= next_pin_attempt)) && grep -qx ' *showing=true' <<< "$keyguard"; then
            adb shell wm dismiss-keyguard
            sleep 2
            current_keyguard=$(read_keyguard_state)
            if grep -qx ' *showing=true' <<< "$current_keyguard"; then
                adb shell input text "$SNAPPER_TEST_DEVICE_PIN"
                adb shell input keyevent KEYCODE_ENTER
                pin_submissions=$((pin_submissions + 1))
                next_pin_attempt=$((SECONDS + 5))
            fi
        fi
    fi
    sleep 1
done
if ((stable < 3)); then
    printf 'Disposable emulator did not become awake and unlocked.\n' >&2
    printf '%s\n' "$keyguard" | grep -E '^ *(showing|inputRestricted|screenState|interactiveState)=' >&2
    exit 1
fi

home_component=$(adb shell cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME | tr -d '\r' | tail -n 1)
[[ "$home_component" == */* ]]
home_package=${home_component%%/*}
adb shell am start -W -a android.intent.action.MAIN -c android.intent.category.HOME > /dev/null
for attempt in $(seq 1 15); do
    resumed=$(adb shell dumpsys activity activities | grep -E 'topResumedActivity=|mResumedActivity:' || true)
    if grep -Fq "$home_package/" <<< "$resumed"; then
        printf 'Disposable emulator is awake, unlocked and has a resumed home activity.\n'
        exit 0
    fi
    sleep 1
done
printf 'Disposable emulator home activity did not resume.\n' >&2
exit 1
