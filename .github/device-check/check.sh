#!/usr/bin/env bash
# The device check (see .github/workflows/device-check.yml): the app, on the
# emulator start-emulator.sh started, set up with a stand-in player, then
# blocked by the phone in the ways phones block one app, and with Wi-Fi and
# mobile data turned off and on again. Checks the app says so where the phone's
# blocking it, and not where the phone's only offline, and that it connects
# again after. Given two released APKs, also that the app connects after one's
# installed over the other with Wi-Fi and mobile data off. Prints PASS, FAIL and
# NOTE lines, screenshots (small JPEGs, as base64 between BEGIN and END lines)
# and the app's log, and fails where any check did.
#
#   WEB_DIR=plexamp-web/web .github/device-check/check.sh app-debug.apk [old.apk new.apk]
set -uo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
apk="$1"
web="${WEB_DIR:?}"
tmp="${RUNNER_TEMP:-/tmp}"
pkg=io.github.kamakazedan.plexampweb
export PATH="${ANDROID_HOME:?}/platform-tools:$PATH"

results=()
failures=0
step() { echo; echo "=== $* ==="; }
pass() { echo "PASS: $*"; results+=("PASS: $*"); }
fail() { echo "FAIL: $*"; results+=("FAIL: $*"); failures=$((failures + 1)); }
note() { echo "NOTE: $*"; results+=("NOTE: $*"); }

screen() {
  adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1
  adb shell cat /sdcard/ui.xml 2> /dev/null
}
texts() { screen | python3 "$here/ui.py" texts; }
on_screen() { screen | python3 "$here/ui.py" has "$1"; }
wait_for() {
  local end=$((SECONDS + $2))
  while [ $SECONDS -lt $end ]; do
    on_screen "$1" && return 0
    sleep 2
  done
  return 1
}
wait_gone() {
  local end=$((SECONDS + $2))
  while [ $SECONDS -lt $end ]; do
    on_screen "$1" || return 0
    sleep 2
  done
  return 1
}
tap_by() {
  local at
  at="$(screen | python3 "$here/ui.py" "$1" "$2")" || {
    echo "(no \"$2\" on screen: it has)"
    texts | sed 's/^/  /'
    return 1
  }
  # shellcheck disable=SC2086
  adb shell input tap $at
}
tap() { tap_by tap "$1"; }
front() {
  adb shell am start -n "$pkg/.ui.MainActivity" > /dev/null
  sleep 2
}
resumed() { adb shell dumpsys activity activities | grep -m1 -E "mResumedActivity|topResumedActivity" | tr -d '\r'; }
applog() {
  echo "--- the app's log ---"
  adb logcat -d -v time -s BlockWatch:I PlayerClient:I MainActivity:I AndroidRuntime:E | tail -n "${1:-30}"
  echo "---"
}
android_says() {
  echo "--- Android on the app's connection ---"
  adb shell dumpsys connectivity | grep -i -E "blocked|uid[ =]*$uid\b" | head -n 15
  echo "---"
}
shot() {
  adb exec-out screencap -p > "$tmp/$1.png"
  if "$tmp/venv/bin/python" - "$tmp/$1.png" "$tmp/$1.jpg" <<'PY'; then
import sys
from PIL import Image
im = Image.open(sys.argv[1]).convert("RGB")
im.thumbnail((400, 900))
im.save(sys.argv[2], quality=55)
PY
    echo "-----BEGIN SCREENSHOT $1-----"
    base64 -w 120 "$tmp/$1.jpg"
    echo "-----END SCREENSHOT $1-----"
  fi
}

# Signs in as far as plex.tv: "reached" (plex.tv made a sign-in, so the browser
# opened, or there's none), "failed" (it says it couldn't), or "unknown".
sign_in() {
  front
  tap "Sign in with Plex" > /dev/null || {
    echo unknown
    return
  }
  local end=$((SECONDS + 45)) seen
  while [ $SECONDS -lt $end ]; do
    sleep 3
    front
    seen="$(texts)"
    if grep -q -e "Sign in on plex.tv" -e "No browser was found" <<< "$seen"; then
      echo reached
      return
    fi
    if grep -q -e "t reach plex.tv" -e "plex.tv answered" <<< "$seen"; then
      echo failed
      return
    fi
  done
  echo unknown
}

