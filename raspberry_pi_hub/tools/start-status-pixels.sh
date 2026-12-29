#!/system/bin/sh
### BEGIN INIT INFO
# Exec: ready
### END INIT INFO
# Install root-owned only after reviewing the kernel/pin checks in the helper.
set -eu
state=/data/misc/aerovision-pixels
exec sh "$state/provision.sh" prepare "$state/gpio18-smi.dtbo"
