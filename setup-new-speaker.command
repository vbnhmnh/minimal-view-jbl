#!/bin/bash
# Turns a JBL Link View that still runs the retail demo into a Minimal View + Spotify Speaker.
#   bash setup-new-speaker.command           full setup (safe to run again if interrupted)
#   bash setup-new-speaker.command --check   only shows how far the speaker is, changes nothing
# Never unlocks the bootloader, never roots. Only the data partition is flashed, and only after you confirm.
cd "$(dirname "$0")" || exit 1

# Put the serials of speakers already in use in protected-speakers.txt (one per line): this script will never touch them.
PROTECTED="$(cat protected-speakers.txt 2>/dev/null)"
KIT="${KIT:-$HOME/Downloads/JBL-Link-View-1.10}"
TOOLS=../work/toolchain/android-sdk/platform-tools
ADB="${ADB:-$TOOLS/adb}"; [ -x "$ADB" ] || ADB="$(command -v adb)"
FB="${FB:-$TOOLS/fastboot}"; [ -x "$FB" ] || FB="$(command -v fastboot)"
KEY="$KIT/adb/.android/adbkey"
IMG="${IMG:-$(find "$KIT" -name myimage.img -type f 2>/dev/null | head -1)}"
IMG_SIZE=1129041920
IMG_SHA="${IMG_SHA:-ea9b4ff4414afe6faba3c80fbc5c2737782098a736f179178ce29b457eeacccf}"
GB_APK="$KIT/JBL/apks/Gboard.apk"
GB_SHA="${GB_SHA:-76eccba5c43ad50d6ba5e0cebedf5ee146043ff1b8738e808351aa4e0f305ef9}"
FINGER='Things/iot_msm8x53_som/msm8x53_som:7.0/NIJ1.180321.013/4749625:user/test-keys'
ZONE="$(readlink /etc/localtime | sed 's|.*/zoneinfo/||')"; [ -n "$ZONE" ] || ZONE=UTC   # same time zone as the Mac

L=local.minimalview.launcher; P=local.loaspotify
NAV=$L/$L.MinimalAccessibilityService; MEDIA=$L/$L.PlayerNotificationListener
STOCK=com.android.iotlauncher; DEMO=com.google.smartdisplay; GMS=com.google.android.gms
CORE=com.google.assistant.core; GB=com.google.android.inputmethod.latin
IME=$GB/com.android.inputmethod.latin.LatinIME
NAME_KEY=local_speaker_name; DEFAULT_NAME="JBL Link View"   # must match SpeakerName.java in both apps
KEYFILE=/sdcard/Android/data/$P/files/api-key

S=""; LOG=/dev/null; CHECK=""; KEY_SENT=""
case "$1" in --check) CHECK=1;; "") ;; *) echo "Unknown option: $1"; exit 1;; esac

say()  { echo "$*"; echo "$*" >> "$LOG"; }
step() { say ""; say "== $*"; }
remove_temp_key() { [ -n "$KEY_SENT" ] && "$ADB" -s "$S" shell "rm -f $KEYFILE" </dev/null >/dev/null 2>&1; KEY_SENT=""; }
die()  { remove_temp_key; say ""; say "STOPPED: $1"; [ "$LOG" = /dev/null ] || echo "Log: $LOG"; exit 1; }
trap 'echo; die "Ctrl+C pressed. Run the script again to continue."' INT
sh_()  { "$ADB" -s "$S" shell "$@" </dev/null 2>&1 | tr -d '\r'; }
ask()  { local a; printf '%s ' "$1"; read -r a || a=""   # ask "question" word: true if that word was typed, in any case
  [ "$(printf %s "$a" | tr '[:upper:]' '[:lower:]')" = "$2" ]; }
sha()  { shasum -a 256 "$1" | awk '{print $1}'; }

