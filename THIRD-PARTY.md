# Third-party components

The MIT license in `LICENSE` covers only the code written for this project. The components below keep their original licenses.

| Component | Location | License |
|---|---|---|
| Inter (font) | `ma-nguon/minimal-view-source/assets/fonts` | SIL OFL 1.1, see `Inter-LICENSE.txt` |
| Conscrypt | `ma-nguon/minimal-view-source/libs`, `jni` | Apache-2.0, https://github.com/google/conscrypt |
| Shairport Sync 5.9 | `ma-nguon/loa-spotify-source/assets/rt/airplay` | See `airplay-build/SHAIRPORT-LICENSES`, https://github.com/mikebrady/shairport-sync |
| popt 1.18, libconfig 1.7.3, Mbed TLS 3.6.7 | Statically linked into `airplay` | MIT, LGPL-2.1, Apache-2.0 or GPL-2.0 |
| GNU C Library, Debian 2.41-12+deb13u5 | `assets/rt/*.so*`, `ld-linux-armhf.so.3` | LGPL-2.1+, source: https://snapshot.debian.org/package/glibc/ |
| libgcc, libatomic (GCC 14, Debian) | `assets/rt` | GPL-3.0 with the GCC Runtime Library Exception, https://snapshot.debian.org/package/gcc-14/ |
| Root certificates | `cacert.pem`, `extra_roots.pem` | MPL-2.0 (Mozilla's list) |

**Changes from the originals**

- `libc.so.6`: paths changed so that `resolv.conf`, `hosts` and `nsswitch.conf` are read from the working directory instead of `/etc`.
- Shairport Sync: the `audio_pipe.c` backend is replaced (source in `airplay-build/`). Build commands are in `airplay-build/deps.sh` and `ss.sh`.
- `libpulse.so.0` is not PulseAudio. It is this project's own code (`native/pulse_shim.c`).

**Not in this repository:** Spotify Soloist (the app downloads it from Spotify at run time), Gboard, and any JBL firmware or data image.

This project is not affiliated with or endorsed by JBL/Harman, Google, Spotify or Apple. All names and trademarks belong to their owners.
