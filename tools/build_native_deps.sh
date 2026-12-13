#!/usr/bin/env bash
# Scarica e compila le librerie native (statiche) per Android:
# FFmpeg 7.1 (solo decodifica audio), LAME 3.100, libFLAC 1.4.3, TagLib 2.0.2, Chromaprint 1.5.1.
# Uscita: app/src/main/cpp/deps/<abi>/{include,lib}
set -euo pipefail
NDK="${ANDROID_NDK_HOME:?serve ANDROID_NDK_HOME}"
API=26
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SRC="$ROOT/build-deps/src"
WORK="$ROOT/build-deps/work"
OUT="$ROOT/app/src/main/cpp/deps"
ABIS="${ABIS:-arm64-v8a armeabi-v7a}"
JOBS="$(nproc)"
TC="$NDK/build/cmake/android.toolchain.cmake"
LLVM="$NDK/toolchains/llvm/prebuilt/linux-x86_64"
mkdir -p "$SRC" "$WORK" "$OUT"
# FFmpeg: ogni funzione nella propria sezione, così il linker dell'app scarta quelle non usate (l'NDK lo fa già per le librerie CMake)
SECTIONS="-ffunction-sections -fdata-sections"

fetch() { # url dir
  local url="$1" dir="$2"
  [ -d "$SRC/$dir" ] && return
  echo "== scarico $dir"
  curl -fsSL --retry 4 -o "$SRC/$dir.archive" "$url"
  mkdir -p "$SRC/$dir"
  tar -xf "$SRC/$dir.archive" -C "$SRC/$dir" --strip-components=1
}
fetch https://ffmpeg.org/releases/ffmpeg-7.1.tar.xz ffmpeg
fetch https://downloads.sourceforge.net/project/lame/lame/3.100/lame-3.100.tar.gz lame
fetch https://downloads.xiph.org/releases/flac/flac-1.4.3.tar.xz flac
[ -d "$SRC/taglib" ] || git clone -q --depth 1 --recursive -b v2.0.2 https://github.com/taglib/taglib.git "$SRC/taglib"
[ -d "$SRC/chromaprint" ] || git clone -q --depth 1 --recursive -b v1.5.1 https://github.com/acoustid/chromaprint.git "$SRC/chromaprint"
[ -d "$SRC/kissfft" ] || git clone -q --depth 1 -b v130 https://github.com/mborgerding/kissfft.git "$SRC/kissfft"

cmake_dep() { # nome sorgente abi [opzioni...]
  local name="$1" src="$2" abi="$3"; shift 3
  echo "== $name ($abi)"
  cmake -S "$src" -B "$WORK/$name-$abi" \
    -DCMAKE_TOOLCHAIN_FILE="$TC" -DANDROID_ABI="$abi" -DANDROID_PLATFORM="android-$API" -DANDROID_STL=c++_static \
    -DCMAKE_BUILD_TYPE=Release -DCMAKE_INSTALL_PREFIX="$OUT/$abi" -DCMAKE_POSITION_INDEPENDENT_CODE=ON \
    -DBUILD_SHARED_LIBS=OFF "$@" > "$WORK/$name-$abi.configure.log" 2>&1 || { tail -60 "$WORK/$name-$abi.configure.log"; return 1; }
  cmake --build "$WORK/$name-$abi" -j "$JOBS" > "$WORK/$name-$abi.build.log" 2>&1 || { tail -80 "$WORK/$name-$abi.build.log"; return 1; }
  cmake --install "$WORK/$name-$abi" > /dev/null || return 1
}
FAILED=""

