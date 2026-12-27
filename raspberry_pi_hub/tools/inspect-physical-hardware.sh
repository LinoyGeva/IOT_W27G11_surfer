#!/bin/sh
# Read-only shell-domain evidence. NativePhysicalProbe separately checks app-domain access.
set -eu
if [ "$#" -ne 2 ]; then
  echo 'Usage: inspect-physical-hardware.sh <adb executable> <device serial>' >&2
  exit 2
fi
"$1" -s "$2" shell sh <<'DEVICE'
echo '=== Android image and kernel (no serial numbers or credentials) ==='
for name in ro.build.display.id ro.build.version.release ro.build.version.sdk ro.build.version.incremental ro.product.cpu.abi ro.emteria.version ro.build.version.emteria; do
    echo "$name=$(getprop "$name")"
done
uname -a
id
getenforce
cat /proc/self/attr/current
echo '=== Hardware nodes and security labels ==='
ls -lZ /dev/gpiochip* /dev/mem /dev/gpiomem /dev/vcio /dev/spidev* /dev/pwm* 2>&1
echo '=== GPIO metadata (never export or request a line) ==='
for chip in /sys/class/gpio/gpiochip*; do
    for name in label base ngpio; do echo "$chip/$name"; cat "$chip/$name" 2>&1; done
done
for node in /sys/kernel/debug/gpio /sys/kernel/debug/pinctrl/*/pinmux-pins /sys/kernel/debug/pinctrl/*/pins /sys/kernel/debug/dmaengine/summary; do
    echo "$node"; cat "$node" 2>&1
done
echo '=== PWM, SPI, audio, device tree ==='
ls -l /sys/class/pwm /sys/bus/spi/devices /sys/bus/platform/drivers/*pwm* /sys/bus/platform/drivers/*spi* 2>&1
cat /proc/asound/cards 2>&1
cat /proc/modules 2>&1
for node in /proc/device-tree/model /proc/device-tree/compatible; do echo "$node"; tr '\000' '\n' < "$node"; done
echo '=== Kernel configuration if exposed ==='
if [ -r /proc/config.gz ]; then
    zcat /proc/config.gz | grep -E '^CONFIG_(GPIO|GPIOLIB|PWM|SPI|DMA|DEVMEM|STRICT_DEVMEM|SND_BCM2835|BCM2835|MAILBOX|OF)'
fi
echo 'READ_ONLY_COMPLETE: missing/denied evidence is unknown, not approval to use a resource'
DEVICE
