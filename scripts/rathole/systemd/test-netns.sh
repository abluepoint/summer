#!/bin/bash
# Run the real guard with shell functions in place of Docker and /proc reads.
set -eu
cd "$(dirname "$0")"
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT

docker() {
    case "$1" in
        inspect)
            if [[ ${!#} == relay-id ]]; then echo 33; return; fi
            [[ $scenario != inspect-failed ]] || return 1
            echo "backend-id summer/summer-manage-server running 11 $mock_health summer_backend"
            echo "relay-id $mock_label $mock_state 22 none $mock_network"
            ;;
        restart)
            [[ "$*" == "restart --time 10 relay-id" ]] || return 99
            echo "$*" >> "$tmp/calls"
            ;;
        *) return 99 ;;
    esac
}

readlink() {
    case "$1" in
        /proc/11/ns/net) echo 'net:[1]' ;;
        /proc/22/ns/net) [[ $scenario != missing-pid ]] || return 1; echo "$mock_before" ;;
        /proc/33/ns/net) echo "$mock_after" ;;
        *) return 99 ;;
    esac
}

sleep() {
    if [[ $scenario == changing ]]; then mock_state=exited; fi
}

for scenario in shared split unhealthy paused stopped wrong-project other-backend independent changing inspect-failed missing-pid failed-rejoin; do
    : > "$tmp/calls"
    mock_before='net:[2]' mock_after='net:[1]' mock_health=healthy mock_state=running
    mock_label=summer/rathole-message mock_network=container:backend-id
    expected=0 calls=0
    case "$scenario" in
        shared) mock_before=$mock_after ;;
        split) calls=1 ;;
        unhealthy) mock_health=unhealthy ;;
        paused|stopped) mock_state=$scenario ;;
        wrong-project) mock_label=other/rathole-message ;;
        other-backend) mock_network=container:other ;;
        independent) mock_network=bridge ;;
        inspect-failed|missing-pid) expected=1 ;;
        failed-rejoin) calls=1; expected=1; mock_after=$mock_before ;;
    esac
    set +e
    (source ./summer-rathole-netns) >"$tmp/out" 2>&1
    result=$?
    set -e
    if [[ $result != "$expected" || $(wc -l < "$tmp/calls") -ne $calls ]]; then
        echo "FAIL $scenario (exit $result, expected $expected)" >&2
        cat "$tmp/out" >&2
        exit 1
    fi
    echo "PASS $scenario"
done