build_ffmpeg() {
  echo "== ffmpeg ($ABI)"
  case "$ABI" in
    arm64-v8a)   ARCH=aarch64; CPU=armv8-a;  TRIPLE=aarch64-linux-android;     EXTRA="" ;;
    armeabi-v7a) ARCH=arm;     CPU=armv7-a;  TRIPLE=armv7a-linux-androideabi;  EXTRA="--disable-asm" ;;
    x86_64)      ARCH=x86_64;  CPU=x86-64;   TRIPLE=x86_64-linux-android;      EXTRA="--disable-asm" ;;
  esac
  CC="$LLVM/bin/${TRIPLE}${API}-clang"
  B="$WORK/ffmpeg-$ABI"
  rm -rf "$B"; cp -r "$SRC/ffmpeg" "$B"
  ( cd "$B" && ./configure --prefix="$OUT/$ABI" --target-os=android --arch="$ARCH" --cpu="$CPU" --enable-cross-compile \
      --cc="$CC" --cxx="$CC++" --ld="$CC" --ar="$LLVM/bin/llvm-ar" --ranlib="$LLVM/bin/llvm-ranlib" --nm="$LLVM/bin/llvm-nm" \
      --strip="$LLVM/bin/llvm-strip" --sysroot="$LLVM/sysroot" --pkg-config=false \
      --enable-pic --enable-static --disable-shared --disable-programs --disable-doc --disable-avdevice --disable-swscale \
      --disable-avfilter --disable-network --disable-autodetect --disable-everything --disable-debug \
      --enable-swresample --enable-protocol=file \
      --enable-demuxer=mp3,mov,flac,ogg,wav,aiff,ape,asf,wv,matroska,aac,ac3,eac3,dts,tta,mpc,mpc8,dsf,caf,w64,au,amr,tak,xwma,truehd \
      --enable-decoder=mp3,mp3float,mp2,mp2float,aac,aac_latm,alac,flac,vorbis,opus,wmav1,wmav2,wmapro,wmalossless,ape,wavpack,ac3,eac3,dca,tta,mpc7,mpc8,dsd_lsbf,dsd_msbf,dsd_lsbf_planar,dsd_msbf_planar,pcm_s16le,pcm_s16be,pcm_s24le,pcm_s24be,pcm_s32le,pcm_s32be,pcm_f32le,pcm_f32be,pcm_f64le,pcm_u8,pcm_alaw,pcm_mulaw,amrnb,amrwb,truehd,mlp,tak \
      --enable-parser=mpegaudio,aac,aac_latm,flac,vorbis,opus,ac3,dca,mlp,tak \
      --extra-cflags="-O2 -fPIC $SECTIONS" $EXTRA > "$WORK/ffmpeg-$ABI.configure.log" 2>&1 ) || { tail -60 "$WORK/ffmpeg-$ABI.configure.log"; tail -60 "$B/ffbuild/config.log" || true; return 1; }
  ( cd "$B" && make -j "$JOBS" > "$WORK/ffmpeg-$ABI.build.log" 2>&1 && make install > /dev/null ) || { tail -80 "$WORK/ffmpeg-$ABI.build.log"; return 1; }
  rm -rf "$B"
}

for ABI in $ABIS; do
  mkdir -p "$OUT/$ABI/lib" "$OUT/$ABI/include"
  cmake_dep lame "$ROOT/tools/lame" "$ABI" -DLAME_SRC="$SRC/lame" || FAILED="$FAILED lame-$ABI"
  cmake_dep flac "$SRC/flac" "$ABI" -DBUILD_PROGRAMS=OFF -DBUILD_EXAMPLES=OFF -DBUILD_TESTING=OFF -DBUILD_DOCS=OFF \
    -DINSTALL_MANPAGES=OFF -DWITH_OGG=OFF -DBUILD_CXXLIBS=OFF -DINSTALL_PKGCONFIG_MODULES=OFF -DINSTALL_CMAKE_CONFIG_MODULE=OFF -DWITH_STACK_PROTECTOR=OFF || FAILED="$FAILED flac-$ABI"
  cmake_dep taglib "$SRC/taglib" "$ABI" -DBUILD_TESTING=OFF -DBUILD_EXAMPLES=OFF -DBUILD_BINDINGS=OFF -DWITH_ZLIB=OFF || FAILED="$FAILED taglib-$ABI"
  cmake_dep chromaprint "$SRC/chromaprint" "$ABI" -DFFT_LIB=kissfft -DKISSFFT_SOURCE_DIR="$SRC/kissfft" -DKISSFFT_ROOT="$SRC/kissfft" -DBUILD_TOOLS=OFF -DBUILD_TESTS=OFF -DCMAKE_POLICY_VERSION_MINIMUM=3.5 || FAILED="$FAILED chromaprint-$ABI"

  build_ffmpeg || FAILED="$FAILED ffmpeg-$ABI"
done
[ -z "$FAILED" ] || { echo "== FALLITE:$FAILED"; exit 1; }
echo "== librerie pronte"
ls -la "$OUT"/*/lib
exit 0