has_app()    { sh_ pm list packages --user 0 "$1" | grep -qx "package:$1"; }
is_off()     { sh_ pm list packages --user 0 -d "$1" | grep -qx "package:$1"; }
home_app()   { sh_ cmd package resolve-activity --brief --user 0 -a android.intent.action.MAIN -c android.intent.category.HOME | tail -1; }
secure()     { local v; v="$(sh_ settings --user 0 get secure "$1")"; [ "$v" = null ] && v=""; echo "$v"; }
online()     { sh_ ping -c 1 -W 5 lrclib.net | grep -q ' 0% packet loss'; }
free_mb()    { echo $(( $(sh_ df -k /data | awk 'NR==2{print $4+0}') / 1024 )); }
zone_ok()    { [ "$(sh_ date +%z)" = "$(date +%z)" ]; }
key_gone()   { sh_ "[ -e $KEYFILE ] && echo present || echo gone" | grep -qx gone; }
read_name()  { local v; v="$(sh_ settings --user 0 get global $NAME_KEY)"; [ "$v" = null ] && v=""; printf %s "$v"; }
# Same rules as SpeakerName.java: letters, digits, spaces and '’._&()+-, at most 40 bytes.
name_ok()    { printf %s "$1" | perl -e 'use Encode; local $/; my $b=<STDIN>; exit 1 if length($b)>40; my $t=eval{decode("UTF-8",$b,1)}; exit(defined $t && $t =~ /\A[\p{L}\p{M}\p{N} \x27\x{2019}._&()+-]+\z/ && $t =~ /\A\S/ && $t =~ /\S\z/ ? 0 : 1)'; }
nav_button() {   # the floating Home/Back buttons only show outside the home screen, so open Settings before looking
  local r; sh_ am start -a android.settings.SETTINGS >/dev/null; sleep 3
  sh_ dumpsys window windows | grep -q 'Window{.*Minimal View Navigation}'; r=$?
  sh_ input keyevent KEYCODE_HOME; sleep 1; return $r
}
app_log()    { sh_ logcat -d -s LoaSpotify:I; }

# ---------- Find the speaker ----------
# Prints "serial state" for speakers on USB (skips emulators and Wi-Fi connections).
adb_usb() { "$ADB" devices 2>/dev/null | tr -d '\r' | awk 'NR>1 && NF>=2 && $1 !~ /^emulator-/ && $1 !~ /:/ {print $1, $2}'; }
fb_usb()  { "$FB" devices 2>/dev/null | tr -d '\r' | awk 'NF>=2 && $2=="fastboot" {print $1}'; }

STATE=""   # adb | unauthorized | fastboot | none
find_speaker() {
  local a f n
  a="$(adb_usb)"; f="$(fb_usb)"
  n=$(printf '%s\n%s\n' "$a" "$f" | grep -c .)
  [ "$n" -le 1 ] || die "$n Android devices are connected. Unplug everything except the new speaker."
  if [ -n "$f" ]; then S="$f"; STATE=fastboot
  elif [ -n "$a" ]; then
    S="${a%% *}"
    case "${a#* }" in device) STATE=adb;; unauthorized) STATE=unauthorized;; *) STATE=none;; esac
  else S=""; STATE=none; fi
  [ -z "$S" ] || ! printf '%s\n' "$PROTECTED" | grep -qxF "$S" || die "this speaker is already in use ($S, listed in protected-speakers.txt), not a new one."
}

restart_adb() {   # makes adb load the key of the recovery kit
  "$ADB" kill-server >/dev/null 2>&1; "$ADB" start-server >/dev/null 2>&1; sleep 3
}

wait_android() {   # waits for the speaker to finish booting: $1 = serial, about 6 minutes at most
  local i st
  for i in $(seq 1 72); do
    st="$(adb_usb | awk -v s="$1" '$1==s{print $2}')"
    if [ "$st" = device ] && [ "$(sh_ getprop sys.boot_completed)" = 1 ]; then return 0; fi
    [ "$i" = 24 ] && restart_adb
    sleep 5
  done
  return 1
}