# Blocked by whatever `block` does, and lifted by `unblock`: sign-in fails, the
# app says the phone's blocking it (and its button opens the app's settings,
# where `settings` is "settings"), and once lifted the notice goes by itself and
# sign-in works again.
blocked_check() {
  local name="$1" block="$2" unblock="$3" settings="${4:-}" r
  adb logcat -c
  if ! eval "$block"; then
    note "$name: couldn't block the app that way here"
    return
  fi
  sleep 2
  r="$(sign_in)"
  [ "$r" = failed ] && pass "$name: signing in says it couldn't reach plex.tv" || fail "$name: signing in: $r"
  if wait_for "Your phone is blocking" 120; then
    pass "$name: the app says the phone is blocking it"
  else
    fail "$name: the app didn't say the phone is blocking it"
  fi
  shot "$name"
  applog 40
  android_says
  if [ "$settings" = settings ] && on_screen "Your phone is blocking"; then
    tap "Settings" > /dev/null
    sleep 3
    local top
    top="$(resumed)"
    echo "$top"
    if grep -q -i "settings" <<< "$top" && ! grep -q "$pkg" <<< "$top"; then
      pass "$name: the notice's Settings opens the app's settings"
    else
      fail "$name: the notice's Settings opened: $top"
    fi
    shot "$name-settings"
    adb shell input keyevent 4
    sleep 3
    front
    wait_for "Your phone is blocking" 30 && pass "$name: back from settings, still blocked, it says so again" || fail "$name: back from settings, still blocked, it didn't say so"
  fi
  eval "$unblock"
  adb logcat -c
  if wait_gone "Your phone is blocking" 75; then
    pass "$name: once unblocked, the notice went by itself"
  else
    fail "$name: once unblocked, the notice stayed"
  fi
  applog 20
  r="$(sign_in)"
  [ "$r" = reached ] && pass "$name: once unblocked, signing in reaches plex.tv" || fail "$name: once unblocked, signing in: $r"
}

step "The app"
adb install -r -g "$apk" || exit 1
uid="$(adb shell pm list packages -U "$pkg" | sed -n 's/.*uid:\([0-9]*\).*/\1/p' | tr -d '\r')"
echo "$pkg is uid $uid"
echo "--- cmd connectivity ---"
adb shell cmd connectivity help 2>&1 | grep -i -E "chain|package-networking" || echo "(nothing on blocking packages)"

step "A stand-in player"
python3 "$here/player.py" "$web" 8080 > "$tmp/player.log" 2>&1 &
sleep 1
curl -sf -o /dev/null http://127.0.0.1:8080/ && echo "serving $web" || { echo "the stand-in player didn't start"; exit 1; }

step "Setting up"
adb logcat -c
front
wait_for "Your player" 30 || { texts; fail "the app didn't open on its address screen"; }
tap_by tap-id address > /dev/null
adb shell input text "10.0.2.2:8080"
tap "Continue" > /dev/null
if wait_for "Other ways to sign in" 30; then
  pass "the stand-in player is found at 10.0.2.2:8080"
else
  fail "the stand-in player wasn't found"
  texts
  applog
fi
shot setup

step "Signing in, nothing blocked"
r="$(sign_in)"
[ "$r" = reached ] && pass "nothing blocked: signing in reaches plex.tv" || fail "nothing blocked: signing in: $r"
sleep 20
front
on_screen "Your phone is blocking" && fail "nothing blocked: the app said the phone is blocking it" || pass "nothing blocked: no notice"

step "Blocked by Android's own per-app switch (cmd connectivity set-package-networking-enabled)"
blocked_check package-switch \
  "adb shell cmd connectivity set-chain3-enabled true && adb shell cmd connectivity set-package-networking-enabled false $pkg && adb shell cmd connectivity get-package-networking-enabled $pkg" \
  "adb shell cmd connectivity set-package-networking-enabled true $pkg; adb shell cmd connectivity set-chain3-enabled false" \
  settings

