#!/usr/bin/env bash
# Porelo finds the filter among its installed adapters by this answer, the same from every package and architecture.
# usage: packaged-describe.sh <filter> <where it comes from>
set -euo pipefail

want='{"adapter":"sluice","services":[{"name":"filter","contract":"Filter","version":"1.0","functions":["mailbox","inbound","screen"],"credentialKinds":[]}]}'
got=$(env -i PATH=/usr/bin:/bin "$1" describe)
[ "$got" = "$want" ] || {
    echo "::error::$2's filter describes $got, not $want"
    exit 1
}
