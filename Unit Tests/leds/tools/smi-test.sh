#!/system/bin/sh
set -eu
# Copy the shared provisioning script to this path first (see README).
SMI_TARGET=fixture sh /data/local/tmp/aerovision-provision-pixels.sh "$@"
