#!/bin/sh
# Pinned-source Android arm64 evaluation; no device access, CMake or host libraries.
set -eu
if [ "$#" -ne 2 ]; then
  echo 'Usage: build-physical-probe.sh <Android NDK directory> <output directory>' >&2
  exit 2
fi
task_ndk=$1
task_output=$2
task_root=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
case "$(uname -s)" in Darwin) task_host=darwin-x86_64 ;; Linux) task_host=linux-x86_64 ;; *) exit 2 ;; esac
task_clang="$task_ndk/toolchains/llvm/prebuilt/$task_host/bin/aarch64-linux-android30-clang"
task_cxx="$task_ndk/toolchains/llvm/prebuilt/$task_host/bin/aarch64-linux-android30-clang++"
mkdir -p "$task_output/objects" "$task_output/jniLibs/arm64-v8a"
for task_source in mailbox ws2811 pwm pcm dma rpihw; do
  "$task_clang" -fPIC -O2 -Wall -Wextra -c "$task_root/main/native/rpi_ws281x/$task_source.c" -o "$task_output/objects/$task_source.o"
done
"$task_cxx" -std=c++17 -fPIC -O2 -Wall -Wextra -Werror -c "$task_root/main/native/physical_probe.cpp" -o "$task_output/objects/probe.o"
"$task_cxx" -static-libstdc++ -shared -Wl,--no-undefined -Wl,-z,max-page-size=16384 "$task_output/objects/"*.o -lm -landroid -o "$task_output/jniLibs/arm64-v8a/libaerovision_physical_probe.so"
"$task_cxx" -static-libstdc++ -std=c++17 -DPHYSICAL_PROBE_CLI -O2 -Wl,-z,max-page-size=16384 "$task_root/main/native/physical_probe.cpp" "$task_output/objects/rpihw.o" -landroid -o "$task_output/aerovision-physical-probe"
cp "$task_root/main/native/notices/rpi_ws281x.txt" "$task_output/THIRD_PARTY_NOTICES.txt"
echo 'Built Android API 30 arm64 JNI library and read-only CLI probe. No device test performed.'
