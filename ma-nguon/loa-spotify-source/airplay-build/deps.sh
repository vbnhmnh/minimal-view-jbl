set -e
A=$1; H=$2; C=$3   # tên abi, host autoconf, tiền tố clang
R=/home/claude/ap; P=$R/out/$A; T=/home/claude/ndk/android-ndk-r26d/toolchains/llvm/prebuilt/linux-x86_64/bin
export CC=$R/bin/$A-cc AR=$T/llvm-ar RANLIB=$T/llvm-ranlib STRIP=$T/llvm-strip CFLAGS="-O2 -fPIC"
mkdir -p $P/lib $P/include $R/b/$A
for d in popt-1.18 libconfig-1.7.3; do mkdir -p $R/b/$A/$d; (cd $R/b/$A/$d; $R/src/$d/configure --host=$H --prefix=$P --disable-shared --enable-static --disable-nls --disable-cxx --disable-examples --disable-tests >c.log 2>&1 || { tail -5 c.log; exit 1; }; make -j2 install >m.log 2>&1 || { grep -m5 error m.log; exit 1; }); done
cp -r $R/src/mbedtls-3.6.7 $R/b/$A/mbed 2>/dev/null || cp -r $R/src/mbedtls* $R/b/$A/mbed
(cd $R/b/$A/mbed; make -j2 lib >m.log 2>&1 || { grep -m5 -i error m.log; exit 1; }; cp library/libmbed*.a $P/lib; cp -r include/* $P/include)
ls -la $P/lib/*.a
