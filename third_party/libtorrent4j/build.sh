#!/usr/bin/env bash
# Builds libtorrent4j's native library with a thread-safe OpenSSL (see README.md here): the same
# sources, versions and flags as its own .github/workflows/android.yml, except OpenSSL's "threads".
# Linux x86_64, about 10 GB of disk. Usage: third_party/libtorrent4j/build.sh <work folder>
set -euo pipefail

VERSION=2.1.0-39
COMMIT=da7d2403f06a0939bc2c51a88e67a6c4a85512ef
BOOST=1.90.0
BOOST_SHA256=49551aff3b22cbc5c5a9ed3dbc92f0e23ea50a0f7325b0d198b705e8ee3fc305
OPENSSL=3.5.5
OPENSSL_SHA256=b28c91532a8b65a1f983b4c28b7488174e4a01008e29ce8e69bd789f28bc2a89
# Android 8, the oldest the app runs on. For a later one the library asks for functions Android 8 doesn't
# have, and isn't loaded there.
API=26
NDK=r29
NDK_SHA1=87e2bb7e9be5d6a1c6cdf5ec40dd4e0c6d07c30b

here=$(cd "$(dirname "$0")" && pwd)
mkdir -p "${1:?usage: build.sh <work folder>}"
cd "$1"
work=$PWD
jobs=${JOBS:-$(nproc)}

if [ ! -d ndk ]; then
  curl -fsSLo ndk.zip "https://dl.google.com/android/repository/android-ndk-$NDK-linux.zip"
  echo "$NDK_SHA1  ndk.zip" | sha1sum -c
  unzip -qq ndk.zip && mv "android-ndk-$NDK" ndk
fi
if [ ! -d boost ]; then
  curl -fsSLo boost.tar.bz2 "https://archives.boost.io/release/$BOOST/source/boost_${BOOST//./_}.tar.bz2"
  echo "$BOOST_SHA256  boost.tar.bz2" | sha256sum -c
  tar xjf boost.tar.bz2 && mv "boost_${BOOST//./_}" boost
  (cd boost && ./bootstrap.sh)
fi
if [ ! -d openssl-src ]; then
  curl -fsSLo openssl.tar.gz "https://www.openssl.org/source/openssl-$OPENSSL.tar.gz"
  echo "$OPENSSL_SHA256  openssl.tar.gz" | sha256sum -c
  tar xzf openssl.tar.gz && mv "openssl-$OPENSSL" openssl-src
fi
if [ ! -d libtorrent4j ]; then
  git clone https://github.com/aldenml/libtorrent4j
  git -C libtorrent4j checkout "$COMMIT"
  git -C libtorrent4j submodule update --init --recursive
fi

export ANDROID_TOOLCHAIN=$work/ndk/toolchains/llvm/prebuilt/linux-x86_64
bin=$ANDROID_TOOLCHAIN/bin
export PATH=$bin:$PATH AR=$bin/llvm-ar LD=$bin/ld RANLIB=$bin/llvm-ranlib

# <name> <ABI> <clang target> <OpenSSL target> <b2 toolset> <OpenSSL's CPU flags>
build() {
  local name=$1 abi=$2 target=$3 ssl=$4 toolset=$5 cpu=$6
  export CC=$bin/$target-clang CXX=$bin/$target-clang++
  mkdir -p "openssl-build-$name"
  (
    cd "openssl-build-$name"
    # shellcheck disable=SC2086
    ../openssl-src/Configure "$ssl" threads no-deprecated no-shared no-makedepend no-static-engine no-stdio \
      no-posix-io no-ui-console no-zlib no-zlib-dynamic no-tests no-apps \
      -fno-strict-aliasing -fvisibility=hidden -O3 $cpu -fPIC --prefix="$work/openssl-$name" --libdir=lib
    make -j"$jobs"
    make install_sw
  )
  rm -rf "swig-$name"
  cp -r libtorrent4j/swig "swig-$name"
  # Its own configuration names the compiler for Android 9, and Boost takes aligned_alloc for granted,
  # which Android 8 doesn't have: it has a way of its own without.
  local config=swig-$name/config/android-$name-config.jam
  sed -i -e "s/\(android\(eabi\)\{0,1\}\)28-clang/\1$API-clang/" -e 's/<cxxflags>-DANDROID/& <cxxflags>-DBOOST_ASIO_DISABLE_STD_ALIGNED_ALLOC/' "$config"
  grep -q "$API-clang" "$config"
  grep -q DISABLE_STD_ALIGNED_ALLOC "$config"
  (
    cd "swig-$name"
    export BOOST_ROOT=$work/boost OPENSSL_ROOT=$work/openssl-$name LIBTORRENT_ROOT=$PWD/deps/libtorrent
    "$BOOST_ROOT/b2" -j"$jobs" --user-config="config/android-$name-config.jam" variant=release \
      toolset="$toolset" target-os=android location=out
  )
  mkdir -p "jar-$name/lib/$abi"
  "$bin/llvm-strip" --strip-unneeded -x -g -o "jar-$name/lib/$abi/libtorrent4j.so" "swig-$name/out/libtorrent4j.so"
  # OpenSSL made without threads says so in this file's name: never ship that again.
  if grep -aq threads_none.c "jar-$name/lib/$abi/libtorrent4j.so"; then
    echo "OpenSSL has no threads in $abi" >&2
    exit 1
  fi
  # What only a later Android has would keep the library from loading on Android 8.
  if "$bin/llvm-readelf" -V "jar-$name/lib/$abi/libtorrent4j.so" | grep -E 'Name: LIBC_[P-Z] '; then
    echo "$abi asks for a later Android than 8" >&2
    exit 1
  fi
  local jar=$here/libtorrent4j-android-$name-$VERSION-threads.jar
  rm -f "$jar"
  find "jar-$name" -exec touch -d 2026-02-07T00:00:00Z {} +
  (cd "jar-$name" && zip -qrX9 "$jar" lib)
}

# OpenSSL finds the processor's own encryption as it runs: as a flag for all of its code (+crypto) it
# would crash on a processor without.
build arm64 arm64-v8a "aarch64-linux-android$API" linux-aarch64 clang-arm64 "-march=armv8-a"
build arm armeabi-v7a "armv7a-linux-androideabi$API" linux-armv4 clang-linux-arm "-march=armv7-a -mfpu=neon"
build x86_64 x86_64 "x86_64-linux-android$API" linux-x86_64 clang-x86_64 ""
