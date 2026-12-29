#!/system/bin/sh
# Temporary, GPIO18-only SMI bench setup; never install in init.d.
set -eu
action=${1:-check}
overlay=${2:-/data/local/tmp/aerovision-gpio18-smi.dtbo}
state=/data/misc/aerovision-led-test
runtime=/config/device-tree/overlays/aerovision-led-test
modules=/vendor/lib/modules
die() { echo "$*" >&2; exit 1; }
[ "$(id -u)" = 0 ] || die 'Run through emteria sushell as root'
case "$action" in check|prepare|release) ;; *) die 'Usage: smi-test.sh check|prepare|release [overlay.dtbo]';; esac
config() { raspi-gpio get "$1" | sed 's/level=[01] //'; }
release() {
    [ -d "$state" ] || die 'No fixture setup to release'
    # Stop only the test package before releasing its kernel resources.
    am force-stop org.aerovision.ledtest
    rm -f "$state/ready"
    if [ -f "$state/applied" ]; then
        rmdir "$runtime" || die 'Overlay removal failed; preserve state and inspect dmesg'
        rm "$state/applied"
    elif [ -d "$runtime" ]; then
        rmdir "$runtime" || die 'Partial overlay removal failed'
    fi
    if [ -f "$state/dev-module" ]; then
        rmmod bcm2835_smi_dev || die 'SMI char module busy; do not force unload'
        rm "$state/dev-module"
    fi
    if [ -f "$state/core-module" ]; then
        rmmod bcm2835_smi || die 'SMI core module busy; do not force unload'
        rm "$state/core-module"
    fi
    if [ -f "$state/pull" ]; then
        pull=$(cat "$state/pull")
        case "$pull" in pu|pd|pn) raspi-gpio set 18 ip "$pull";; *) die 'Unknown original GPIO18 bias';; esac
        rm "$state/pull"
    fi
    # No persistent boot settings were written. Retain a small audit report.
    echo 'SMI fixture released; GPIO18 restored; no training data changed'
}
if [ "$action" = release ]; then release; exit 0; fi
echo "kernel=$(uname -r) SELinux=$(getenforce)"
raspi-gpio get 18
for path in /dev/mem /dev/vcio /dev/spidev0.0 /dev/smi; do ls -l "$path" 2>/dev/null || true; done
[ "$action" = prepare ] || exit 0
[ "$(uname -r)" = 6.12.38-g3e660d3675b5-ab14043575-v8 ] || die 'Unreviewed kernel: recheck SMI ABI/modules before enabling'
grep -q 'Raspberry Pi 4' /proc/device-tree/model || die 'Only reviewed on Raspberry Pi 4'
[ ! -e /dev/smi ] && [ ! -d "$runtime" ] || die 'SMI device/overlay already exists'
! grep -q '^bcm2835_smi' /proc/modules || die 'SMI modules already loaded by another owner'
[ -f "$overlay" ] && [ -f "$modules/bcm2835_smi.ko" ] && [ -f "$modules/bcm2835_smi_dev.ko" ] || die 'Missing compiled overlay or matching installed modules'
[ -d /config/device-tree/overlays ] || die 'Kernel configfs overlays unavailable'
grep -q '^pin 18 (gpio18): (MUX UNCLAIMED) (GPIO UNCLAIMED)' \
    /sys/kernel/debug/pinctrl/fe200000.gpio-pinctrl-bcm2711/pinmux-pins || die 'GPIO18 occupied or cannot verify ownership'
original=$(config 18)
echo "$original" | grep -q 'func=INPUT' || die 'GPIO18 not an unused input'
case "$original" in *pull=DOWN*) pull=pd;; *pull=UP*) pull=pu;; *pull=NONE*) pull=pn;; *) die 'Unknown GPIO18 bias';; esac
uid=$(cmd package list packages -U org.aerovision.ledtest | sed -n 's/^package:org.aerovision.ledtest uid:\([0-9]*\)$/\1/p')
case "$uid" in ''|*[!0-9]*) die 'Install standalone LED APK first';; esac
# A previous failed setup must be released explicitly before retrying.
if [ -d "$state" ]; then
    [ ! -e "$state/pull" ] && [ ! -e "$state/applied" ] && [ ! -e "$state/ready" ] || die 'Release previous fixture setup first'
fi
mkdir -p "$state"
chown 0:0 "$state"; chmod 755 "$state"
config 17 > "$state/before17"
config 23 > "$state/before23"
printf '%s\n' "$pull" > "$state/pull"
complete=false
cleanup() {
    if [ "$complete" = false ]; then
        echo 'SMI setup failed; attempting fixture-only rollback' >&2
        release || echo 'Rollback incomplete: preserve state and inspect dmesg' >&2
    fi
}
trap cleanup EXIT
insmod "$modules/bcm2835_smi.ko"
touch "$state/core-module"
insmod "$modules/bcm2835_smi_dev.ko"
touch "$state/dev-module"
mkdir "$runtime"
cat "$overlay" > "$runtime/dtbo"
touch "$state/applied"
[ "$(cat "$runtime/status")" = applied ] || die 'Kernel rejected runtime overlay'
attempt=0
while [ ! -e /dev/smi ] && [ "$attempt" -lt 20 ]; do sleep 0.1; attempt=$((attempt+1)); done
[ -c /dev/smi ] || die 'SMI char device did not bind; inspect dmesg'
clock=$(cat /sys/kernel/debug/clk/smi/clk_rate)
case "$clock" in ''|*[!0-9]*) die 'Cannot read SMI clock';; esac
# Fractional-divider rounding is expected; reject deviations above 100 ppm.
[ "$clock" -ge 124987500 ] && [ "$clock" -le 125012500 ] || die "SMI clock outside 125MHz +/-100ppm: $clock"
printf '%s\n' "$clock" > "$state/actual-clock"
config 18 | grep -q 'func=SD10' || die 'GPIO18 not SMI SD10'
[ "$(config 17)" = "$(cat "$state/before17")" ] || die 'GPIO17 changed unexpectedly'
[ "$(config 23)" = "$(cat "$state/before23")" ] || die 'GPIO23 changed unexpectedly'
# The kernel selects/reserves DMA. Require evidence of that allocation, never a userspace channel number.
cat /sys/kernel/debug/dmaengine/summary > "$state/dma-report"
grep -q 'fe600000.smi' "$state/dma-report" || die 'Cannot verify kernel DMA allocation for SMI'
chown "$uid:$uid" /dev/smi
chmod 600 /dev/smi
printf 'SMI_TEST_GPIO=18\nCLOCK_HZ=125000000\n' > "$state/ready"
chown 0:0 "$state/ready"; chmod 644 "$state/ready"
complete=true
echo "SMI_FIXTURE_READY gpio=18 uid=$uid clock=$clock; waveform still needs physical verification"