step "Blocked by firewall rules (root)"
adb root > /dev/null 2>&1
sleep 3
adb wait-for-device
for target in DROP REJECT; do
  blocked_check "firewall-$target" \
    "adb shell iptables -I OUTPUT 1 -m owner --uid-owner $uid -j $target && adb shell ip6tables -I OUTPUT 1 -m owner --uid-owner $uid -j $target" \
    "adb shell iptables -D OUTPUT -m owner --uid-owner $uid -j $target; adb shell ip6tables -D OUTPUT -m owner --uid-owner $uid -j $target"
done

# Nothing past the emulator's own network answers anyone, the app or Android, and
# the stand-in player doesn't either, while Android's connection stays up: as in
# a tunnel, or behind a router that's lost the internet. Not the phone blocking
# the app, so no notice. (adb, the emulator's DNS and loopback still work.)
step "Nothing answering anyone, the connection still up (a tunnel, say)"
dead_rules=(
  "OUTPUT 1 ! -o lo ! -d 10.0.2.0/24 -j DROP"
  "OUTPUT 1 -d 10.0.2.2 -p tcp --dport 8080 -j DROP"
)
adb logcat -c
if adb shell iptables -I ${dead_rules[0]} && adb shell iptables -I ${dead_rules[1]} && adb shell ip6tables -I OUTPUT 1 ! -o lo -j DROP; then
  r="$(sign_in)"
  [ "$r" = failed ] && pass "dead zone: signing in says it couldn't reach plex.tv" || fail "dead zone: signing in: $r"
  if wait_for "Your phone is blocking" 100; then
    fail "dead zone: the app said the phone is blocking it (nothing answers anyone)"
  else
    pass "dead zone: no notice (nothing answers anyone, so it isn't the phone)"
  fi
  shot dead-zone
  applog 30
  echo "--- Android on the connection ---"
  adb shell dumpsys connectivity | grep -E "NetworkAgentInfo|everValidated|lastValidated" | head -n 6
  echo "---"
else
  note "dead zone: couldn't set it up here"
fi
adb shell iptables -D ${dead_rules[1]/OUTPUT 1/OUTPUT}
adb shell iptables -D ${dead_rules[0]/OUTPUT 1/OUTPUT}
adb shell ip6tables -D OUTPUT ! -o lo -j DROP

step "Wi-Fi and mobile data off, then on again"
adb logcat -c
adb shell svc wifi disable
adb shell svc data disable
sleep 10
adb shell dumpsys connectivity | grep -m1 -i "Active default network" | tr -d '\r'
r="$(sign_in)"
[ "$r" = failed ] && pass "offline: signing in says it couldn't reach plex.tv" || fail "offline: signing in: $r"
sleep 25
front
if on_screen "Your phone is blocking"; then
  fail "offline: the app said the phone is blocking it (it's only offline)"
else
  pass "offline: no notice (offline isn't the phone blocking the app)"
fi
shot offline
applog 20
adb shell svc wifi enable
adb shell svc data enable
for _ in $(seq 1 30); do
  adb shell dumpsys connectivity | grep -q "VALIDATED" && break
  sleep 2
done
sleep 5
adb shell dumpsys connectivity | grep -m1 -i "Active default network" | tr -d '\r'
r="$(sign_in)"
[ "$r" = reached ] && pass "back online: signing in reaches plex.tv" || fail "back online: signing in: $r"

step "Closed and opened again"
adb shell am force-stop "$pkg"
adb logcat -c
front
wait_for "Other ways to sign in" 30 || texts
r="$(sign_in)"
[ "$r" = reached ] && pass "reopened: signing in reaches plex.tv" || fail "reopened: signing in: $r"

step "The player's page, opened while blocked"
# (Its own sign-in page, from the saved copy: it asks the player whether it has an
# offline password, which the phone refuses.)
adb logcat -c
adb shell cmd connectivity set-chain3-enabled true > /dev/null 2>&1
adb shell cmd connectivity set-package-networking-enabled false "$pkg" > /dev/null 2>&1
front
tap "Other ways to sign in" > /dev/null
if wait_for "Your phone is blocking" 120; then
  pass "player page: the app says the phone is blocking it"
