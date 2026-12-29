#!/bin/sh
# Syncthing 2.1.7 takes the enclosing checkout's time when the epoch is zero.
# Use the Android 501 engine's build timestamp and exclude unrelated Git metadata.
set -eu
export SOURCE_DATE_EPOCH=1792562154
export GOFLAGS="-mod=vendor -buildvcs=false"
exec go "$@"