# ---------- Checks on the Mac ----------
[ -x "$ADB" ] && [ -x "$FB" ] || die "adb or fastboot not found."
for f in MinimalView.apk SpotifySpeaker.apk; do [ -f "$f" ] || die "missing file $f"; done
# The recovery kit (KIT) is optional: only needed when the speaker blocks adb or has no keyboard.
[ ! -f "$GB_APK" ] || [ "$(sha "$GB_APK")" = "$GB_SHA" ] || die "Gboard.apk in the kit is damaged."
[ ! -f "$KEY" ] || export ADB_VENDOR_KEYS="$KEY"

echo "Looking for the speaker..."
restart_adb; find_speaker

if [ -n "$CHECK" ]; then
  case "$STATE" in
    none)         echo "No speaker found. Check the USB cable, or the demo may block adb (the bootloader will be needed).";;
    unauthorized) echo "Speaker $S: adb is on, but this Mac is not authorized yet.";;
    fastboot)     echo "Speaker $S: in the bootloader."; "$FB" -s "$S" getvar product 2>&1 | head -1; "$FB" -s "$S" getvar partition-size:userdata 2>&1 | head -1; "$FB" -s "$S" oem device-info 2>&1 | grep -i unlocked;;
    adb)          echo "Speaker $S: adb works."
      echo "   Firmware matches:   $([ "$(sh_ getprop ro.build.fingerprint)" = "$FINGER" ] && echo yes || echo NO)"
      echo "   Home screen:        $(home_app)"
      echo "   Demo still there:   $(has_app $DEMO && echo yes || echo no)"
      echo "   Minimal View:       $(has_app $L && echo installed || echo "not installed")"
      echo "   Spotify Speaker:    $(has_app $P && echo installed || echo "not installed")"
      N0="$(read_name)"; echo "   Speaker name:       ${N0:-not set (default $DEFAULT_NAME)}"
      echo "   Network:            $(online && echo OK || echo none)"
      echo "   Free space:         $(free_mb) MB";;
  esac
  echo; echo "Check only, nothing was changed."; exit 0
fi

# ---------- 1. Get adb access ----------
if [ "$STATE" != adb ]; then
  step "1/8 Get access to the speaker"
  if [ "$STATE" = unauthorized ]; then
    echo "The speaker has not accepted this Mac yet. If it shows \"Allow USB debugging\", choose Always allow, then OK."
    printf "Press Enter when done (or if there is no such box): "; read -r _
    find_speaker
  fi
fi

