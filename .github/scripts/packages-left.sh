#!/usr/bin/env bash
# The packages still to be uploaded, one a line on standard output: all of a snapshot's, and of a release those the
# channel does not hold, so one whose upload broke off is finished. Refused when a published one has other bytes or all
# are published.
# usage: packages-left.sh <directory> <channel> <porelo-release command>... (the directory holds amd64/ and arm64/)
set -euo pipefail

# shellcheck source=artifactory.sh
. "${BASH_SOURCE[0]%/*}/artifactory.sh"

directory=$1 channel=$2
shift 2
shopt -s nullglob
debs=("$directory"/*/dist-deb/target/*.deb)
packages=("${debs[@]}" "$directory"/*/dist-rpm/target/*.rpm)
[ "${#packages[@]}" -gt 0 ] || { echo "::error::no packages below $directory" >&2; exit 1; }
case $channel in
    snapshots)
        printf '%s\n' "${packages[@]}"
        exit 0
        ;;
    releases) ;;
    *)
        echo "::error::'$channel' is no channel" >&2
        exit 1
        ;;
esac

asked=()
for package in "${packages[@]}"; do
    target=$(package_target "$package" "$channel")
    asked+=("$package" "$target")
done
left=$("$@" artifactory left "${asked[@]}")
[ -n "$left" ] || { echo "::error::porelo-release named no package that is left, and did not refuse" >&2; exit 1; }
# None of them is there, so this is no upload to finish: the version must be new to the index too.
if [ "$left" = "$(printf '%s\n' "${packages[@]}")" ]; then
    "$@" artifactory unreleased "${debs[@]}" >&2
fi
printf '%s\n' "$left"
