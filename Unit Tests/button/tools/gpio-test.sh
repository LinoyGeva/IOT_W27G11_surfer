#!/system/bin/sh
# Temporary setup for the standalone fixture. No init.d or production settings.
set -eu
action=${1:-prepare}
pin=${2:-23}
state=/data/misc/aerovision-button-test
die() { echo "$*" >&2; exit 1; }
[ "$(id -u)" = 0 ] || die 'Run through emteria sushell as root'
case "$action" in prepare|release) ;; *) die 'Usage: gpio-test.sh prepare|release [BCM=23]';; esac
case "$pin" in ''|*[!0-9]*) die 'Invalid BCM pin';; esac
[ "$pin" -le 27 ] && [ "$pin" -ne 18 ] || die 'Pin outside fixture range or reserved for LEDs'
uid=$(cmd package list packages -U org.aerovision.buttontest | sed -n 's/^package:org.aerovision.buttontest uid:\([0-9]*\)$/\1/p')
case "$uid" in ''|*[!0-9]*) die 'Install the standalone button APK first';; esac
chip=
for candidate in /sys/class/gpio/gpiochip*; do
    if [ "$(cat "$candidate/label")" = pinctrl-bcm2711 ]; then
        [ -z "$chip" ] || die 'Ambiguous GPIO controller'
        chip=$candidate
    fi
done
[ -n "$chip" ] || die 'Pi 4 pinctrl-bcm2711 not found'
number=$(($(cat "$chip/base") + pin))
node=/sys/class/gpio/gpio$number
marker=$state/$pin.ready
expected="pinctrl-bcm2711:$pin:$number:pull-up"
owned() {
    [ -f "$marker" ] && [ "$(cat "$marker")" = "$expected" ] &&
    [ "$(stat -c %u "$marker")" = 0 ] &&
    [ "$(cat "$node/direction")" = in ] && [ "$(stat -c %u "$node/value")" = "$uid" ]
}
if [ "$action" = release ]; then
    owned || die 'Refusing to release a pin not owned by this fixture'
    pull=$(cat "$state/$pin.pull")
    case "$pull" in pu|pd|pn) ;; *) die 'Original pull state missing';; esac
    chown 0:0 "$node/value"
    chmod 600 "$node/value"
    raspi-gpio set "$pin" ip "$pull"
    echo "$number" > /sys/class/gpio/unexport
    rm "$marker" "$state/$pin.pull"
    echo "FIXTURE_RELEASED bcm=$pin previous_pull=$pull"
    exit 0
fi
if [ -d "$node" ]; then
    owned || die 'GPIO already exported by another owner; refusing to change it'
    raspi-gpio get "$pin" | grep -q 'func=INPUT pull=UP' || die 'Fixture input bias changed'
    echo "FIXTURE_READY bcm=$pin sysfs=$number uid=$uid (already prepared)"
    exit 0
fi
grep -q "^pin $pin (gpio$pin): (MUX UNCLAIMED) (GPIO UNCLAIMED)" \
    /sys/kernel/debug/pinctrl/fe200000.gpio-pinctrl-bcm2711/pinmux-pins || die 'Pin is occupied or ownership cannot be verified'
original=$(raspi-gpio get "$pin")
echo "$original" | grep -q 'func=INPUT' || die 'Pin must be an unused input'
case "$original" in *pull=UP*) pull=pu;; *pull=DOWN*) pull=pd;; *pull=NONE*) pull=pn;; *) die 'Unknown input bias';; esac
mkdir -p "$state"
chown 0:0 "$state"
chmod 755 "$state"
complete=false
exported=false
cleanup() {
    if [ "$complete" = false ] && [ "$exported" = true ]; then
        raspi-gpio set "$pin" ip "$pull" || true
        echo "$number" > /sys/class/gpio/unexport || true
        rm -f "$marker" "$state/$pin.pull"
    fi
}
trap cleanup EXIT
echo "$number" > /sys/class/gpio/export
exported=true
echo in > "$node/direction"
raspi-gpio set "$pin" ip pu
raspi-gpio get "$pin" | grep -q 'fsel=0 func=INPUT pull=UP' || die 'Input/pull-up verification failed'
printf '%s\n' "$pull" > "$state/$pin.pull"
printf '%s\n' "$expected" > "$marker"
chmod 644 "$marker" "$state/$pin.pull"
chown "$uid:$uid" "$node/value"
chmod 400 "$node/value"
complete=true
echo "FIXTURE_READY bcm=$pin sysfs=$number uid=$uid input=pull-up"
cat "$node/value"