if [ "$STATE" != adb ]; then
  [ -f "$IMG" ] && [ -f "$KEY" ] || die "the speaker does not allow adb, and there is no recovery kit (data image and adb key) in $KIT. See the README. Nothing was changed."
  if [ "$STATE" != fastboot ]; then
    echo
    echo "Put the speaker in the bootloader:"
    echo "   1. Unplug its power, but keep the USB cable in the Mac."
    echo "   2. Hold VOLUME DOWN and plug the power back in."
    echo "   3. Release the button when the bootloader text appears."
    echo "Waiting (5 minutes at most)..."
    for i in $(seq 1 100); do find_speaker; [ "$STATE" = fastboot ] && break; sleep 3; done
    [ "$STATE" = fastboot ] || die "no speaker in the bootloader. Try another cable or USB port, then run this again."
  fi
  LOG="new-speaker-$S.txt"; say "$(date) - speaker $S in the bootloader"

  getvar() { "$FB" -s "$S" getvar "$1" 2>&1 | tr -d '\r\t ' | sed -n "s/^$1://p" | head -1; }
  PROD="$(getvar product)"; KIND="$(getvar partition-type:userdata)"; SIZE="$(getvar partition-size:userdata)"
  say "   product=$PROD, userdata=$KIND, size=$SIZE"
  [ "$PROD" = msm8x53 ] || die "the bootloader reports '$PROD', not a JBL Link View. Nothing was written."
  [ "$KIND" = ext4 ] || die "unexpected data partition type ('$KIND'). Nothing was written."
  case "$SIZE" in 0x*) ;; *) SIZE="0x$SIZE";; esac
  [[ "$SIZE" =~ ^0x[0-9a-fA-F]+$ ]] && [ "$((SIZE))" -eq "$IMG_SIZE" ] || die "the data partition size differs from the reference speaker. Nothing was written."
  say "   Checking the image file..."
  [ "$(sha "$IMG")" = "$IMG_SHA" ] || die "myimage.img is damaged. Nothing was written."
  say "   Image file: OK"

  echo
  echo "This OVERWRITES all data on speaker $S (apps, accounts, Wi-Fi). It CANNOT be undone."
  echo "The speaker's own operating system is not changed."
  ask "Type ERASE and press Enter to agree, anything else to stop:" erase || die "you did not agree. Nothing was written. Unplug and replug the power to use the speaker as before."
  echo "Flashing, this takes a few minutes. DO NOT unplug the cable or the power..."
  OUT="$("$FB" -s "$S" flash userdata "$IMG" 2>&1)"; RC=$?
  echo "$OUT" >> "$LOG"; echo "$OUT" | tail -3
  if [ $RC -ne 0 ]; then
    if echo "$OUT" | grep -qiE 'not allowed|lock'; then
      die "this speaker refuses the image because its bootloader is locked. This script does not unlock it. Unplug and replug the power to use the speaker as before, and see the original error in the log."
    fi
    die "flashing failed partway. Keep the speaker in the bootloader, change the cable or USB port, then run this again."
  fi
  "$FB" -s "$S" reboot >/dev/null 2>&1
  say "   Flashed. The speaker is restarting; the first start can take a few minutes..."
  sleep 15
  wait_android "$S" || die "the speaker has not reached Android. Wait for its screen, then run this again."
  find_speaker; [ "$STATE" = adb ] || die "could not reconnect to the speaker. Replug the cable, then run this again."
fi

# ---------- 2. Make sure this is the right model ----------
LOG="new-speaker-$S.txt"
step "2/8 Check speaker $S - $(date)"
wait_android "$S" || die "the speaker has not finished starting."
[ "$(sh_ getprop ro.product.device)" = JBL_Link_View ] || die "this device is not a JBL Link View. Nothing was changed."
[ "$(sh_ getprop ro.build.fingerprint)" = "$FINGER" ] || die "the firmware differs from the reference speaker: $(sh_ getprop ro.build.fingerprint). Nothing was changed."
[ "$(sh_ am get-current-user)" = 0 ] || die "the speaker is not on its main user. Nothing was changed."
FREE="$(free_mb)"; say "   JBL Link View, matching firmware, $FREE MB free"
[ "$FREE" -ge 350 ] || has_app $P || die "at least 350 MB of free space is needed. Nothing was changed."
echo
echo "This will install Minimal View, Spotify Speaker and the Gboard keyboard, remove the demo, and turn off Google Play Services."
ask "Type yes and press Enter to continue:" yes || die "you did not agree. Nothing was installed."

NAME="$(read_name)"; name_ok "$NAME" || NAME="$DEFAULT_NAME"
echo
echo "Name this speaker. Phones show the name in Spotify and AirPlay, so give each speaker at home a different one."
while :; do
  printf 'Speaker name (just press Enter for "%s"): ' "$NAME"; read -r N1 || N1=""
  N1="$(printf %s "$N1" | sed 's/^[[:space:]]*//; s/[[:space:]]*$//')"
  [ -n "$N1" ] || break
  name_ok "$N1" && { NAME="$N1"; break; }
  echo "   Use only letters, digits, spaces and ' . _ & ( ) + -, up to about 40 characters (accented letters count as more). Try again."
done
# The name may contain ', so quote it for the speaker's shell.
Q="$(printf %s "$NAME" | sed "s/'/'\\\\''/g")"
sh_ "settings --user 0 put global $NAME_KEY '$Q'"
[ "$(read_name)" = "$NAME" ] || die "could not save the speaker name."
say "   Speaker name: $NAME"

