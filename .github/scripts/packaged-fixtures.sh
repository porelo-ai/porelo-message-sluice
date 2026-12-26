#!/usr/bin/env bash
# What is packaged, not the classes: every fixture must end where its name says, run from the unpacked .deb and .rpm
# with an empty environment, so no Java can be involved. Counted on the directories, never on grepped output.
# usage: packaged-fixtures.sh (from the checkout's root, after the packages were built; needs RUNNER_TEMP and
# GITHUB_WORKSPACE)
set -euo pipefail

here=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
for format in deb rpm; do
    R="$RUNNER_TEMP/root-$format"
    mkdir -p "$R"
    if [ "$format" = deb ]; then
        for p in */dist-deb/target/*.deb; do dpkg-deb -x "$p" "$R"; done
    else
        for p in */dist-rpm/target/*.rpm; do (cd "$R" && rpm2cpio "$GITHUB_WORKSPACE/$p" | cpio -idm); done
    fi
    FILTER="$R/usr/libexec/porelo/adapters/sluice/adapter"
    # The licenses of what is compiled into the filter ship with it: the .deb's beside its copyright,
    # which names them, the .rpm's as a license file. A section for every runtime jar and the
    # runtime, and jackson-core's embedded parser's notice, which only the jar itself carries.
    if [ "$format" = deb ]; then
        N="$R/usr/share/doc/porelo-message-sluice-filter/THIRD-PARTY-NOTICES"
        C="$R/usr/share/doc/porelo-message-sluice-filter/copyright"
        grep -qF THIRD-PARTY-NOTICES "$C" \
            || {
                echo "::error::the .deb's copyright does not name THIRD-PARTY-NOTICES; it reads:"
                cat "$C"
                exit 1
            }
    else
        N="$R/usr/share/licenses/porelo-message-sluice-filter/THIRD-PARTY-NOTICES"
        L=$(rpm -qp --dbpath "$RUNNER_TEMP/rpmdb" -L filter/dist-rpm/target/*.rpm)
        grep -qxF "${N#"$R"}" <<<"$L" \
            || {
                echo "::error::the .rpm marks no ${N#"$R"} as a license; it marks:"
                echo "$L"
                exit 1
            }
    fi
    test -f "$N" || {
        echo "::error::the .$format holds no ${N#"$R"}; it holds:"
        ls -R "$(dirname "$N")"
        exit 1
    }
    for want in '^com\.fasterxml\.jackson\.core:jackson-annotations:' '^com\.fasterxml\.jackson\.core:jackson-core:' \
        '^com\.fasterxml\.jackson\.core:jackson-databind:' '^org\.jspecify:jspecify:' \
        '^org\.fuin\.porelo:porelo-contracts-base:' '^org\.fuin\.porelo:porelo-contracts-messaging:' \
        '^io\.opentelemetry:opentelemetry-sdk-trace:' '^io\.opentelemetry:opentelemetry-exporter-otlp:' \
        '^GraalVM runtime ' 'Werner Randelshofer'; do
        grep -q "$want" "$N" || {
            echo "::error::${N#"$R"} in the .$format has no line matching '$want'; its sections:"
            grep -A1 '^=====' "$N" | grep -v '^=====\|^--$'
            exit 1
        }
    done
    M="$RUNNER_TEMP/mail-$format"
    mkdir -p "$M"/{incoming,sent} "$M"/filter/{accepted,feedback}
    mkdir -m 700 "$M"/filter/{rejected,error}
    cp filter/app/src/test/resources/fixtures/*.json "$M/incoming/"
    set +e
    env -i PATH=/usr/bin:/bin "$FILTER" --mail "$M" --blocking --stabilityDelayMillis 0
    code=$?
    set -e
    test "$code" -eq 1
    # A fixture's prefix says where it lands (fixtures/README.md), so the expected sets are read from
    # the names rather than counted by hand: a new fixture cannot leave this check behind.
    F=filter/app/src/test/resources/fixtures
    test "$(ls "$F" | grep -c '[.]json$')" -gt 10
    expect() { (cd "$F" && ls $1 2>/dev/null | sort); }
    test "$(ls "$M"/filter/accepted | sort)" = "$(expect 'accept-*.json')"
    test "$(ls "$M"/filter/rejected | sort)" = "$(expect 'detector-*.json envelope-*.json')"
    test "$(ls "$M"/filter/error | grep -v '[.]error[.]txt$' | sort)" = "$(expect 'unprocessable-*.json')"
    test "$(ls "$M"/filter/feedback | wc -l)" -eq "$(ls "$F" | grep -c '[.]json$')"
    test -z "$(ls "$M"/incoming)"
    bash "$here/packaged-describe.sh" "$FILTER" "the .$format"
    test "$(stat -c %a "$FILTER")" = 755
    # Files given to a task: one verdict line per file, in order, nothing a rule matched repeated.
    V="$RUNNER_TEMP/given-$format"
    mkdir -p "$V"
    printf '%s\n' 'Please make the start screen show the task name.' >"$V/prose.md"
    printf '%s\n' 'Here: UEsDBBQAAAAIAGx0Mlt3b3JkL2RvY3VtZW50LnhtbKxVS27bMBC9C8E7RVJ2m9qw ok.' >"$V/payload.md"
    set +e
    env -i PATH=/usr/bin:/bin "$FILTER" --screen "$V/prose.md" --screen "$V/payload.md" >"$V.out"
    code=$?
    set -e
    test "$code" -eq 1 || {
        echo "::error::--screen exited $code"
        cat "$V.out"
        exit 1
    }
    test "$(grep -v '^ ' "$V.out" | sed 's/\t[0-9]*$//')" = "$(printf 'prose.md\tACCEPTED\npayload.md\tREJECTED')" \
        || {
            echo "::error::--screen printed:"
            cat "$V.out"
            exit 1
        }
    if grep -q 'UEsDBBQAAAAIAGx0' "$V.out"; then
        echo "::error::--screen repeated what it refused"
        exit 1
    fi
    # Signed, as Porelo sends it: the signature goes out beside its message, byte for byte;
    # one in the namespace before the rename is refused. Each in its own mailbox run, so the
    # fixtures' counts above stay as they are.
    G=filter/app/src/test/resources/signatures
    S="$RUNNER_TEMP/signed-$format"
    mkdir -p "$S"/{incoming,sent} "$S"/filter/{accepted,feedback}
    mkdir -m 700 "$S"/filter/{rejected,error}
    cp "$F/accept-clean-prose.json" "$S/incoming/new.json"
    cp "$G/porelo-ed25519.sig" "$S/incoming/new.json.sig"
    cp "$F/accept-clean-prose.json" "$S/incoming/old.json"
    cp "$G/old-namespace-ed25519.sig" "$S/incoming/old.json.sig"
    set +e
    env -i PATH=/usr/bin:/bin "$FILTER" --mail "$S" --blocking --stabilityDelayMillis 0
    set -e
    test "$(ls "$S"/filter/accepted | sort | tr '\n' ' ')" = "new.json new.json.sig "
    cmp "$S/filter/accepted/new.json.sig" "$G/porelo-ed25519.sig"
    ls "$S"/filter/error | grep -qx 'old.json'
    grep -rlF 'UNPROCESSABLE/SIGNATURE_UNUSABLE' "$S"/filter/feedback | grep -q .
    test -z "$(ls "$S"/incoming)"
    # A forge's review page passes only when the host names the message inbound.
    I="$RUNNER_TEMP/inbound-$format"
    mkdir -p "$I"/{incoming,sent} "$I"/filter/{accepted,feedback}
    mkdir -m 700 "$I"/filter/{rejected,error}
    cp filter/app/src/test/resources/inbound/accept-forge-page.json "$I/incoming/"
    env -i PATH=/usr/bin:/bin "$FILTER" --mail "$I" --blocking --inbound --stabilityDelayMillis 0
    cmp "$I/filter/accepted/accept-forge-page.json" filter/app/src/test/resources/inbound/accept-forge-page.json
done
