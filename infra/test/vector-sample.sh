#!/bin/sh
set -eu
export LC_ALL=C
script=$(CDPATH= cd -P "$(dirname "$0")/../pg17" && pwd)/vector-sample.awk
scratch=$(mktemp -d)
trap 'rm -rf "$scratch"' EXIT
cd "$scratch"

# Najtrudniejsze przypadki występują dopiero pod koniec drugiej partii.
awk 'BEGIN {
    OFS = "\t"
    for (i = 1; i <= 80; i++) {
        hit = i % 2
        d = hit ? "0.025" : "0.5"
        if (i == 73) d = "1e-8"
        if (i == 75) d = "0.049999999"
        if (i == 76) d = "0.050000001"
        print "cache", i, 80, sprintf("%032x", i), sprintf("%064x", i), hit, d, (i == 78 ? d : "-")
    }
}' > all.tsv
sed -n '1,30p' all.tsv > first.tsv
sed -n '31,80p' all.tsv > last.tsv
printf '%032x\n' 80 81 > earlier
awk -v previous=earlier -f "$script" first.tsv last.tsv > ids 2> summary
grep -q 'surveyed=80 total=80 positives=40 negatives=40 selected=48 .*status=coverage_met' summary
test "$(sort -u ids | wc -l)" -eq 48
for id in 73 75 76 78 80; do
    grep -Fxq "$(printf '%032x' "$id")" ids
done
awk -v previous=earlier -f "$script" all.tsv > single 2> single-summary
cmp ids single
cmp summary single-summary

awk -f "$script" first.tsv > partial 2> summary
grep -q 'surveyed=30 total=80 .*status=partial' summary
awk 'BEGIN { FS = OFS = "\t" } { $6 = 0; $7 = "0.5"; print }' all.tsv > empty.tsv
awk -f "$script" empty.tsv > ids 2> summary
grep -q 'positives=0 negatives=80 .*status=insufficient' summary

# Nawet przy dużej liczbie niezgodności trzeba uwzględnić obie grupy.
awk 'BEGIN { FS = OFS = "\t" } NR <= 72 { $6 = 1; $7 = "0.05" } { print }' empty.tsv > skew.tsv
cut -f 4 skew.tsv > earlier
awk -v previous=earlier -f "$script" skew.tsv > ids 2> summary
grep -q 'selected_positive=40 selected_negative=8 status=coverage_met' summary

reject() {
    if awk -f "$script" "$@" > ids 2> summary; then exit 1; fi
    test ! -s ids
}
reject /dev/null
reject last.tsv
reject first.tsv first.tsv
for change in '$2=44' '$3=81' '$4=prev_id' '$5=prev_bin' '$6=-1' '$6=1' '$7="NaN"' '$8=0'; do
    awk 'BEGIN { FS = OFS = "\t" } NR == 40 { '"$change"' } { prev_id=$4; prev_bin=$5; print }' all.tsv > broken.tsv
    reject broken.tsv
done
printf '%s\n' 'Sprawdzono dobór próby, pokrycie i odrzucanie niespójnych partii.'

compare_script=$(dirname "$script")/vector-compare.awk
awk 'BEGIN { FS = OFS = "\t" } NR <= 3 {
    print $1, $4, $5, $6, $7, 1, $4, "-"
}' all.tsv > base.tsv
awk 'BEGIN { FS = OFS = "\t" } NR == 1 { $5 = "0.0250000009" } { print }' base.tsv > near.tsv
awk -f "$compare_script" base.tsv near.tsv | grep -q '^inputs 3 differences 0$'
for change in '$5="0.5000000011"' '$4=1' '$3=$3 "0"' '$2=prev' '$6=2' '$7=prev' 'next'; do
    awk 'BEGIN { FS = OFS = "\t" } NR == 2 { '"$change"' } { prev=$2; print }' base.tsv > changed.tsv
    if awk -f "$compare_script" base.tsv changed.tsv >/dev/null; then exit 1; fi
done
