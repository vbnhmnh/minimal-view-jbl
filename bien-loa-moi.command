#!/bin/bash
# Biến một loa JBL Link View còn chạy phần mềm demo thành loa Minimal View + Spotify Speaker.
#   bash bien-loa-moi.command               làm từ đầu tới cuối (chạy lại được nếu bị ngắt giữa chừng)
#   bash bien-loa-moi.command --kiem-tra    chỉ xem loa đang ở bước nào, không thay đổi gì
# Không mở khoá bootloader, không root. Chỉ nạp phân vùng dữ liệu, và chỉ sau khi gõ xác nhận.
cd "$(dirname "$0")" || exit 1

# Loa đang dùng thì ghi serial vào loa-chinh.txt (mỗi dòng một serial): script này sẽ không bao giờ đụng vào.
LOA_CHINH="$(cat loa-chinh.txt 2>/dev/null)"
KIT="${KIT:-$HOME/Downloads/JBL-Link-View-1.10}"
TOOLS=../work/toolchain/android-sdk/platform-tools
ADB="${ADB:-$TOOLS/adb}"; [ -x "$ADB" ] || ADB="$(command -v adb)"
FB="${FB:-$TOOLS/fastboot}"; [ -x "$FB" ] || FB="$(command -v fastboot)"
KEY="$KIT/adb/.android/adbkey"
IMG="$KIT/JBL/phuc-hoi-fastboot/myimage.img"
IMG_SIZE=1129041920
IMG_SHA="${IMG_SHA:-ea9b4ff4414afe6faba3c80fbc5c2737782098a736f179178ce29b457eeacccf}"
GB_APK="$KIT/JBL/apks/Gboard.apk"
GB_SHA="${GB_SHA:-76eccba5c43ad50d6ba5e0cebedf5ee146043ff1b8738e808351aa4e0f305ef9}"
FINGER='Things/iot_msm8x53_som/msm8x53_som:7.0/NIJ1.180321.013/4749625:user/test-keys'
TZ_LOA="$(readlink /etc/localtime | sed 's|.*/zoneinfo/||')"; [ -n "$TZ_LOA" ] || TZ_LOA=Asia/Ho_Chi_Minh   # theo múi giờ của Mac

L=local.minimalview.launcher; P=local.loaspotify
NAV=$L/$L.MinimalAccessibilityService; MEDIA=$L/$L.PlayerNotificationListener
STOCK=com.android.iotlauncher; DEMO=com.google.smartdisplay; GMS=com.google.android.gms
CORE=com.google.assistant.core; GB=com.google.android.inputmethod.latin
IME=$GB/com.android.inputmethod.latin.LatinIME
TEN_KEY=local_speaker_name; TEN_GOC="JBL Link View"   # khớp SpeakerName.java trong hai app
KEYFILE=/sdcard/Android/data/$P/files/api-key

S=""; LOG=/dev/null; CHECK=""; KEY_SENT=""
case "$1" in --kiem-tra) CHECK=1;; "") ;; *) echo "Không hiểu tham số: $1"; exit 1;; esac

say()  { echo "$*"; echo "$*" >> "$LOG"; }
buoc() { say ""; say "== $*"; }
xoa_khoa_tam() { [ -n "$KEY_SENT" ] && "$ADB" -s "$S" shell "rm -f $KEYFILE" </dev/null >/dev/null 2>&1; KEY_SENT=""; }
die()  { xoa_khoa_tam; say ""; say "DỪNG: $1"; [ "$LOG" = /dev/null ] || echo "Nhật ký: $LOG"; exit 1; }
trap 'echo; die "đã bấm Ctrl+C. Chạy lại script để làm tiếp."' INT
sh_()  { "$ADB" -s "$S" shell "$@" </dev/null 2>&1 | tr -d '\r'; }
# Gõ có dấu hay không, hoa hay thường đều được: hoi "câu hỏi" co|xoa
hoi()  { local a; printf '%s ' "$1"; read -r a || a=""
  case "$2:$a" in co:co|co:CO|co:Co|co:có|co:Có|co:CÓ|xoa:xoa|xoa:XOA|xoa:Xoa|xoa:xóa|xoa:XÓA|xoa:Xóa|xoa:xoá|xoa:XOÁ|xoa:Xoá) return 0;; esac; return 1; }
