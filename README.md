# Minimal View cho JBL Link View

Biến loa màn hình JBL Link View (Android Things 7) thành loa Spotify Connect và AirPlay, có lời bài hát chạy theo nhạc.

*Turns a JBL Link View smart display into a Spotify Connect + AirPlay speaker with synced lyrics. [English summary below](#english).*

![Màn hình đang phát nhạc, nội dung mẫu](docs/xem-truoc.png)

## Có gì

- **Minimal View** (`MinimalView.apk`): màn hình chính tối giản, bìa đĩa, lời bài hát từ [LRCLIB](https://lrclib.net), đồng hồ, bảng điều khiển.
- **Spotify Speaker** (`LoaSpotify.apk`): Spotify Connect qua Spotify Soloist, AirPlay 1 qua Shairport Sync, tự làm tối màn hình.
- **`bien-loa-moi.command`**: công cụ cài từ đầu tới cuối trên Mac.

## Tình trạng

- Minimal View 2.8 và Spotify Speaker 1.7 đã chạy ổn trên một loa thật.
- Bản 2.9 và 1.8 trong kho này chỉ thêm tên loa tùy chỉnh. Đã build và kiểm tra, **chưa chạy trên loa thật**.
- `bien-loa-moi.command` **mới thử bằng loa giả lập**. Hãy coi đây là bản thử nghiệm.

## Cần chuẩn bị

- Loa JBL Link View, firmware `NIJ1.180321.013`. Công cụ sẽ dừng nếu firmware khác.
- Mac, cáp USB dữ liệu, và Android platform-tools (`adb`, `fastboot`) có trong `PATH`.
- Tài khoản Spotify Premium và **khóa Soloist API của chính bạn**. Không gửi khóa này cho ai. Không có khóa thì công cụ dừng ở bước Spotify.
- Loa đã cho phép kết nối `adb`.

Nếu phần mềm demo trên loa chặn `adb`, công cụ cần một bộ cài gốc riêng gồm ảnh dữ liệu `myimage.img` và khóa `adbkey` đi kèm. Kho này **không có** và không phân phối các file đó. Bàn phím Gboard cũng vậy: thiếu nó thì có thể không gõ được mật khẩu Wi-Fi trên loa. Nếu bạn có bộ cài, chỉ đường dẫn bằng biến `KIT`:

```
$KIT/adb/.android/adbkey
$KIT/JBL/phuc-hoi-fastboot/myimage.img
$KIT/JBL/apks/Gboard.apk
```

## Cài

Xem loa đang ở bước nào, không thay đổi gì:

```bash
bash bien-loa-moi.command --kiem-tra
```

Cài:

```bash
bash bien-loa-moi.command
```

Công cụ gỡ phần mềm demo, cài hai app, tắt Google Play Services, hỏi tên loa, Wi-Fi và khóa Soloist, rồi tự kiểm tra. Khóa đi thẳng qua USB và không được lưu trên Mac.

### Rủi ro

- Nạp ảnh dữ liệu **xóa toàn bộ dữ liệu trên loa** và không hoàn tác được. Công cụ luôn hỏi trước.
- Loa có thể từ chối nạp khi bootloader còn khóa. Công cụ không tự mở khóa bootloader và không root.
- Trợ lý Google và phần mềm gốc trên màn hình sẽ không còn dùng được như trước.
- Ảnh dữ liệu trong bộ cài gốc có thể mở `adb` qua Wi-Fi (cổng 5555). Chỉ nên dùng loa trong mạng nhà.
- Bạn tự chịu trách nhiệm với thiết bị của mình.

## Tự build

Không cần Gradle. Cần JDK 17, Android build-tools 34 và `android.jar` của API 24.

```bash
keytool -genkeypair -keystore my.keystore -alias key -keyalg RSA -validity 10000
export BT=/duong-dan/build-tools/34.0.0 JAR=/duong-dan/platforms/android-24/android.jar KS="$PWD/my.keystore" KS_PASS=mat-khau
bash ma-nguon/minimal-view-source/build.sh
bash ma-nguon/loa-spotify-source/build.sh
```

APK bạn tự ký không cài đè được lên APK trong kho này, vì khác khóa ký. Phải gỡ bản cũ trước.

## Cách hoạt động

- Soloist là chương trình Linux nên chạy bằng bộ thư viện glibc đi kèm trong app. App tải Soloist thẳng từ Spotify, kho này không chứa nó.
- Tiếng đi từ Soloist qua một `libpulse` giả (`native/pulse_shim.c`) tới `AudioTrack` của Android.
- AirPlay dùng Shairport Sync với backend tiếng viết riêng. Chỉ có AirPlay 1, trễ khoảng 2 giây.
- Android 7 không nhận nhiều chứng chỉ mới, nên launcher dùng Conscrypt cho kết nối HTTPS.
- **Không tắt** `com.google.android.things.sparrow.oem` (bộ xử lý âm) và `com.google.assistant.core` (nút âm lượng).

## Giấy phép

Mã của dự án: MIT. Thành phần khác: xem [THIRD-PARTY.md](THIRD-PARTY.md). Dự án không liên quan tới JBL/Harman, Google, Spotify hay Apple.

## English

Two small Java apps and a macOS installer for the JBL Link View (Android Things 7, firmware `NIJ1.180321.013`): a minimal home screen with synced lyrics, and a Spotify Connect + AirPlay 1 receiver.

- **Status:** versions 2.8/1.7 run on one real speaker. The 2.9/1.8 builds here only add a custom speaker name and have not run on real hardware. The installer has only been tested against a simulated speaker.
- **You need:** a Mac, a USB data cable, `adb` and `fastboot` in `PATH`, Spotify Premium, your own Soloist API key, and a speaker that already accepts `adb`.
- **Not included:** Spotify Soloist (downloaded from Spotify at run time), Gboard, and the userdata image needed when the demo software blocks `adb`.
- **Run:** `bash bien-loa-moi.command --kiem-tra` checks without changing anything; `bash bien-loa-moi.command` installs. Prompts are in Vietnamese: type `co` for yes and `XOA` to allow erasing the data partition.
- **Risk:** flashing erases all data on the speaker. Use at your own risk.
