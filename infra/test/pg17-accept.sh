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
resource_page_size
expected_page_kib=$page_kib
(
    getconf() { return 127; }
    resource_page_size
    test "$page_kib" = "$expected_page_kib"
)
read_resource_sample

# Use the production parser and decision functions with synthetic /proc samples.
read_resource_sample() {
    values=$(parse_resource_sample "$tmp/meminfo" "$tmp/vmstat" "$tmp/uptime") || return 1
    read -r mem_available swap_total swap_free swap_used swap_in swap_out uptime_cs <<EOF_RESOURCES
$values
EOF_RESOURCES
}
fixture() {
    # RAM, used swap, page-ins, page-outs, uptime, optional total swap.
    total=${6:-24009972}
    printf 'MemAvailable: %s kB\nSwapTotal: %s kB\nSwapFree: %s kB\n' \
        "$1" "$total" "$((total - $2))" > "$tmp/meminfo"
    printf 'pswpin %s\npswpout %s\n' "$3" "$4" > "$tmp/vmstat"
    printf '%s 0.00\n' "$5" > "$tmp/uptime"
}
expect_resource_failure() {
    if "$2" >/dev/null; then fail "Accepted $1"; fi
    [ "$resource_failure" = "$1" ] || fail "Expected $1, got $resource_failure"
}

fixture 2359296 0 0 0 100.00 0
resource_baseline
fixture 1310720 0 0 0 102.00 0
sample >/dev/null
fixture 4046692 264 0 14 100.00
resource_baseline
test "$initial_swap" = 264
fixture 4046692 264 0 14 102.00
sample >/dev/null
fixture 4046692 280 0 18 104.00
sample >/dev/null
fixture 4046692 280 0 18 106.00
sample >/dev/null
# Exactly 4096 KiB growth is permitted even if the absolute usage exceeds 4096.
fixture 4046692 4360 0 19 108.00
sample >/dev/null
fixture 4046692 4364 0 20 110.00
expect_resource_failure excessive-swap-growth sample

fixture 2359296 4096 0 14 100.00
resource_baseline
fixture 2359296 4097 0 14 100.00
expect_resource_failure excessive-initial-swap resource_baseline
fixture 2359295 0 0 14 100.00
expect_resource_failure insufficient-memory resource_baseline

fixture 4046692 264 0 14 100.00
resource_baseline
fixture 1310719 264 0 14 102.00
expect_resource_failure insufficient-memory sample
fixture 4046692 264 1 14 102.00
sample >/dev/null
fixture 4046692 264 1 15 104.00
expect_resource_failure active-swapping sample

# For 4 KiB pages, 384 pages over 1.50 s is exactly 1024 KiB/s.
fixture 4046692 264 0 14 100.00
resource_baseline
page_kib=4
fixture 4046692 264 192 205 101.50
(sample >/dev/null)
fixture 4046692 264 192 206 101.50
expect_resource_failure active-swapping sample
# One quarter as many pages trigger the same limit on a 16 KiB host.
page_kib=16
fixture 4046692 264 48 62 101.50
expect_resource_failure active-swapping sample

fixture 4046692 264 0 13 102.00
expect_resource_failure invalid-resource-sample sample
fixture 4046692 264 0 14 100.00
expect_resource_failure invalid-resource-sample sample
fixture 4046692 264 0 14 99.99
expect_resource_failure invalid-resource-sample sample
fixture 4046692 264 0 14 106.00
(sample >/dev/null)
fixture 4046692 264 0 14 106.01
expect_resource_failure invalid-resource-sample sample
fixture 4046692 264 0 14 102.00 10000
expect_resource_failure invalid-resource-sample sample
fixture 4046692 -1 0 14 102.00
expect_resource_failure invalid-resource-sample sample
fixture 4046692 264 wrong 14 102.00
expect_resource_failure invalid-resource-sample sample
fixture 4046692 264 0 14 102.00
printf 'pswpin 0\n' > "$tmp/vmstat"
expect_resource_failure invalid-resource-sample sample
fixture 4046692 264 0 14 102.00
printf 'pswpout 14\n' >> "$tmp/vmstat"
expect_resource_failure invalid-resource-sample sample
fixture 4046692 264 0 14 102.00
printf 'SwapTotal: 10000 kB\nSwapFree: 10000 kB\n' > "$tmp/meminfo"
expect_resource_failure invalid-resource-sample sample
fixture 4046692 264 0 14 102.00
printf 'MemAvailable: 4046692 MB\nSwapTotal: 0 kB\nSwapFree: 0 kB\n' > "$tmp/meminfo"
expect_resource_failure invalid-resource-sample sample
fixture 4046692 264 0 14 102.00
printf 'unknown 0.00\n' > "$tmp/uptime"
expect_resource_failure invalid-resource-sample sample
rm "$tmp/uptime"
expect_resource_failure invalid-resource-sample sample 2>/dev/null

fixture 4046692 264 0 14 102.00
touch "$trial/STOP"
expect_resource_failure manual-stop sample
rm "$trial/STOP"
# Reach the deadline with a valid interval since the last sample.
previous_uptime=99800
fixture 4046692 264 0 14 999.99
sample >/dev/null
fixture 4046692 264 0 14 1000.00
expect_resource_failure timeout sample
# Unwritable host evidence must stop the run, even with valid counters.
mv "$trial/host" "$trial/host.previous"
mkdir "$trial/host"
fixture 4046692 264 0 14 1000.00
expect_resource_failure invalid-resource-sample sample 2>/dev/null
rmdir "$trial/host"
echo 'PASS acceptance resource monitoring'
for name in server extensions flyway dimensions indexes role v19_v24 offers cache; do
    printf '%s\tt\n' "$name"
done > "$tmp/checks"
printf 'catalog\t%064d\n' 0 >> "$tmp/checks"
check_rows "$tmp/checks" >/dev/null
for name in extensions flyway indexes; do
    sed "/^$name/s/t$/f/" "$tmp/checks" > "$tmp/bad"
    reject "FAIL $name" check_rows "$tmp/bad"
done
# Exercise the watcher and interruption trap in a child shell, including foreign IDs.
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
    sleep() { :; }
    touch "$trial/STOP"
    monitor &
    watcher=$!
    wait "$watcher"
' sh "$here" "$tmp" "$source_id" "$target_id" "$app" 2>"$tmp/trap.log"; then fail interrupt; fi
test "$(cat "$tmp/stops")" = "$app"
grep -Fxq 'FAIL manual-stop' "$tmp/results"
grep -Fxq 'FAIL interrupt' "$tmp/results"
echo 'PASS acceptance guards'