sha()  { shasum -a 256 "$1" | awk '{print $1}'; }

co_app()  { sh_ pm list packages --user 0 "$1" | grep -qx "package:$1"; }
da_tat()  { sh_ pm list packages --user 0 -d "$1" | grep -qx "package:$1"; }
nha()     { sh_ cmd package resolve-activity --brief --user 0 -a android.intent.action.MAIN -c android.intent.category.HOME | tail -1; }
secure()  { local v; v="$(sh_ settings --user 0 get secure "$1")"; [ "$v" = null ] && v=""; echo "$v"; }
co_mang() { sh_ ping -c 1 -W 5 lrclib.net | grep -q ' 0% packet loss'; }
trong()   { echo $(( $(sh_ df -k /data | awk 'NR==2{print $4+0}') / 1024 )); }
gio_dung() { [ "$(sh_ date +%z)" = "$(date +%z)" ]; }
het_khoa() { sh_ "[ -e $KEYFILE ] && echo con || echo het" | grep -qx het; }
doc_ten() { local v; v="$(sh_ settings --user 0 get global $TEN_KEY)"; [ "$v" = null ] && v=""; printf %s "$v"; }
# Cùng luật với SpeakerName.java: chữ, số, dấu cách và '’._&()+-, tối đa 40 byte.
ten_ok()  { printf %s "$1" | perl -e 'use Encode; local $/; my $b=<STDIN>; exit 1 if length($b)>40; my $t=eval{decode("UTF-8",$b,1)}; exit(defined $t && $t =~ /\A[\p{L}\p{M}\p{N} \x27\x{2019}._&()+-]+\z/ && $t =~ /\A\S/ && $t =~ /\S\z/ ? 0 : 1)'; }
nut()     {   # nút Home/Back nổi chỉ hiện khi ra khỏi màn hình chính, nên phải mở Settings rồi mới nhìn
  local r; sh_ am start -a android.settings.SETTINGS >/dev/null; sleep 3
  sh_ dumpsys window windows | grep -q 'Window{.*Minimal View Navigation}'; r=$?
  sh_ input keyevent KEYCODE_HOME; sleep 1; return $r
}
log_app() { sh_ logcat -d -s LoaSpotify:I; }

# ---------- Tìm loa ----------
# In ra "serial trạng-thái" của các loa cắm USB (bỏ qua máy ảo và kết nối qua Wi-Fi).
adb_usb() { "$ADB" devices 2>/dev/null | tr -d '\r' | awk 'NR>1 && NF>=2 && $1 !~ /^emulator-/ && $1 !~ /:/ {print $1, $2}'; }
fb_usb()  { "$FB" devices 2>/dev/null | tr -d '\r' | awk 'NF>=2 && $2=="fastboot" {print $1}'; }

STATE=""   # adb | khoa (chưa được cấp quyền) | fastboot | trong
tim_loa() {
  local a f n
  a="$(adb_usb)"; f="$(fb_usb)"
  n=$(printf '%s\n%s\n' "$a" "$f" | grep -c .)
  [ "$n" -le 1 ] || die "đang cắm $n thiết bị Android. Rút hết, chỉ để lại chiếc loa mới."
  if [ -n "$f" ]; then S="$f"; STATE=fastboot
  elif [ -n "$a" ]; then
    S="${a%% *}"
    case "${a#* }" in device) STATE=adb;; unauthorized) STATE=khoa;; *) STATE=trong;; esac
  else S=""; STATE=trong; fi
  [ -z "$S" ] || ! printf '%s\n' "$LOA_CHINH" | grep -qxF "$S" || die "đây là loa đang dùng ($S, có trong loa-chinh.txt), không phải loa mới."
}

