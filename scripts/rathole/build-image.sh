#!/bin/sh
set -eu

package_dir=$(CDPATH='' cd -- "$(dirname -- "$0")" && pwd)
rathole_repo=${1:-"$package_dir/../../../rathole"}
version=v1.1.0
revision=$(git -C "$rathole_repo" rev-parse "$version^{commit}")
image="abluepoint/rathole-summer:$version-client-0.6.10"
build_context=$(mktemp -d "${TMPDIR:-/tmp}/rathole-image.XXXXXXXX")
trap 'rm -rf -- "$build_context"' EXIT
trap 'exit 1' HUP INT TERM

mkdir "$build_context/source"
git -C "$rathole_repo" archive --output="$build_context/source.tar" "$revision"
tar -xf "$build_context/source.tar" -C "$build_context/source"
if [ -n "${RATHOLE_OCI_OUTPUT:-}" ]; then
  set -- --output "type=oci,dest=$RATHOLE_OCI_OUTPUT"
else
  set -- --load
fi
docker buildx build --platform linux/amd64,linux/arm64 --provenance=false --sbom=false \
  --build-context "summer_source=$package_dir/../../summer-client" \
  --build-context "rathole_source=$build_context/source" \
  --build-arg "RATHOLE_REVISION=$revision" --build-arg "RATHOLE_VERSION=$version" \
  --tag "$image" "$@" "$package_dir"
