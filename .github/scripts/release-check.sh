#!/usr/bin/env bash
# The judges' path on a fresh emulator, for a released APK: install it and Solana Mobile's Fake Wallet, open a risk
# card, sign in with Solana through Seeker Connect (the wallet's app-identity verification is recorded), wait for the
# server-verified "Signed in", open the sample Wallet X-ray, then "Delete my data" and check the app starts signed out.
# Screenshots, a screen recording of the sign-in, the last UI dump and logcat go to <out-dir>.
# Usage: bash .github/scripts/release-check.sh <tailguard.apk> <fakewallet.apk> <out-dir>
set -uo pipefail
APK="$1"
WALLET="$2"
OUT="$3"
mkdir -p "$OUT"
UI="$(dirname "$0")/ui.py"
PKG=app.tailguard
SUMMARY="$OUT/summary.txt"

log() { echo "$*" | tee -a "$SUMMARY"; }
shot() { adb exec-out screencap -p > "$OUT/$1.png" 2>/dev/null || true; }
dump() { adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1 && adb exec-out cat /sdcard/ui.xml > "$OUT/ui.xml" 2>/dev/null; }
finish() { adb logcat -d > "$OUT/logcat.txt" 2>/dev/null || true; }
fail() {
  log "FAIL: $*"
  shot zz-fail
  dump && cp "$OUT/ui.xml" "$OUT/zz-fail-ui.xml"
  python3 "$UI" "$OUT/ui.xml" > "$OUT/zz-fail-nodes.txt" 2>/dev/null || true
  finish
  exit 1
}
# find_node <regex>: one UI dump; prints "x y" of the first node whose text, description or id matches.
find_node() { dump && python3 "$UI" "$OUT/ui.xml" "$1"; }
node_text() { dump && python3 "$UI" "$OUT/ui.xml" "$1" --text; }
# wait_for <regex> [seconds]
wait_for() {
  local end=$((SECONDS + ${2:-60}))
  while [ $SECONDS -lt $end ]; do
    find_node "$1" >/dev/null && return 0
    sleep 2
  done
  return 1
}
tap_on() { local xy; xy=$(find_node "$1") || return 1; adb shell input tap $xy; }
# scroll_to <regex> [swipes]: swipes the page up until the node is on screen.
scroll_to() {
  for _ in $(seq 1 "${2:-12}"); do
    find_node "$1" >/dev/null && return 0
    adb shell input swipe 540 1700 540 900 400
    sleep 1
  done
  find_node "$1" >/dev/null
}
scroll_top() { for _ in 1 2 3 4 5 6; do adb shell input swipe 540 700 540 1900 150; done; sleep 1; }

CONNECT='Connect with Seeker|Connect wallet'

adb install -r "$WALLET" >/dev/null || fail "installing the Fake Wallet"
adb install -r "$APK" >/dev/null || fail "installing Tailguard"
log "Installed: $(adb shell dumpsys package $PKG | grep -m1 -o 'versionName=[^ ]*')"
adb logcat -c

adb shell am start -W -n $PKG/.MainActivity >/dev/null
wait_for 'The price on screen' 90 || fail "home screen"
shot 01-home
log "OK home screen"

# A risk card from a sample token (live data through the backend).
scroll_to '^SKR$' || fail "SKR sample chip"
tap_on '^SKR$' || fail "tap SKR"
wait_for 'If you sold now' 90 || fail "SKR risk card"
VERDICT=$(node_text '^(Lower risk|Caution|High risk|Not enough data)$') || fail "risk verdict"
shot 02-skr-card
log "OK risk card: SKR is '$VERDICT'"
adb shell input keyevent KEYCODE_BACK
sleep 2

# Sign in with Solana: Seeker Connect -> Fake Wallet -> server verification.
scroll_top
scroll_to "$CONNECT" 6 || fail "Connect button"
adb shell "screenrecord --time-limit 150 /sdcard/signin.mp4" >/dev/null 2>&1 &
tap_on "$CONNECT" || fail "tap Connect"
wait_for 'sign in with solana' 60 || fail "Fake Wallet sign-in screen"
VERIFY=""
for attempt in 1 2; do
  if wait_for 'Verification successful' 20; then
    VERIFY="Verification successful (attempt $attempt)"
    break
  fi
  VERIFY="$(node_text 'verification' || echo 'no status shown') (attempt $attempt)"
  shot "03-wallet-status-attempt$attempt"
  if [ $attempt -eq 1 ]; then
    # The Fake Wallet waits only 3 s for the check; a cold emulator can be slower. Decline and try once more.
    tap_on '^decline$' || adb shell input keyevent KEYCODE_BACK
    wait_for "$CONNECT" 60 || fail "back in Tailguard after declining"
    sleep 3
    tap_on "$CONNECT" || fail "tap Connect (second try)"
    wait_for 'sign in with solana' 60 || fail "Fake Wallet sign-in screen (second try)"
  fi
done
log "Wallet app-identity check: $VERIFY"
shot 03-wallet-signin
tap_on '^sign in$' || fail "the wallet's SIGN IN button"
wait_for '^Signed in' 90 || fail "Signed in"
wait_for 'server verified your wallet' 15 || log "note: the 'server verified' line was not seen"
shot 04-signed-in
log "OK signed in: $(node_text '^Signed in' || true)"
if wait_for 'Seeker Genesis Token|Seeker verified' 60; then
  log "OK Seeker Genesis Token check answered: $(node_text 'Seeker Genesis Token|Seeker verified' | cut -c1-90)"
else
  log "note: no Seeker Genesis Token answer seen"
fi
adb shell pkill -INT screenrecord >/dev/null 2>&1 || true
sleep 3
adb pull /sdcard/signin.mp4 "$OUT/signin.mp4" >/dev/null 2>&1 || log "note: no screen recording"

# The sample wallet X-ray.
if scroll_to '^Sample wallet$' 6 && tap_on '^Sample wallet$' && wait_for 'If sold now' 120; then
  shot 05-sample-xray
  log "OK sample Wallet X-ray"
  adb shell input keyevent KEYCODE_BACK
  sleep 2
else
  log "note: sample Wallet X-ray not confirmed"
  shot 05-sample-xray-missing
  adb shell input keyevent KEYCODE_BACK
  sleep 2
fi

# About Tailguard, then Delete my data.
scroll_to 'About Tailguard' 20 || fail "About card"
scroll_to '^Delete my data$' 4 || fail "Delete my data button"
shot 06-about
tap_on '^Delete my data$' || fail "tap Delete my data"
wait_for 'Delete my data\?' 10 || fail "delete dialog"
shot 07-delete-dialog
tap_on '^Delete$' || fail "confirm Delete"
sleep 6
if adb shell pidof $PKG >/dev/null 2>&1; then log "note: the app process still runs after Delete"; fi
adb shell am start -W -n $PKG/.MainActivity >/dev/null
wait_for 'The price on screen' 90 || fail "home screen after Delete"
scroll_top
if find_node '^Signed in' >/dev/null; then fail "still signed in after Delete my data"; fi
wait_for "$CONNECT" 30 || fail "Connect button after Delete"
shot 08-after-delete
log "OK Delete my data: the app restarted signed out"

finish
if grep -A4 'FATAL EXCEPTION' "$OUT/logcat.txt" | grep -q "$PKG"; then fail "a crash of $PKG in logcat"; fi
log "PASS"