mo_adb() {   # nạp đúng khoá của bộ cài vào adb
  "$ADB" kill-server >/dev/null 2>&1; "$ADB" start-server >/dev/null 2>&1; sleep 3
}

cho_android() {   # chờ loa khởi động xong: $1 = serial, tối đa khoảng 6 phút
  local i st
  for i in $(seq 1 72); do
    st="$(adb_usb | awk -v s="$1" '$1==s{print $2}')"
    if [ "$st" = device ] && [ "$(sh_ getprop sys.boot_completed)" = 1 ]; then return 0; fi
    [ "$i" = 24 ] && mo_adb
    sleep 5
  done
  return 1
}

# ---------- Kiểm tra trên Mac ----------
[ -x "$ADB" ] && [ -x "$FB" ] || die "không tìm thấy adb hoặc fastboot."
for f in MinimalView.apk LoaSpotify.apk; do [ -f "$f" ] || die "thiếu file $f"; done
# Bộ cài gốc (KIT) không bắt buộc: chỉ cần khi loa chặn adb hoặc chưa có bàn phím.
[ ! -f "$GB_APK" ] || [ "$(sha "$GB_APK")" = "$GB_SHA" ] || die "file Gboard.apk trong bộ cài bị hỏng."
[ ! -f "$KEY" ] || export ADB_VENDOR_KEYS="$KEY"

echo "Đang tìm loa..."
mo_adb; tim_loa

if [ -n "$CHECK" ]; then
  case "$STATE" in
    trong)    echo "Chưa thấy loa. Kiểm tra cáp USB, hoặc loa demo chưa mở adb (sẽ cần vào bootloader).";;
    khoa)     echo "Loa $S: có adb nhưng chưa cấp quyền cho Mac này.";;
    fastboot) echo "Loa $S: đang ở bootloader."; "$FB" -s "$S" getvar product 2>&1 | head -1; "$FB" -s "$S" getvar partition-size:userdata 2>&1 | head -1; "$FB" -s "$S" oem device-info 2>&1 | grep -i unlocked;;
    adb)      echo "Loa $S: vào được adb."
      echo "   Firmware khớp:      $([ "$(sh_ getprop ro.build.fingerprint)" = "$FINGER" ] && echo có || echo KHÔNG)"
      echo "   Màn hình chính:     $(nha)"
      echo "   Còn phần mềm demo:  $(co_app $DEMO && echo có || echo không)"
      echo "   Minimal View:       $(co_app $L && echo "đã cài" || echo "chưa cài")"
      echo "   Spotify Speaker:    $(co_app $P && echo "đã cài" || echo "chưa cài")"
      T0="$(doc_ten)"; echo "   Tên loa:            ${T0:-chưa đặt (mặc định $TEN_GOC)}"
      echo "   Mạng:               $(co_mang && echo OK || echo "chưa có")"
      echo "   Trống:              $(trong) MB";;
  esac
  echo; echo "Chỉ kiểm tra, chưa thay đổi gì."; exit 0
fi

# ---------- 1. Mở đường vào adb ----------
if [ "$STATE" != adb ]; then
  buoc "1/8 Mở đường vào loa"
  if [ "$STATE" = khoa ]; then
    echo "Loa chưa cho Mac này kết nối. Nếu màn hình loa hiện hộp \"Allow USB debugging\", hãy chọn Always allow rồi OK."
    printf "Bấm Enter sau khi chọn (hoặc nếu không thấy hộp nào): "; read -r _
    tim_loa
  fi
fi

