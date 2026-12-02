set -euo pipefail
export LC_ALL=C
export PATH=/usr/sbin:/usr/bin:/sbin:/bin:/usr/local/sbin:/usr/local/bin
umask 077

operation=$1
engine=$2
target=$3
shift 3

if [[ $operation == tunnel ]]; then
    [[ $target =~ ^wg[0-9a-f]{10}$ ]] || exit 2
    dns_servers=()
    while (( $# )) && [[ $1 != -- ]]; do
        dns_servers+=("$1")
        shift
    done
    if (( $# )); then shift; fi
    dns_domains=("$@")
    workspace_root=/run
    if [[ ${engine##*/} == wg-quick && -d /etc/wireguard ]] &&
        { [[ -f /etc/apparmor.d/wg-quick ]] ||
            grep -Fxq 'wg-quick (enforce)' /sys/kernel/security/apparmor/profiles 2>/dev/null; }; then
        # Look for the on-disk policy too because a network namespace may hide securityfs.
        workspace_root=/etc/wireguard
    fi
    workspace=$(mktemp -d "$workspace_root/whitegame.XXXXXXXX")
    config="$workspace/$target.conf"
    connected=0
    cleanup() {
        local result=$?
        trap - EXIT
        if (( connected )); then
            "$engine" down "$config" >&2 || result=1
        fi
        rm -f -- "$config"
        rmdir -- "$workspace"
        exit "$result"
    }
    trap cleanup EXIT
    trap 'exit 1' HUP INT TERM
    IFS= read -r payload
    printf '%s' "$payload" | base64 --decode > "$config"
    resolved=
    if (( ${#dns_servers[@]} || ${#dns_domains[@]} )) &&
        candidate=$(command -v resolvectl) && "$candidate" status >/dev/null 2>&1; then
        resolved=$candidate
        # The generated config has a single DNS line. Keep it for resolvconf on
        # distributions without systemd-resolved.
        sed -i '/^DNS = /d' -- "$config"
    fi
    "$engine" up "$config" >&2
    connected=1
    if [[ $workspace_root != /run ]]; then
        # wg-quick down needs the link and routing options, but no key material.
        sed -i -E '/^(PrivateKey|PresharedKey) = /d' -- "$config"
    fi
    if [[ -n $resolved ]]; then
        # Wait for systemd-resolved to learn about the new kernel link.
        for ((attempt = 0; attempt < 30; attempt++)); do
            if "$resolved" -- dns "$target" >/dev/null 2>&1; then break; fi
            sleep 0.1
        done
        if (( ${#dns_domains[@]} )); then
            "$resolved" -- default-route "$target" no >&2
            "$resolved" -- domain "$target" "${dns_domains[@]}" >&2
        else
            "$resolved" -- domain "$target" '~.' >&2
        fi
        if (( ${#dns_servers[@]} )); then
            "$resolved" -- dns "$target" "${dns_servers[@]}" >&2
        fi
    fi
elif [[ $operation == proxy ]]; then
    [[ $EUID != 0 && $engine == /* && $target =~ ^[1-9][0-9]{0,4}$ && $target -le 65535 ]] || exit 2
    socket_status=$1
    IFS= read -r payload
    printf '%s' "$payload" | base64 --decode | (
        cd -- "${engine%/*}"
        exec "$engine" run -config stdin: -format json
    ) >&2 &
    core=$!
    cleanup() {
        local result=$?
        trap - EXIT
        if kill "$core" 2>/dev/null; then
            for ((wait_step = 0; wait_step < 20; wait_step++)); do
                if ! kill -0 "$core" 2>/dev/null; then break; fi
                sleep 0.1
            done
            kill -KILL "$core" 2>/dev/null || true
        fi
        wait "$core" 2>/dev/null || true
        exit "$result"
    }
    trap cleanup EXIT
    trap 'exit 1' HUP INT TERM
    ready=0
    for ((attempt = 0; attempt < 50; attempt++)); do
        kill -0 "$core" 2>/dev/null || break
        if "$socket_status" -Hlnpt "sport = :$target" |
            grep -F "127.0.0.1:$target " | grep -Fq "pid=$core,"; then
            ready=1
            break
        fi
        sleep 0.1
    done
    (( ready ))
    printf 'READY\n'
    while kill -0 "$core" 2>/dev/null; do
        if IFS= read -r -t 1 _; then exit 0; else result=$?; fi
        if (( result <= 128 )); then exit 0; fi
    done
    exit 1
elif [[ $operation == dns ]]; then
    [[ $target =~ ^[a-zA-Z0-9][a-zA-Z0-9_.-]{0,14}$ ]] || exit 2
    current_dns() { "$engine" dns "$target" | sed 's/^[^:]*:[[:space:]]*//'; }
    baseline=$(current_dns)
    applied="$*"
    cleanup() {
        local result=$? current
        local -a original
        trap - EXIT
        if ! current=$(current_dns); then
            result=1
        elif [[ $current == "$applied" && $current != "$baseline" ]]; then
            if [[ -n $baseline ]]; then
                read -r -a original <<< "$baseline"
                "$engine" dns "$target" "${original[@]}" >&2 || result=1
            else
                "$engine" dns "$target" "" >&2 || result=1
            fi
            if ! current=$(current_dns) || [[ $current != "$baseline" ]]; then
                result=1
            fi
        fi
        exit "$result"
    }
    trap cleanup EXIT
    trap 'exit 1' HUP INT TERM
    dns_result=0
    "$engine" dns "$target" "$@" >&2 || dns_result=$?
    current=$(current_dns) || exit 1
    applied=$current
    (( dns_result == 0 )) || exit "$dns_result"
elif [[ $operation == share ]]; then
    # Console SharePoint: route a LAN interface's clients out through the tunnel with NAT.
    # $engine is iptables, $target the tunnel interface, $1 the interface consoles are on.
    [[ $target =~ ^wg[0-9a-f]{10}$ ]] || exit 2
    lan=${1-}
    [[ $lan =~ ^[a-zA-Z0-9][a-zA-Z0-9_.-]{0,14}$ && $lan != "$target" ]] || exit 2
    forward=${WHITEGAME_FORWARD_FILE:-/proc/sys/net/ipv4/ip_forward}
    previous=$(< "$forward")
    tag="whitegame-share-$target"
    rules=(
        "FORWARD -i $lan -o $target -m comment --comment $tag -j ACCEPT"
        "FORWARD -i $target -o $lan -m conntrack --ctstate RELATED,ESTABLISHED -m comment --comment $tag -j ACCEPT"
        "POSTROUTING -t nat -o $target -m comment --comment $tag -j MASQUERADE"
    )
    added=()
    enabled=0
    cleanup() {
        local result=$? spec
        local -a args
        trap - EXIT
        for spec in "${added[@]}"; do
            read -r -a args <<< "$spec"
            "$engine" -w -D "${args[@]}" >&2 || result=1
        done
        # Only undo forwarding this session turned on, and only if nothing changed it since.
        if (( enabled )) && [[ $(< "$forward") == 1 ]]; then
            printf '%s\n' "$previous" > "$forward" || result=1
        fi
        exit "$result"
    }
    trap cleanup EXIT
    trap 'exit 1' HUP INT TERM
    for spec in "${rules[@]}"; do
        read -r -a args <<< "$spec"
        "$engine" -w -A "${args[@]}" >&2
        added+=("$spec")
    done
    if [[ $previous != 1 ]]; then
        printf '1\n' > "$forward"
        enabled=1
    fi
else
    exit 2
fi

printf 'READY\n'
# EOF means the desktop closed or its process exited.
IFS= read -r _ || true
