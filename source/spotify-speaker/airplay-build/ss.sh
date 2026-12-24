set -e
A=$1; H=$2; C=$3; R=/home/claude/ap; P=$R/out/$A; T=/home/claude/ndk/android-ndk-r26d/toolchains/llvm/prebuilt/linux-x86_64/bin
export CC=$R/bin/$A-cc CXX=$R/bin/$A-cc AR=$T/llvm-ar RANLIB=$T/llvm-ranlib CFLAGS="-O2 -I$P/include" CPPFLAGS="-I$P/include" LDFLAGS="-L$P/lib" LIBS="-lmbedtls -lmbedx509 -lmbedcrypto"
mkdir -p $R/b/$A/ss; cd $R/b/$A/ss
$R/ss5/configure --host=$H --with-os=linux --without-pkg-config --with-pipe --with-ssl=mbedtls --with-metadata --with-hammerton --without-ffmpeg --without-mrp-relay --without-configfiles --without-create-user-group > c.log 2>&1 || { tail -15 c.log; exit 1; }
make -k -j2 > m.log 2>&1 || { grep -E 'error|undefined' m.log | sort | uniq -c | head -40; exit 1; }
$T/llvm-strip shairport-sync -o $P/airplay; ls -la $P/airplay; $T/llvm-readelf -d $P/airplay | grep NEEDED