if [ "$STATE" != adb ]; then
  [ -f "$IMG" ] && [ -f "$KEY" ] || die "loa chưa cho kết nối adb, mà máy này không có bộ cài gốc (ảnh nạp và khoá adb) ở $KIT. Xem README. Chưa thay đổi gì."
  if [ "$STATE" != fastboot ]; then
    echo
    echo "Đưa loa vào bootloader:"
    echo "   1. Rút nguồn loa, vẫn cắm cáp USB vào Mac."
    echo "   2. Giữ nút GIẢM ÂM LƯỢNG rồi cắm nguồn lại."
    echo "   3. Thấy chữ bootloader trên màn hình thì thả nút."
    echo "Đang chờ (tối đa 5 phút)..."
    for i in $(seq 1 100); do tim_loa; [ "$STATE" = fastboot ] && break; sleep 3; done
    [ "$STATE" = fastboot ] || die "chưa thấy loa ở bootloader. Thử cáp hoặc cổng USB khác rồi chạy lại."
  fi
  LOG="loa-moi-$S.txt"; say "$(date) - loa $S ở bootloader"

  getvar() { "$FB" -s "$S" getvar "$1" 2>&1 | tr -d '\r\t ' | sed -n "s/^$1://p" | head -1; }
  PROD="$(getvar product)"; KIEU="$(getvar partition-type:userdata)"; CO="$(getvar partition-size:userdata)"
  say "   product=$PROD, userdata=$KIEU, dung lượng=$CO"
  [ "$PROD" = msm8x53 ] || die "bootloader báo '$PROD', không phải JBL Link View. Chưa ghi gì."
  [ "$KIEU" = ext4 ] || die "phân vùng dữ liệu có kiểu lạ ('$KIEU'). Chưa ghi gì."
  case "$CO" in 0x*) ;; *) CO="0x$CO";; esac
  [[ "$CO" =~ ^0x[0-9a-fA-F]+$ ]] && [ "$((CO))" -eq "$IMG_SIZE" ] || die "phân vùng dữ liệu khác kích thước với loa mẫu. Chưa ghi gì."
  say "   Đang kiểm tra file ảnh..."
  [ "$(sha "$IMG")" = "$IMG_SHA" ] || die "file ảnh myimage.img bị hỏng. Chưa ghi gì."
  say "   File ảnh: OK"

  echo
  echo "Bước này GHI ĐÈ toàn bộ dữ liệu trên loa $S (app, tài khoản, Wi-Fi). KHÔNG lấy lại được."
  echo "Hệ điều hành gốc của loa không bị thay đổi."
  hoi "Gõ XOA rồi Enter để đồng ý, gõ khác để dừng:" xoa || die "bạn chưa đồng ý. Chưa ghi gì. Rút nguồn rồi cắm lại để loa chạy như cũ."
  echo "Đang nạp, khoảng vài phút. ĐỪNG rút cáp hay nguồn..."
  OUT="$("$FB" -s "$S" flash userdata "$IMG" 2>&1)"; RC=$?
  echo "$OUT" >> "$LOG"; echo "$OUT" | tail -3
  if [ $RC -ne 0 ]; then
    if echo "$OUT" | grep -qiE 'not allowed|lock'; then
      die "loa này không cho nạp vì bootloader đang khoá. Script không tự mở khoá. Rút nguồn cắm lại để loa chạy như cũ, và xem lỗi gốc trong file nhật ký."
    fi
    die "nạp bị lỗi giữa chừng. Giữ loa ở bootloader, đổi cáp hoặc cổng USB rồi chạy lại script."
  fi
  "$FB" -s "$S" reboot >/dev/null 2>&1
  say "   Đã nạp xong. Loa đang khởi động lại, lần đầu có thể mất vài phút..."
  sleep 15
  cho_android "$S" || die "loa chưa vào được Android. Đợi loa lên màn hình rồi chạy lại script."
  tim_loa; [ "$STATE" = adb ] || die "chưa kết nối lại được với loa. Rút cắm cáp rồi chạy lại script."
fi

