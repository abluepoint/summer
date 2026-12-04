#!/bin/sh
set -eu

package_dir=$(CDPATH='' cd -- "$(dirname -- "$0")" && pwd)
rathole_repo=${1:-"$package_dir/../../../rathole"}
revision=774a480ab8b73356c4356248150b1fad0ec8d75e
image=abluepoint/rathole-summer:0.5.0-774a480-push.2
build_context=$(mktemp -d "${TMPDIR:-/tmp}/rathole-image.XXXXXXXX")
trap 'rm -rf -- "$build_context"' EXIT
trap 'exit 1' HUP INT TERM

git -C "$rathole_repo" archive --output="$build_context/source.tar" "$revision"
mkdir "$build_context/source"
tar -xf "$build_context/source.tar" -C "$build_context/source"
git -C "$build_context/source" apply "$package_dir/connection-logging.patch"
docker build --build-context "rathole_source=$build_context/source" \
  --build-arg "RATHOLE_REVISION=$revision" --tag "$image" "$package_dir"
