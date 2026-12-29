#!/bin/sh
set -eu
ndk=$1
output=$2
fixture=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
workspace=$(CDPATH= cd -- "$fixture/../.." && pwd)
case "$(uname -s)" in Darwin) host=darwin-x86_64;; Linux) host=linux-x86_64;; *) exit 2;; esac
cc="$ndk/toolchains/llvm/prebuilt/$host/bin/aarch64-linux-android30-clang"
cxx="$ndk/toolchains/llvm/prebuilt/$host/bin/aarch64-linux-android30-clang++"
vendor="$workspace/raspberry_pi_hub/main/native/rpi_ws281x"
mkdir -p "$output/objects" "$output/jniLibs/arm64-v8a"
for source in mailbox ws2811 pwm pcm dma rpihw; do
    "$cc" -fPIC -O2 -Wall -Wextra -c "$vendor/$source.c" -o "$output/objects/$source.o"
done
"$cxx" -std=c++17 -fPIC -O2 -Wall -Wextra -Werror -I"$vendor" -c "$fixture/src/main/native/pixels.cpp" -o "$output/objects/pixels.o"
"$cxx" -static-libstdc++ -shared -Wl,--no-undefined -Wl,-z,max-page-size=16384 "$output/objects/"*.o -lm -o "$output/jniLibs/arm64-v8a/libaerovision_led_test.so"