# ---------- 2. Kiểm tra đúng loại loa ----------
LOG="loa-moi-$S.txt"
buoc "2/8 Kiểm tra loa $S - $(date)"
cho_android "$S" || die "loa chưa khởi động xong."
[ "$(sh_ getprop ro.product.device)" = JBL_Link_View ] || die "thiết bị này không phải JBL Link View. Chưa thay đổi gì."
[ "$(sh_ getprop ro.build.fingerprint)" = "$FINGER" ] || die "firmware khác với loa mẫu: $(sh_ getprop ro.build.fingerprint). Chưa thay đổi gì."
[ "$(sh_ am get-current-user)" = 0 ] || die "loa không ở người dùng chính. Chưa thay đổi gì."
FREE="$(trong)"; say "   Đúng JBL Link View, đúng firmware, trống $FREE MB"
[ "$FREE" -ge 350 ] || co_app $P || die "cần ít nhất 350 MB trống. Chưa thay đổi gì."
echo
echo "Script sẽ: cài Minimal View, Spotify Speaker và bàn phím Gboard; gỡ phần mềm demo; tắt Google Play Services."
hoi "Gõ co rồi Enter để làm tiếp:" co || die "bạn chưa đồng ý. Chưa cài gì."

TEN="$(doc_ten)"; ten_ok "$TEN" || TEN="$TEN_GOC"
echo
echo "Đặt tên cho loa này. Tên sẽ hiện trong Spotify và AirPlay trên điện thoại, nhà có nhiều loa thì nên đặt khác nhau."
while :; do
  printf 'Tên loa (chỉ Enter để dùng "%s"): ' "$TEN"; read -r T1 || T1=""
  T1="$(printf %s "$T1" | sed 's/^[[:space:]]*//; s/[[:space:]]*$//')"
  [ -n "$T1" ] || break
  ten_ok "$T1" && { TEN="$T1"; break; }
  echo "   Tên chỉ gồm chữ, số, dấu cách và ' . _ & ( ) + -, dài khoảng 25-40 ký tự (chữ có dấu tính dài hơn). Thử lại nhé."
done
# Tên có thể chứa dấu ' nên phải bọc lại cho shell trên loa.
Q="$(printf %s "$TEN" | sed "s/'/'\\\\''/g")"
sh_ "settings --user 0 put global $TEN_KEY '$Q'"
[ "$(doc_ten)" = "$TEN" ] || die "không lưu được tên loa."
say "   Tên loa: $TEN"

cai() {   # $1 = file, $2 = tên hiển thị
  local out; out="$("$ADB" -s "$S" install -r "$1" </dev/null 2>&1 | tr -d '\r')"; echo "$out" >> "$LOG"
  echo "$out" | grep -q '^Success' || { echo "$out" | tail -3; return 1; }
  say "   Đã cài $2"
}

