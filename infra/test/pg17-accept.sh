#!/bin/sh
# Offline guard tests. No daemon and no user configuration.
set -eu
here=$(CDPATH= cd -P "$(dirname "$0")/../pg17" && pwd)
. "$here/accept.sh"
fail() { echo "$*" >&2; exit 1; }
reject() {
    expected=$1
    shift
    if ( "$@" ) >"$tmp/error" 2>&1; then fail "Accepted $expected"; fi
    grep -Fq "$expected" "$tmp/error" || fail "Wrong refusal for $expected"
}
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
source_id=$(printf '%064d' 1)
target_id=$(printf '%064d' 2)
app=$(printf '%064d' 3)
tag=fixture
trial=$tmp
backend=$app_id
facts="$app_id container:copy 0 false false 640 640 1"
mounts='bind xml /offline.xml false'
actual_image="$app_id/linux/amd64/$revision"
inspect() {
    case "$2" in
        *Labels*) echo "$1/$tag" ;;
        *Mounts*) echo "$mounts" ;;
        *Running*) echo true ;;
        *Health*) echo unhealthy ;;
        *) echo "$facts" ;;
    esac
}
d() {
    case "$1" in
        image) echo "$actual_image" ;;
        stop) echo "$4" >> "$tmp/stops" ;;
        *) fail 'Unexpected Docker command' ;;
    esac
}
check_image
actual_image=other
reject 'Wrong backend' check_image
test_guard() { guard "$1" "$app_id" container:copy 640 1 'bind xml /offline.xml false'; }
test_guard "$app"
reject 'identity mismatch' test_guard "$source_id"
reject 'identity mismatch' test_guard "$target_id"
facts="$app_id bridge 0 false false 640 640 1"
reject 'isolation' test_guard "$app"
facts="$app_id container:copy 1 false false 640 640 1"
reject 'isolation' test_guard "$app"
facts="$app_id container:copy 0 false false 640 640 1"
mounts='bind profile /offline.xml true'
reject 'Unexpected mount' test_guard "$app"
reject 'Health failed' health
memory() { printf 'MemAvailable: %s\nSwapFree: %s\nSwapTotal: 10\n' "$1" "$2" | memory_check 1310720 >/dev/null; }
memory 1310720 10
if memory 1310719 10 || memory 1400000 9; then fail 'RAM/swap'; fi
for name in server extensions flyway dimensions indexes role v19_v24 offers cache; do
    printf '%s\tt\n' "$name"
done > "$tmp/checks"
printf 'catalog\t%064d\n' 0 >> "$tmp/checks"
check_rows "$tmp/checks" >/dev/null
for name in extensions flyway indexes; do
    sed "/^$name/s/t$/f/" "$tmp/checks" > "$tmp/bad"
    reject "FAIL $name" check_rows "$tmp/bad"
done
# Exercise the actual interruption trap in a child shell, including foreign IDs.
if sh -c '
    set -eu
    . "$1/accept.sh"
    trial=$2
    source_id=$3
    target_id=$4
    app=$5
    pg=$source_id
    copier=$target_id
    phase=interrupt
    tag=fixture
    inspect() {
        case "$2" in
            *Labels*) echo "$1/$tag" ;;
            *Running*) if [ -f "$trial/stops" ]; then echo false; else echo true; fi ;;
        esac
    }
    d() { echo "$4" >> "$trial/stops"; }
    finish() { :; }
    trap end_accept EXIT
    trap "exit 1" TERM
    kill -TERM "$$"
' sh "$here" "$tmp" "$source_id" "$target_id" "$app" 2>"$tmp/trap.log"; then fail interrupt; fi
test "$(cat "$tmp/stops")" = "$app"
grep -Fxq 'FAIL interrupt' "$tmp/results"
echo 'PASS acceptance guards'
