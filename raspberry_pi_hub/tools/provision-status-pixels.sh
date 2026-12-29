#!/system/bin/sh
# Reviewed GPIO18-only SMI setup. Run outside the Android app as root.
set -eu
action=${1:-check}
overlay=${2:-/data/local/tmp/aerovision-gpio18-smi.dtbo}
target=${SMI_TARGET:-hub}
case "$target" in
    hub) state=/data/misc/aerovision-pixels; package=org.aerovision.hub;;
    fixture) state=/data/misc/aerovision-led-test; package=org.aerovision.ledtest;;
    *) echo 'Unknown SMI target' >&2; exit 1;;
esac
runtime=/config/device-tree/overlays/aerovision-pixels-$target
modules=/vendor/lib/modules
die() { echo "$*" >&2; exit 1; }
[ "$(id -u)" = 0 ] || die 'Run through emteria sushell as root'
case "$action" in check|prepare|release) ;; *) die 'Usage: provision-status-pixels.sh check|prepare|release [overlay.dtbo]';; esac
config() { raspi-gpio get "$1" | sed 's/level=[01] //'; }
release() {
    [ -d "$state" ] || die 'No setup for this app to release'
    # Stop only the test package before releasing its kernel resources.
    if [ "$target" = fixture ]; then am force-stop "$package"; fi
    # Hub sessions must be stopped by the operator before administrative release.
    # Refuse to detach hardware while any process still has its device open.
    if [ -e /dev/smi ]; then
        for fd in /proc/[0-9]*/fd/*; do
            [ "$(readlink "$fd" 2>/dev/null || true)" != /dev/smi ] || die 'SMI still open; stop its app before release'
        done
    fi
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
    echo "SMI_RELEASED target=$target GPIO18 restored"
}
if [ "$action" = release ]; then release; exit 0; fi
echo "kernel=$(uname -r) SELinux=$(getenforce)"
raspi-gpio get 18
for path in /dev/mem /dev/vcio /dev/spidev0.0 /dev/smi; do ls -l "$path" 2>/dev/null || true; done
[ "$action" = prepare ] || exit 0
[ "$(uname -r)" = 6.12.38-g3e660d3675b5-ab14043575-v8 ] || die 'Unreviewed kernel: recheck SMI ABI/modules before enabling'
grep -q 'Raspberry Pi 4' /proc/device-tree/model || die 'Only reviewed on Raspberry Pi 4'
uid=$(cmd package list packages -U "$package" | awk -v wanted="package:$package" '$1 == wanted { sub(/^uid:/,"",$2); print $2 }')
case "$uid" in ''|*[!0-9]*) die 'Install the selected AeroVision APK first';; esac
boot=$(cat /proc/sys/kernel/random/boot_id)
if [ -e /dev/smi ] || [ -d "$runtime" ]; then
    if [ -f "$state/ready" ] && [ -f "$state/applied" ] &&
        [ "$(stat -c %u "$state/ready")" = 0 ] &&
        [ "$(cat "$state/ready")" = "$(printf 'SMI_GPIO=18\nCLOCK_HZ=125000000\n')" ] &&
        [ "$(cat "$state/boot" 2>/dev/null)" = "$boot" ] &&
        [ "$(cat "$runtime/status" 2>/dev/null)" = applied ] &&
        [ "$(stat -c %u /dev/smi)" = "$uid" ]; then
        clock=$(cat /sys/kernel/debug/clk/smi/clk_rate)
        [ "$clock" -ge 124987500 ] && [ "$clock" -le 125012500 ] || die 'Prepared SMI clock changed'
        config 18 | grep -q 'func=SD10' || die 'Prepared GPIO18 mux changed'
        grep -q 'fe600000.smi' /sys/kernel/debug/dmaengine/summary || die 'Prepared SMI DMA reservation missing'
        echo "SMI_READY target=$target gpio=18 uid=$uid clock=$clock (already prepared)"
        exit 0
    fi
    die 'SMI already configured; stop its owner and release before changing apps'
fi
! grep -q '^bcm2835_smi' /proc/modules || die 'SMI modules already loaded by another owner'
[ -f "$overlay" ] && [ -f "$modules/bcm2835_smi.ko" ] && [ -f "$modules/bcm2835_smi_dev.ko" ] || die 'Missing compiled overlay or matching installed modules'
[ -d /config/device-tree/overlays ] || die 'Kernel configfs overlays unavailable'
grep -q '^pin 18 (gpio18): (MUX UNCLAIMED) (GPIO UNCLAIMED)' \
    /sys/kernel/debug/pinctrl/fe200000.gpio-pinctrl-bcm2711/pinmux-pins || die 'GPIO18 occupied or cannot verify ownership'
original=$(config 18)
echo "$original" | grep -q 'func=INPUT' || die 'GPIO18 not an unused input'
case "$original" in *pull=DOWN*) pull=pd;; *pull=UP*) pull=pu;; *pull=NONE*) pull=pn;; *) die 'Unknown GPIO18 bias';; esac
# A previous failed setup must be released explicitly before retrying.
if [ -d "$state" ]; then
    if [ "$(cat "$state/boot" 2>/dev/null)" != "$boot" ]; then
        # Kernel resources do not survive reboot. Drop only this app's old journal,
        # after verifying the device/modules/pin are currently unused above.
        rm -f "$state/pull" "$state/applied" "$state/ready" "$state/core-module" "$state/dev-module"
    fi
    [ ! -e "$state/pull" ] && [ ! -e "$state/applied" ] && [ ! -e "$state/ready" ] || die 'Release previous fixture setup first'
fi
mkdir -p "$state"
chown 0:0 "$state"; chmod 755 "$state"
printf '%s\n' "$boot" > "$state/boot"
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
printf 'SMI_GPIO=18\nCLOCK_HZ=125000000\n' > "$state/ready"
chown 0:0 "$state/ready"; chmod 644 "$state/ready"
complete=true
echo "SMI_READY target=$target gpio=18 uid=$uid clock=$clock"
