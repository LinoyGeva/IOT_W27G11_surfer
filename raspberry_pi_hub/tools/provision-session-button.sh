#!/system/bin/sh
### BEGIN INIT INFO
# Exec: ready
### END INIT INFO
# emteria Pi 4 only. One-time/boot root setup; the Android app only reads value.
set -eu
state=/data/misc/aerovision-button
previous=$(cat "$state/bcm" 2>/dev/null || true)
pin=${1:-$(cat "$state/bcm" 2>/dev/null || echo 23)}
case "$pin" in ''|*[!0-9]*) echo 'Invalid BCM pin' >&2; exit 1;; esac
[ "$pin" -le 27 ] || exit 1
[ "$(id -u)" = 0 ] || { echo 'Run with emteria sushell' >&2; exit 1; }
app_uid=$(cmd package list packages -U org.aerovision.hub | sed -n 's/^package:org.aerovision.hub uid:\([0-9]*\)$/\1/p')
case "$app_uid" in ''|*[!0-9]*) echo 'Install AeroVision first' >&2; exit 1;; esac
chip=
for candidate in /sys/class/gpio/gpiochip*; do
    if [ "$(cat "$candidate/label")" = pinctrl-bcm2711 ]; then
        [ -z "$chip" ] || { echo 'Ambiguous GPIO chip' >&2; exit 1; }
        chip=$candidate
    fi
done
[ -n "$chip" ] || { echo 'Pi 4 pinctrl-bcm2711 chip not found' >&2; exit 1; }
base=$(cat "$chip/base")
number=$((base + pin))
node=/sys/class/gpio/gpio$number
marker=$state/$pin.ready
new=false
original=$(raspi-gpio get "$pin")
if [ -d "$node" ]; then
    [ -f "$marker" ] && [ "$(cat "$node/direction")" = in ] &&
        [ "$(stat -c %u "$node/value")" = "$app_uid" ] || {
        echo 'GPIO already exported by another owner; refusing to change it' >&2; exit 1;
    }
else
    grep -q "^pin $pin (gpio$pin): (MUX UNCLAIMED) (GPIO UNCLAIMED)" \
        /sys/kernel/debug/pinctrl/fe200000.gpio-pinctrl-bcm2711/pinmux-pins || {
        echo 'GPIO mux/line is occupied or cannot be verified' >&2; exit 1;
    }
    echo "$original" | grep -q 'func=INPUT' || { echo 'GPIO is not an unused input' >&2; exit 1; }
    echo "$number" > /sys/class/gpio/export
    new=true
fi
complete=false
cleanup() {
    if [ "$complete" = false ] && [ "$new" = true ]; then
        case "$original" in *pull=UP*) pull=pu;; *pull=DOWN*) pull=pd;; *) pull=pn;; esac
        raspi-gpio set "$pin" ip "$pull" || true
        echo "$number" > /sys/class/gpio/unexport || true
    fi
}
trap cleanup EXIT
# Export owns the kernel line before raspi-gpio changes the input bias.
echo in > "$node/direction"
raspi-gpio set "$pin" ip pu
verified=$(raspi-gpio get "$pin")
echo "$verified" | grep -q 'fsel=0 func=INPUT pull=UP' || {
    echo 'Could not verify GPIO input and internal pull-up' >&2; exit 1;
}
mkdir -p "$state"
chmod 755 "$state"
printf '%s\n' "pinctrl-bcm2711:$pin:$number:pull-up" > "$marker"
printf '%s\n' "$pin" > "$state/bcm"
chmod 644 "$marker" "$state/bcm"
chown "$app_uid:$app_uid" "$node/value"
chmod 400 "$node/value"
complete=true
# Retire only our former input after the replacement is ready. Session/app must be stopped.
if [ -n "$previous" ] && [ "$previous" != "$pin" ]; then
    case "$previous" in *[!0-9]*) echo 'Previous BCM metadata invalid; old pin left untouched' >&2;;
    *)
        old_number=$((base + previous))
        old_node=/sys/class/gpio/gpio$old_number
        old_marker=$state/$previous.ready
        if [ -f "$old_marker" ] && [ "$(cat "$old_marker")" = "pinctrl-bcm2711:$previous:$old_number:pull-up" ] &&
            [ "$(cat "$old_node/direction" 2>/dev/null)" = in ] && [ "$(stat -c %u "$old_node/value" 2>/dev/null)" = "$app_uid" ]; then
            chown 0:0 "$old_node/value"
            chmod 600 "$old_node/value"
            echo "$old_number" > /sys/class/gpio/unexport
            rm "$old_marker"
            echo "BUTTON_RETIRED bcm=$previous sysfs=$old_number"
        fi
    ;;
    esac
fi
echo "BUTTON_READY bcm=$pin sysfs=$number uid=$app_uid input=pull-up"
echo "$verified"
