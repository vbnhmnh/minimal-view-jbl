# Thành phần của bên thứ ba

Giấy phép MIT trong `LICENSE` chỉ áp dụng cho mã viết riêng cho dự án này. Các thành phần dưới đây giữ giấy phép gốc.

| Thành phần | Ở đâu | Giấy phép |
|---|---|---|
| Inter (font) | `ma-nguon/minimal-view-source/assets/fonts` | SIL OFL 1.1, xem `Inter-LICENSE.txt` |
| Conscrypt | `ma-nguon/minimal-view-source/libs`, `jni` | Apache-2.0, https://github.com/google/conscrypt |
| Shairport Sync 5.9 | `ma-nguon/loa-spotify-source/assets/rt/airplay` | Xem `airplay-build/SHAIRPORT-LICENSES`, https://github.com/mikebrady/shairport-sync |
| popt 1.18, libconfig 1.7.3, Mbed TLS 3.6.7 | liên kết tĩnh trong `airplay` | MIT, LGPL-2.1, Apache-2.0 hoặc GPL-2.0 |
| GNU C Library, Debian 2.41-12+deb13u5 | `assets/rt/*.so*`, `ld-linux-armhf.so.3` | LGPL-2.1+, mã nguồn: https://snapshot.debian.org/package/glibc/ |
| libgcc, libatomic (GCC 14, Debian) | `assets/rt` | GPL-3.0 kèm GCC Runtime Library Exception, https://snapshot.debian.org/package/gcc-14/ |
| Chứng chỉ gốc | `cacert.pem`, `extra_roots.pem` | MPL-2.0 (danh sách của Mozilla) |

**Thay đổi so với bản gốc**

- `libc.so.6`: sửa đường dẫn để đọc `resolv.conf`, `hosts` và `nsswitch.conf` ở thư mục đang chạy thay vì `/etc`.
- Shairport Sync: thay backend `audio_pipe.c` (có trong `airplay-build/`). Lệnh build nằm trong `airplay-build/deps.sh` và `ss.sh`.
- `libpulse.so.0` không phải PulseAudio: đây là mã riêng của dự án (`native/pulse_shim.c`).

**Không có trong kho này:** Spotify Soloist (app tải thẳng từ Spotify khi chạy), Gboard, firmware hay ảnh dữ liệu của JBL.

Dự án không liên quan tới và không được bảo trợ bởi JBL/Harman, Google, Spotify hay Apple. Tên và nhãn hiệu thuộc về chủ sở hữu của chúng.