# ---------- 3. Màn hình chính, rồi mới gỡ demo ----------
buoc "3/8 Màn hình chính"
ACC="$(secure enabled_accessibility_services)"; LIS="$(secure enabled_notification_listeners)"
GIU=""; IFS=':' read -ra DS <<< "$ACC"
for x in "${DS[@]}"; do case "$x" in ""|"$NAV"|local.linkview.launcher/*) ;; *) GIU="$GIU$x:";; esac; done
# Tắt dịch vụ trợ năng TRƯỚC khi cài, nếu không nút Back có thể kẹt tới khi khởi động lại.
[ -z "$ACC" ] || { sh_ settings --user 0 put secure enabled_accessibility_services "'${GIU%:}'"; sleep 2; }
cai MinimalView.apk "Minimal View" || { sh_ settings --user 0 put secure enabled_accessibility_services "'$ACC'"; die "không cài được Minimal View."; }
sh_ appops set $L WRITE_SETTINGS allow; sh_ appops set $L SYSTEM_ALERT_WINDOW allow
case ":$LIS:" in *":$MEDIA:"*) ;; *) sh_ settings --user 0 put secure enabled_notification_listeners "'${LIS:+$LIS:}$MEDIA'";; esac
sh_ settings --user 0 put secure enabled_accessibility_services "'$GIU$NAV'"
sh_ settings --user 0 put secure accessibility_enabled 1
sh_ dumpsys deviceidle whitelist +$L >/dev/null

STOCK_CU=""; da_tat $STOCK && STOCK_CU=1
sh_ pm disable-user --user 0 $STOCK >/dev/null
sh_ cmd package set-home-activity --user 0 $L/.MainActivity >/dev/null
co_app $DEMO && sh_ am force-stop --user 0 $DEMO
sh_ input keyevent KEYCODE_HOME; sleep 5
if [ "$(nha)" != "$L/.MainActivity" ] || ! sh_ dumpsys window windows | grep mCurrentFocus | grep -q "$L/"; then
  [ -n "$STOCK_CU" ] || sh_ pm enable --user 0 $STOCK >/dev/null
  die "Minimal View chưa lên làm màn hình chính, nên phần mềm demo vẫn được giữ nguyên."
fi
say "   Minimal View đã là màn hình chính"
if co_app $DEMO; then
  sh_ pm uninstall --user 0 $DEMO >> "$LOG"
  co_app $DEMO && die "chưa gỡ được phần mềm demo."
  say "   Đã gỡ phần mềm demo (bản gốc vẫn nằm trong hệ thống)"
fi
# Ẩn bảng nổi và tiếng báo của Assistant. KHÔNG tắt gói này: nút âm lượng cần nó.
sh_ appops set $CORE SYSTEM_ALERT_WINDOW ignore; sh_ appops set $CORE PLAY_AUDIO ignore

# ---------- 4. Bàn phím ----------
buoc "4/8 Bàn phím"
if co_app $GB; then say "   Gboard đã có sẵn"
elif [ ! -f "$GB_APK" ]; then say "   Không có Gboard.apk ở $KIT, bỏ qua. Có thể không gõ được mật khẩu Wi-Fi trên loa."
else cai "$GB_APK" Gboard || die "không cài được Gboard."; fi
sh_ ime enable $IME >/dev/null; sh_ ime set $IME >/dev/null

# ---------- 5. Wi-Fi và giờ ----------
buoc "5/8 Wi-Fi và giờ"
if ! co_mang; then
  sh_ am start -a android.settings.WIFI_SETTINGS >/dev/null
  echo "   >>> Trên màn hình loa, chọn Wi-Fi và nhập mật khẩu. Nên dùng cùng Wi-Fi với điện thoại."
  echo "   Đang chờ loa có mạng (tối đa 10 phút)..."
  for i in $(seq 1 120); do co_mang && break; sleep 5; done
  co_mang || die "loa chưa có mạng. Nối Wi-Fi trên loa rồi chạy lại script."
fi
say "   Mạng: OK"
sh_ settings --user 0 put global auto_time 1
gio_dung || sh_ service call alarm 3 s16 "$TZ_LOA" >/dev/null
if ! gio_dung; then
  sh_ am start -a android.settings.DATE_SETTINGS >/dev/null
  echo "   >>> Trên màn hình loa: tắt Automatic time zone, rồi chọn múi giờ giống Mac ($TZ_LOA, $(date +%z))."
  printf "   Bấm Enter khi xong: "; read -r _
fi
LECH=""
for i in $(seq 1 12); do
  G="$(sh_ date +%s)"; [[ "$G" =~ ^[0-9]+$ ]] || G=0
  LECH=$(( G - $(date +%s) )); LECH=${LECH#-}; [ "$LECH" -lt 300 ] && break; sleep 5
done
say "   Múi giờ: $(sh_ getprop persist.sys.timezone), lệch với Mac $LECH giây"
[ "$LECH" -lt 300 ] || die "giờ trên loa đang sai nên sẽ không tải được Spotify. Chỉnh giờ trong Settings của loa rồi chạy lại."

# ---------- 6. Spotify Speaker ----------
buoc "6/8 Spotify Speaker"
cai LoaSpotify.apk "Spotify Speaker" || die "không cài được Spotify Speaker."
sh_ dumpsys deviceidle whitelist +$P >/dev/null
sh_ appops set $P SYSTEM_ALERT_WINDOW allow
sh_ settings put system screen_off_timeout 2147483647
sh_ appops write-settings >/dev/null
sh_ am force-stop $P; sh_ logcat -c
sh_ am start -n $P/.MainActivity >/dev/null; sleep 4
echo
echo "   Dán khoá Soloist API rồi Enter (chữ sẽ KHÔNG hiện ra, vậy là bình thường)."
echo "   Loa này đã nhập khoá ở lần chạy trước thì chỉ cần Enter."
printf "   Khoá: "; read -rs K; echo
K="$(printf %s "$K" | tr -d '[:space:]')"
if [ -n "$K" ]; then
  # Đi qua ống USB: không nằm trong lệnh, nhật ký hay file nào trên Mac. App nạp xong thì tự xoá.
  KEY_SENT=1
  printf '%s\n' "$K" | "$ADB" -s "$S" shell "mkdir -p ${KEYFILE%/*}; cat > $KEYFILE"
  say "   Đã gửi khoá (không lưu lại trên Mac)"
fi
unset K
echo "   Loa đang tải Soloist từ Spotify và khởi động (tối đa 5 phút)..."
OK=""
for i in $(seq 1 60); do
  sleep 5; D="$(log_app)"
  echo "$D" | grep -qE 'Invalid API key|rejected the API key' && die "khoá không hợp lệ. Chạy lại script và dán lại khoá."
  # Có khoá mới thì phải chờ app nạp xong (file tạm biến mất) mới tính là sẵn sàng.
  echo "$D" | grep -q 'Ready\. On your phone' && { [ -z "$KEY_SENT" ] || het_khoa; } && { OK=1; break; }
done
if [ -z "$OK" ]; then
  log_app | tail -40 >> "$LOG"
  die "Spotify Speaker chưa sẵn sàng (có thể chưa nhập khoá, hoặc mạng chậm). Chạy lại script để thử tiếp."
fi
# App đã nạp khoá thì file tạm phải biến mất; còn sót thì xoá.
xoa_khoa_tam
say "   Spotify Speaker: sẵn sàng"

# ---------- 7. Google Play Services ----------
buoc "7/8 Tắt Google Play Services"
if ! co_app $GMS || da_tat $GMS; then say "   Đã tắt sẵn"
else
  sh_ logcat -b crash -c
  sh_ pm disable-user --user 0 $GMS >/dev/null; sleep 2
  if da_tat $GMS; then
    sh_ am force-stop $GMS; echo "   Theo dõi 90 giây xem có app nào lỗi theo không..."; sleep 90
    N="$(sh_ logcat -d -b crash -v brief | grep -cE 'FATAL EXCEPTION|Fatal signal')"
    if [ "${N:-0}" -gt 2 ]; then sh_ pm enable $GMS >/dev/null; say "   Có app hệ thống lỗi theo ($N lần) nên ĐÃ BẬT LẠI"
    else say "   Đã tắt, xoá dữ liệu: $(sh_ pm clear $GMS)"; fi
  else say "   Android không cho tắt, bỏ qua"; fi
fi

# ---------- 8. Khởi động lại và kiểm tra ----------
buoc "8/8 Khởi động lại và kiểm tra"
if hoi "Gõ co rồi Enter để khởi động lại loa (nên làm, để chắc mọi thứ tự chạy):" co; then
  "$ADB" -s "$S" reboot </dev/null; echo "   Đang khởi động lại..."; sleep 20
  cho_android "$S" || die "loa chưa lên lại. Đợi loa lên màn hình rồi chạy lại với --kiem-tra."
  for i in $(seq 1 36); do log_app | grep -q 'Ready\. On your phone' && break; sleep 5; done
  sleep 10
else say "   Bỏ qua khởi động lại: CHƯA kiểm tra được việc tự chạy khi bật loa"; fi

LOI=0
xem() { local ten="$1"; shift; if "$@" >/dev/null 2>&1; then say "   OK    $ten"; else say "   LỖI   $ten"; LOI=$((LOI+1)); fi; }
k_nha()   { [ "$(nha)" = "$L/.MainActivity" ]; }
k_demo()  { ! co_app $DEMO; }
k_back()  { sh_ dumpsys accessibility | grep -E 'Service\[|services:' | grep -q 'Minimal View'; }
k_nghe()  { secure enabled_notification_listeners | grep -q "$MEDIA"; }
k_phim()  { [ "$(secure default_input_method)" = "$IME" ]; }
k_spot()  { local d; d="$(log_app)"; echo "$d" | grep -q 'Ready\. On your phone' && ! echo "$d" | grep -q 'login failed'; }
k_ten()   { log_app | grep -qF "device_name=$TEN device_id" && log_app | grep 'AirPlay ready' | grep -qF "@$TEN"; }
k_air()   { log_app | grep -q 'AirPlay ready'; }
k_man()   { sh_ dumpsys window windows | grep -q 'Speaker Touch Watch'; }
k_tugio() { [ "$(sh_ settings --user 0 get global auto_time)" = 1 ]; }
k_ngu()   { [ "$(sh_ settings get system screen_off_timeout)" = 2147483647 ]; }
k_core()  { co_app $CORE && ! da_tat $CORE; }
xem "Màn hình chính là Minimal View" k_nha
xem "Đã gỡ phần mềm demo" k_demo
xem "Nút Home nổi" nut
xem "Nút Back" k_back
xem "Đọc bài đang phát" k_nghe
if co_app $GB; then xem "Bàn phím Gboard" k_phim; else say "   BỎ QUA Bàn phím Gboard (chưa cài)"; fi
xem "Spotify sẵn sàng" k_spot
xem "AirPlay đang hiện tên" k_air
xem "Tên loa trên Spotify và AirPlay: $TEN" k_ten
xem "Tự làm tối màn hình" k_man
xem "Loa không ngủ thật" k_ngu
xem "Múi giờ giống Mac" gio_dung
xem "Tự chỉnh giờ (cần sau mỗi lần mất nguồn)" k_tugio
xem "Mạng tới máy chủ lời" co_mang
xem "Gói điều khiển âm lượng còn bật" k_core
xem "Không còn file khoá tạm" het_khoa
say "   Google Play Services: $(da_tat $GMS && echo "đã tắt" || echo "đang bật")"
say "   Trống: $(trong) MB"
[ "$(sh_ getprop persist.adb.tcp.port)" = 5555 ] || [ "$(sh_ getprop service.adb.tcp.port)" = 5555 ] && say "   LƯU Ý: loa đang mở adb qua Wi-Fi (cổng 5555). Chỉ nên dùng loa trong Wi-Fi nhà."
"$ADB" -s "$S" exec-out screencap -p > "loa-moi-$S.png" </dev/null
log_app | tail -80 >> "$LOG"
echo
if [ $LOI -eq 0 ]; then say "XONG. Loa mới đã sẵn sàng."
else say "CHƯA TRỌN VẸN: $LOI mục lỗi ở trên."; fi
echo "Tự thử thêm: phát một bài từ Spotify, một bài từ AirPlay, và bấm nút âm lượng trên loa."
echo "Nhật ký (có tên tài khoản Spotify, đừng đăng công khai): loa-moi-$S.txt - Ảnh màn hình: loa-moi-$S.png"
[ $LOI -eq 0 ]