install_app() {   # $1 = file, $2 = display name
  local out; out="$("$ADB" -s "$S" install -r "$1" </dev/null 2>&1 | tr -d '\r')"; echo "$out" >> "$LOG"
  echo "$out" | grep -q '^Success' || { echo "$out" | tail -3; return 1; }
  say "   Installed $2"
}

# ---------- 3. Home screen first, then remove the demo ----------
step "3/8 Home screen"
ACC="$(secure enabled_accessibility_services)"; LIS="$(secure enabled_notification_listeners)"
KEEP=""; IFS=':' read -ra LIST <<< "$ACC"
for x in "${LIST[@]}"; do case "$x" in ""|"$NAV"|local.linkview.launcher/*) ;; *) KEEP="$KEEP$x:";; esac; done
# Turn the accessibility service off BEFORE installing, or the Back button can hang until the next restart.
[ -z "$ACC" ] || { sh_ settings --user 0 put secure enabled_accessibility_services "'${KEEP%:}'"; sleep 2; }
install_app MinimalView.apk "Minimal View" || { sh_ settings --user 0 put secure enabled_accessibility_services "'$ACC'"; die "could not install Minimal View."; }
sh_ appops set $L WRITE_SETTINGS allow; sh_ appops set $L SYSTEM_ALERT_WINDOW allow
case ":$LIS:" in *":$MEDIA:"*) ;; *) sh_ settings --user 0 put secure enabled_notification_listeners "'${LIS:+$LIS:}$MEDIA'";; esac
sh_ settings --user 0 put secure enabled_accessibility_services "'$KEEP$NAV'"
sh_ settings --user 0 put secure accessibility_enabled 1
sh_ dumpsys deviceidle whitelist +$L >/dev/null

STOCK_WAS_OFF=""; is_off $STOCK && STOCK_WAS_OFF=1
sh_ pm disable-user --user 0 $STOCK >/dev/null
sh_ cmd package set-home-activity --user 0 $L/.MainActivity >/dev/null
has_app $DEMO && sh_ am force-stop --user 0 $DEMO
sh_ input keyevent KEYCODE_HOME; sleep 5
if [ "$(home_app)" != "$L/.MainActivity" ] || ! sh_ dumpsys window windows | grep mCurrentFocus | grep -q "$L/"; then
  [ -n "$STOCK_WAS_OFF" ] || sh_ pm enable --user 0 $STOCK >/dev/null
  die "Minimal View did not become the home screen, so the demo was left in place."
fi
say "   Minimal View is now the home screen"
if has_app $DEMO; then
  sh_ pm uninstall --user 0 $DEMO >> "$LOG"
  has_app $DEMO && die "could not remove the demo."
  say "   Removed the demo (the original stays in the system partition)"
fi
# Hide Assistant's overlay and sounds. Do NOT disable the package: the volume buttons need it.
sh_ appops set $CORE SYSTEM_ALERT_WINDOW ignore; sh_ appops set $CORE PLAY_AUDIO ignore

# ---------- 4. Keyboard ----------
step "4/8 Keyboard"
if has_app $GB; then say "   Gboard is already there"
elif [ ! -f "$GB_APK" ]; then say "   No Gboard.apk in $KIT, skipping. You may not be able to type a Wi-Fi password on the speaker."
else install_app "$GB_APK" Gboard || die "could not install Gboard."; fi
sh_ ime enable $IME >/dev/null; sh_ ime set $IME >/dev/null

# ---------- 5. Wi-Fi and time ----------
step "5/8 Wi-Fi and time"
if ! online; then
  sh_ am start -a android.settings.WIFI_SETTINGS >/dev/null
  echo "   >>> On the speaker, choose your Wi-Fi and type the password. Use the same Wi-Fi as your phone."
  echo "   Waiting for the network (10 minutes at most)..."
  for i in $(seq 1 120); do online && break; sleep 5; done
  online || die "the speaker has no network. Connect it to Wi-Fi, then run this again."
fi
say "   Network: OK"
sh_ settings --user 0 put global auto_time 1
zone_ok || sh_ service call alarm 3 s16 "$ZONE" >/dev/null
if ! zone_ok; then
  sh_ am start -a android.settings.DATE_SETTINGS >/dev/null
  echo "   >>> On the speaker: turn off Automatic time zone, then pick the Mac's time zone ($ZONE, $(date +%z))."
  printf "   Press Enter when done: "; read -r _
fi
DIFF=""
for i in $(seq 1 12); do
  G="$(sh_ date +%s)"; [[ "$G" =~ ^[0-9]+$ ]] || G=0
  DIFF=$(( G - $(date +%s) )); DIFF=${DIFF#-}; [ "$DIFF" -lt 300 ] && break; sleep 5
done
say "   Time zone: $(sh_ getprop persist.sys.timezone), $DIFF seconds off the Mac"
[ "$DIFF" -lt 300 ] || die "the speaker's clock is wrong, so Spotify cannot be downloaded. Set the time in the speaker's Settings, then run this again."

# ---------- 6. Spotify Speaker ----------
step "6/8 Spotify Speaker"
install_app SpotifySpeaker.apk "Spotify Speaker" || die "could not install Spotify Speaker."
sh_ dumpsys deviceidle whitelist +$P >/dev/null
sh_ appops set $P SYSTEM_ALERT_WINDOW allow
sh_ settings put system screen_off_timeout 2147483647
sh_ appops write-settings >/dev/null
sh_ am force-stop $P; sh_ logcat -c
sh_ am start -n $P/.MainActivity >/dev/null; sleep 4
echo
echo "   Paste your Soloist API key and press Enter (nothing will show, that is normal)."
echo "   If you already entered the key on this speaker, just press Enter."
printf "   Key: "; read -rs K; echo
K="$(printf %s "$K" | tr -d '[:space:]')"
if [ -n "$K" ]; then
  # Goes through the USB pipe: never part of a command, a log or a file on the Mac. The app deletes it after loading.
  KEY_SENT=1
  printf '%s\n' "$K" | "$ADB" -s "$S" shell "mkdir -p ${KEYFILE%/*}; cat > $KEYFILE"
  say "   Key sent (not saved on the Mac)"
fi
unset K
echo "   The speaker is downloading Soloist from Spotify and starting it (5 minutes at most)..."
OK=""
for i in $(seq 1 60); do
  sleep 5; D="$(app_log)"
  echo "$D" | grep -qE 'Invalid API key|rejected the API key' && die "the key is not valid. Run this again and paste the key again."
  # With a new key, it only counts as ready once the app has loaded it (the temporary file is gone).
  echo "$D" | grep -q 'Ready\. On your phone' && { [ -z "$KEY_SENT" ] || key_gone; } && { OK=1; break; }
done
if [ -z "$OK" ]; then
  app_log | tail -40 >> "$LOG"
  die "Spotify Speaker is not ready (no key entered, or a slow network). Run this again to retry."
fi
# The app should have deleted the temporary key file; remove it if anything is left.
remove_temp_key
say "   Spotify Speaker: ready"

# ---------- 7. Google Play Services ----------
step "7/8 Turn off Google Play Services"
if ! has_app $GMS || is_off $GMS; then say "   Already off"
else
  sh_ logcat -b crash -c
  sh_ pm disable-user --user 0 $GMS >/dev/null; sleep 2
  if is_off $GMS; then
    sh_ am force-stop $GMS; echo "   Watching for 90 seconds in case other apps crash..."; sleep 90
    N="$(sh_ logcat -d -b crash -v brief | grep -cE 'FATAL EXCEPTION|Fatal signal')"
    if [ "${N:-0}" -gt 2 ]; then sh_ pm enable $GMS >/dev/null; say "   System apps crashed ($N times), so it was TURNED BACK ON"
    else say "   Turned off, clearing data: $(sh_ pm clear $GMS)"; fi
  else say "   Android does not allow it, skipping"; fi
fi

# ---------- 8. Restart and check ----------
step "8/8 Restart and check"
if ask "Type yes and press Enter to restart the speaker (recommended, to make sure everything starts by itself):" yes; then
  "$ADB" -s "$S" reboot </dev/null; echo "   Restarting..."; sleep 20
  wait_android "$S" || die "the speaker has not come back. Wait for its screen, then run this with --check."
  for i in $(seq 1 36); do app_log | grep -q 'Ready\. On your phone' && break; sleep 5; done
  sleep 10
else say "   Restart skipped: starting by itself after power-on was NOT checked"; fi

FAILED=0
check() { local label="$1"; shift; if "$@" >/dev/null 2>&1; then say "   OK      $label"; else say "   FAILED  $label"; FAILED=$((FAILED+1)); fi; }
c_home()     { [ "$(home_app)" = "$L/.MainActivity" ]; }
c_demo()     { ! has_app $DEMO; }
c_back()     { sh_ dumpsys accessibility | grep -E 'Service\[|services:' | grep -q 'Minimal View'; }
c_listen()   { secure enabled_notification_listeners | grep -q "$MEDIA"; }
c_keyboard() { [ "$(secure default_input_method)" = "$IME" ]; }
c_spotify()  { local d; d="$(app_log)"; echo "$d" | grep -q 'Ready\. On your phone' && ! echo "$d" | grep -q 'login failed'; }
c_name()     { app_log | grep -qF "device_name=$NAME device_id" && app_log | grep 'AirPlay ready' | grep -qF "@$NAME"; }
c_airplay()  { app_log | grep -q 'AirPlay ready'; }
c_dim()      { sh_ dumpsys window windows | grep -q 'Speaker Touch Watch'; }
c_autotime() { [ "$(sh_ settings --user 0 get global auto_time)" = 1 ]; }
c_awake()    { [ "$(sh_ settings get system screen_off_timeout)" = 2147483647 ]; }
c_volume()   { has_app $CORE && ! is_off $CORE; }
check "Minimal View is the home screen" c_home
check "Demo removed" c_demo
check "Floating Home button" nav_button
check "Back button" c_back
check "Reading the current track" c_listen
if has_app $GB; then check "Gboard keyboard" c_keyboard; else say "   SKIPPED Gboard keyboard (not installed)"; fi
check "Spotify ready" c_spotify
check "AirPlay announced" c_airplay
check "Name in Spotify and AirPlay: $NAME" c_name
check "Automatic screen dimming" c_dim
check "Speaker never really sleeps" c_awake
check "Same time zone as the Mac" zone_ok
check "Automatic time (needed after every power loss)" c_autotime
check "Lyrics server reachable" online
check "Volume button package still on" c_volume
check "No temporary key file left" key_gone
say "   Google Play Services: $(is_off $GMS && echo off || echo on)"
say "   Free space: $(free_mb) MB"
[ "$(sh_ getprop persist.adb.tcp.port)" = 5555 ] || [ "$(sh_ getprop service.adb.tcp.port)" = 5555 ] && say "   NOTE: adb over Wi-Fi (port 5555) is open on this speaker. Only use it on a network you trust."
"$ADB" -s "$S" exec-out screencap -p > "new-speaker-$S.png" </dev/null
app_log | tail -80 >> "$LOG"
echo
if [ $FAILED -eq 0 ]; then say "DONE. The new speaker is ready."
else say "INCOMPLETE: $FAILED checks failed above."; fi
echo "Now try it: play a track from Spotify, one from AirPlay, and press the volume buttons on the speaker."
echo "Log (contains your Spotify account name, do not post it publicly): new-speaker-$S.txt - Screenshot: new-speaker-$S.png"
[ $FAILED -eq 0 ]
