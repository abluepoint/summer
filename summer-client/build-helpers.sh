#!/bin/sh
# Keep the worker for each target under its JVM resource name.
set -eu
src=$(CDPATH='' cd -- "$(dirname "$0")" && pwd)
out="$src/../build/summer-runtime-helpers"
for arch in amd64 arm64; do
  docker buildx build --platform "linux/$arch" --target helper \
    --output "type=local,dest=$out/linux-$arch" "$src"
  test -x "$out/linux-$arch/summer-runtime-helper"
done
printf 'Pass -PsummerRuntimeHelpersDir=%s to Gradle\n' "$out"
