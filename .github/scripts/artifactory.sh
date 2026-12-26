# shellcheck shell=bash
# Artifactory over its REST interface, sourced by the Build's publish and index steps: curl alone, so no downloaded
# tool runs beside the token. The upload needs JF_URL, the platform's https address, and JF_ACCESS_TOKEN, which reaches
# curl as its config on standard input, so neither a file nor a command line holds it; a read sends no token, as an
# installer would. A failure says what the service answered: its HTTP status, its error status and message, the
# Retry-After it gave, or curl's exit status and reason when nothing answered, the token left out.

. "${BASH_SOURCE[0]%/*}/../actions/porelo-fetch/pinned.sh" || return 1

# Every line about an answer passes here, so the token is never among them.
artifactory_say() { # <line>
    local line=$1
    [ -z "${JF_ACCESS_TOKEN:-}" ] || line=${line//"$JF_ACCESS_TOKEN"/***}
    printf '%s\n' "$line" >&2
}

# What the service sent, held to one printable line of at most 300 characters, so it can start no workflow command.
artifactory_plain() { # <text>
    printf '%s' "$1" | tr -cd '[:print:]' | cut -c1-300
}

# The answer in one line: Artifactory's error is read from its JSON body with sed, one field per line or all in one.
artifactory_answer() { # <HTTP status> <curl exit> <Retry-After> <curl's reason> <body file>
    local code='' message=''
    if [ "$1" = 000 ]; then
        printf 'no answer, curl exit %s: %s' "$2" "$(artifactory_plain "$4")"
        return 0
    fi
    if [ "$2" != 0 ]; then
        printf 'HTTP %s, broken off with curl exit %s: %s' "$1" "$2" "$(artifactory_plain "$4")"
        return 0
    fi
    # The first match only, read to the end, so no pipe closes early under pipefail; an answer without a body has none.
    if [ -s "$5" ]; then
        code=$(sed -n 's/.*"status" *: *\([0-9][0-9]*\).*/\1/p' "$5" | sed -n 1p)
        message=$(artifactory_plain "$(sed -n 's/.*"message" *: *"\([^"]*\)".*/\1/p' "$5" | sed -n 1p)")
    fi
    printf 'HTTP %s' "$1"
    [ -z "$code$message" ] || printf ', Artifactory %s: %s' "${code:-?}" "$message"
    [ -z "$3" ] || printf ', Retry-After %s' "$(artifactory_plain "$3")"
}

# One call, run by pinned_retry: prints the HTTP status. Done on a 2xx that came whole, and final on any other answer
# but a 429 or a 5xx, both with 0 so pinned_retry stops; a 429, a 5xx, a transfer broken off or no answer at all is
# tried again (1), after a warning naming it. The answer is kept beside the body, in <body file>.answer, for the
# caller's error. curl ends its own call 10 s before pinned_retry would, so it can still say why.
artifactory_call() { # <what> <body file> --token|--anonymous <curl argument>...
    local what=$1 body=$2 auth=$3 out status exit retry reason most=${ARTIFACTORY_ATTEMPT:-120}
    [ "$most" -le 20 ] || most=$((most - 10))
    local -a curl_args=(-s --proto '=https' --connect-timeout 30 --speed-limit 1024 --speed-time 60
        --max-time "$most" -o "$body"
        -w '%{http_code} %{exitcode} %header{retry-after}\n%{errormsg}')
    shift 3
    rm -f "$body.answer"
    if [ "$auth" = --token ]; then
        out=$(printf 'header = "Authorization: Bearer %s"\n' "$JF_ACCESS_TOKEN" | curl "${curl_args[@]}" -K - "$@") \
            || true
    else
        # Anonymous, so Artifactory's redirect to where it serves the file is followed.
        out=$(curl "${curl_args[@]}" -L "$@") || true
    fi
    read -r status exit retry <<< "${out%%$'\n'*}"
    reason=${out#*$'\n'}
    [ "$reason" != "$out" ] || reason=
    status=${status:-000}
    exit=${exit:-?}
    if [ "$exit" = 0 ]; then
        case $status in
            2??)
                echo "$status"
                return 0
                ;;
        esac
    fi
    artifactory_answer "$status" "$exit" "${retry:-}" "$reason" "$body" > "$body.answer"
    [ "$exit" = 0 ] || [ "$status" = 000 ] || status="$status-broken"
    case $status in
        429 | 5?? | 000 | *-broken)
            artifactory_say "::warning::$what: $(cat "$body.answer")"
            return 1
            ;;
    esac
    echo "$status"
}

# Both checksums go with the file and Artifactory checks the bytes against them; assigned first, so one that cannot be
# computed stops here instead of sending an empty header, which curl drops. Only a 2xx is an upload: a redirect is not
# followed, so the token stays with this host. A second PUT of the same bytes to the same path changes nothing more,
# so a 429, a 5xx or no answer is tried again; any other answer ends the upload at once.
artifactory_put() { # <file> <repository folder, ending in /> [<properties>]
    local sha1 sha256 name status body form='^[A-Za-z0-9._~+/=-]{1,4096}$' LC_ALL=C
    # The whole value, not line by line: a quote, a backslash or a second line would change curl's config.
    if [[ ! ${JF_ACCESS_TOKEN:-} =~ $form ]]; then
        echo "::error::JF_ACCESS_TOKEN holds a character an Artifactory token never has, or is empty or over 4096" \
            "characters; nothing was uploaded" >&2
        return 1
    fi
    sha1=$(sha1sum "$1" | cut -d' ' -f1) && [ -n "$sha1" ] || return 1
    sha256=$(sha256sum "$1" | cut -d' ' -f1) && [ -n "$sha256" ] || return 1
    name=$(basename "$1")
    body=$(mktemp "${RUNNER_TEMP:-${TMPDIR:-/tmp}}/artifactory.XXXXXX") || return 1
    echo "  put   $2$name"
    if ! status=$(pinned_retry --attempt "${ARTIFACTORY_ATTEMPT:-120}" "the upload of $name" \
        artifactory_call "the upload of $name" "$body" --token -T "$1" \
        -H "X-Checksum-Sha1: $sha1" -H "X-Checksum-Sha256: $sha256" \
        "${JF_URL%/}/artifactory/$2$name${3:+;$3}"); then
        artifactory_say "::error::the upload of $name failed: $(cat "$body.answer" 2> /dev/null)"
        rm -f "$body" "$body.answer"
        return 1
    fi
    case $status in
        2??) ;;
        *)
            artifactory_say "::error::Artifactory refused the upload of $name: $(cat "$body.answer" 2> /dev/null)"
            rm -f "$body" "$body.answer"
            return 1
            ;;
    esac
    rm -f "$body" "$body.answer"
}

# The repository folder a package lies in, the one place that says it for the upload and for what asks after it.
package_target() { # <.deb or .rpm> <channel>
    local name
    case $1 in
        *.deb)
            name=$(dpkg-deb -f "$1" Package) && [ -n "$name" ] || return 1
            echo "porelo-dist-deb/pool/main/p/$name/"
            ;;
        *.rpm) echo "porelo-dist-rpm/$2/" ;;
        *)
            echo "::error::$1 is neither a .deb nor a .rpm" >&2
            return 1
            ;;
    esac
}

# A file read anonymously into <file>: 0 when read; 2 when it is not there (a 404) and --missing-ok says that is no
# failure; 1 otherwise, after an error naming the answer.
artifactory_get() { # <what> <url> <file> [--missing-ok]
    local status
    if ! status=$(pinned_retry --attempt "${ARTIFACTORY_ATTEMPT:-120}" "$1" \
        artifactory_call "$1" "$3" --anonymous "$2"); then
        artifactory_say "::error::$1 could not be read: $(cat "$3.answer" 2> /dev/null)"
        rm -f "$3.answer"
        return 1
    fi
    case $status in
        2??) return 0 ;;
        404)
            if [ "${4:-}" = --missing-ok ]; then
                rm -f "$3.answer"
                return 2
            fi
            ;;
    esac
    artifactory_say "::error::$1 could not be read: $(cat "$3.answer" 2> /dev/null)"
    rm -f "$3.answer"
    return 1
}
