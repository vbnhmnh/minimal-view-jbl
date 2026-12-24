set -e
S=/home/claude/solo; T=/home/claude/ndk/android-ndk-r26d/toolchains/llvm/prebuilt/linux-x86_64/bin; L=$S/sys/usr/lib/arm-linux-gnueabihf; G=$S/sys/usr/lib/gcc/arm-linux-gnueabihf/14
F="--target=arm-linux-gnueabihf -march=armv7-a -mfpu=neon -mfloat-abi=hard -O2 -Wall -nostdinc -isystem $($T/clang -print-resource-dir)/include -isystem $S/sys/usr/include/arm-linux-gnueabihf -isystem $S/sys/usr/include"
$T/clang $F -fPIC -fvisibility=hidden -shared -nostdlib -fuse-ld=lld -Wl,-soname,libpulse.so.0 -o libpulse.so.0 pulse_shim.c $S/run/lib/libc.so.6 $S/run/lib/ld-linux-armhf.so.3 $G/libgcc.a
$T/clang $F -Wno-unused-parameter -fPIE -pie -nostdlib -fuse-ld=lld -Wl,--dynamic-linker=/lib/ld-linux-armhf.so.3 -o test_shim $L/Scrt1.o $L/crti.o test_shim.c libpulse.so.0 $S/run/lib/libc.so.6 $S/run/lib/libm.so.6 $S/run/lib/ld-linux-armhf.so.3 $L/libc_nonshared.a $G/libgcc.a $L/crtn.o
$T/llvm-strip libpulse.so.0; ls -la libpulse.so.0