else
  note "player page: no notice (the page asked for nothing, or the app missed it)"
fi
shot player-page-blocked
applog 40
adb shell cmd connectivity set-package-networking-enabled true "$pkg" > /dev/null 2>&1
adb shell cmd connectivity set-chain3-enabled false > /dev/null 2>&1

# The released APKs (`old`, then `new` installed over it, as an update): set up
# with the stand-in player, Wi-Fi and mobile data turned off, the update made,
# then Wi-Fi and data turned on again; and the update made once they're back.
old="${2:-}"
new="${3:-}"
released() {
  adb uninstall "$pkg" > /dev/null 2>&1
  adb install -g "$old" > /dev/null || return 1
  uid="$(adb shell pm list packages -U "$pkg" | sed -n 's/.*uid:\([0-9]*\).*/\1/p' | tr -d '\r')"
  adb logcat -c
  front
  wait_for "Your player" 30 || return 1
  tap_by tap-id address > /dev/null
  adb shell input text "10.0.2.2:8080"
  tap "Continue" > /dev/null
  wait_for "Other ways to sign in" 30
}
radios() {
  if [ "$1" = off ]; then
    adb shell svc wifi disable
    adb shell svc data disable
    sleep 10
    return
  fi
  adb shell svc wifi enable
  adb shell svc data enable
  for _ in $(seq 1 30); do
    adb shell dumpsys connectivity | grep -q "VALIDATED" && break
    sleep 2
  done
  sleep 5
}
net_state() {
  echo "--- the app and its network (uid $uid) ---"
  adb shell dumpsys package "$pkg" | grep -E "versionName|android.permission.INTERNET" | head -n 3
  adb shell dumpsys connectivity | grep -E "UID=$uid " | head -n 3
  adb shell dumpsys connectivity trafficcontroller 2> /dev/null | grep -E "(^|[^0-9])$uid([^0-9]|$)" | head -n 10
  echo "---"
}
if [ -n "$old" ] && [ -n "$new" ]; then
  from="$(basename "$old" .apk)"
  to="$(basename "$new" .apk)"

  step "$from updated to $to with Wi-Fi and mobile data off (the released APKs)"
  if released; then
    r="$(sign_in)"
    [ "$r" = reached ] && pass "$from: signing in reaches plex.tv" || fail "$from: signing in: $r"
    net_state
    radios off
    r="$(sign_in)"
    [ "$r" = failed ] && pass "$from, offline: signing in says it couldn't reach plex.tv" || fail "$from, offline: signing in: $r"
    adb shell input keyevent 3
    if adb install -r "$new"; then pass "$to installed over $from while offline"; else fail "$to didn't install over $from"; fi
    radios on
    adb shell dumpsys connectivity | grep -m1 -i "Active default network" | tr -d '\r'
    net_state
    r="$(sign_in)"
    [ "$r" = reached ] && pass "updated while offline, back online: signing in reaches plex.tv" || fail "updated while offline, back online: signing in: $r"
    adb shell am force-stop "$pkg"
    r="$(sign_in)"
    [ "$r" = reached ] && pass "updated while offline, closed and reopened: signing in reaches plex.tv" || fail "updated while offline, closed and reopened: signing in: $r"
    shot updated-offline
  else
    fail "$from wasn't set up"
    texts
  fi

  step "$from updated to $to once Wi-Fi and mobile data are back on"
  if released; then
    r="$(sign_in)"
    [ "$r" = reached ] && pass "$from again: signing in reaches plex.tv" || fail "$from again: signing in: $r"
    radios off
    radios on
    adb shell input keyevent 3
    if adb install -r "$new"; then pass "$to installed over $from once back online"; else fail "$to didn't install over $from"; fi
    net_state
    r="$(sign_in)"
    [ "$r" = reached ] && pass "updated once back online: signing in reaches plex.tv" || fail "updated once back online: signing in: $r"
  else
    fail "$from wasn't set up again"
    texts
  fi
fi

step "What the stand-in player was asked for"
tail -n 40 "$tmp/player.log"

step "Results"
printf '%s\n' "${results[@]}"
echo "$failures failed"
[ "$failures" -eq 0 ]
