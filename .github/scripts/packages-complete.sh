#!/usr/bin/env bash
# Refuses to publish anything but one .deb and one .rpm of each architecture, all at the version this commit and run give
# them, so a channel never holds one architecture of a version without the other.
# usage: packages-complete.sh <directory> <run number> (the directory holds amd64/ and arm64/; from the checkout's root)
set -euo pipefail

fail() {
    echo "::error::$*; nothing is published" >&2
    exit 1
}

version=$(sed -n 's|^    <version>\(.*\)</version>$|\1|p' pom.xml | head -1)
[ -n "$version" ] || fail "no version in pom.xml"
case $version in *-SNAPSHOT) version="${version%-SNAPSHOT}~snapshot.$2" ;; esac
shopt -s nullglob
for arch in amd64:x86_64 arm64:aarch64; do
    deb=("$1/${arch%:*}"/dist-deb/target/*.deb)
    rpm=("$1/${arch%:*}"/dist-rpm/target/*.rpm)
    [ "${#deb[@]} ${#rpm[@]}" = "1 1" ] \
        || fail "one .deb and one .rpm for ${arch%:*} were expected, not ${#deb[@]} and ${#rpm[@]}"
    got=$(dpkg-deb -f "${deb[0]}" Architecture)/$(dpkg-deb -f "${deb[0]}" Version)
    [ "$got" = "${arch%:*}/$version" ] || fail "${deb[0]##*/} is $got, not ${arch%:*}/$version"
    want="porelo-message-sluice-filter-$version-1.${arch#*:}.rpm"
    [ "${rpm[0]##*/}" = "$want" ] || fail "the .rpm for ${arch%:*} is ${rpm[0]##*/}, not $want"
    echo "  $got and ${rpm[0]##*/}"
done
