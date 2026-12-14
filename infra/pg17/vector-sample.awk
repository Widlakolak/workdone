# LC_ALL=C awk [-v previous=plik] -f vector-sample.awk partia1.tsv partia2.tsv ...
# Na stdout trafiają wyłącznie skróty. Wybór następuje po sprawdzeniu wszystkich partii.
function reject(reason) {
    print "survey.tsv: " reason " (wiersz " NR ")" | "cat >&2"
    failed = 1
    exit 1
}

function digest(value, digits) {
    return length(value) == digits && value ~ /^[0-9a-f]+$/
}

function distance(value) {
    return value ~ /^(0|[1-9][0-9]*)([.][0-9]+)?([eE][+-]?[0-9]+)?$/ && value + 0 <= 2
}

BEGIN {
    FS = "\t"
    minimum[1] = 4
    minimum[0] = 8
    if (previous != "") {
        while ((state = getline hash < previous) > 0) {
            if (!digest(hash, 32)) reject("błędny skrót w pliku poprzednich niezgodności")
            replay[hash] = 1
        }
        if (state < 0) reject("brak dostępu do pliku poprzednich niezgodności")
        close(previous)
    }
}

{
    if (NF != 8 || $1 != "cache" || $2 !~ /^[1-9][0-9]*$/ || $2 + 0 != NR ||
        $3 !~ /^[1-9][0-9]*$/ || $3 + 0 < NR || (NR > 1 && $3 != total))
        reject("nieciągłe partie lub niespójny rozmiar zbioru")
    if (!digest($4, 32) || !digest($5, 64) || seen[$4]++ || binary[$5]++)
        reject("powtórzony lub błędny skrót")
    if ($6 !~ /^(0|[1-9][0-9]*)$/ || !distance($7) ||
        ($8 != "-" && (!distance($8) || $8 + 0 < $7 + 0)))
        reject("błędna liczba trafień lub odległość")
    total = $3
    id[NR] = $4
    nearest[NR] = $7 + 0
    # Przy samym progu decyduje filtr SQL. Kontrola wykrywa sprzeczne dane poza granicą zaokrąglenia.
    hit[NR] = ($6 + 0 > 0)
    if ((hit[NR] && nearest[NR] > 0.05 + 1e-15) || (!hit[NR] && nearest[NR] < 0.05 - 1e-15))
        reject("liczba trafień nie odpowiada odległości")
    group = hit[NR]
    available[group]++
    ordered[group, available[group]] = NR
    if ($8 != "-" && $8 - $7 <= 1e-9) tied[NR] = 1
}

function pick(row,    other, reserve) {
    if (!row || selected[row] || size >= 48) return
    # Przy wielu dawnych niezgodnościach trzeba zachować miejsca dla drugiej grupy.
    other = 1 - hit[row]
    reserve = (available[other] < minimum[other] ? available[other] : minimum[other]) - counts[other]
    if (size + reserve >= 48) return
    selected[row] = 1
    size++
    counts[hit[row]]++
    print id[row]
}

# Do czterech najbliższych przypadków z każdej strony progu i przy zerze.
function closest(kind, target,    round, i, best, gap, best_gap) {
    for (round = 1; round <= 4; round++) {
        best = 0
        for (i = 1; i <= NR; i++) {
            if (selected[i] || hit[i] != kind) continue
            gap = nearest[i] - target
            if (gap < 0) gap = -gap
            if (!best || gap < best_gap) {
                best = i
                best_gap = gap
            }
        }
        if (!best) return
        pick(best)
    }
}

END {
    if (failed) exit 1
    if (!NR) reject("brak danych")
    for (i = 1; i <= NR; i++) if (id[i] in replay) pick(i)
    closest(1, 0.05)
    closest(0, 0.05)
    closest(1, 0)
    for (i = 1; i <= NR && ties < 4; i++) {
        if (tied[i] && !selected[i]) {
            pick(i)
            ties++
        }
    }
    for (i = 1; i <= NR && size < 48; i++) {
        pick(ordered[1, i])
        pick(ordered[0, i])
    }
    status = "partial"
    if (NR == total)
        status = (size >= 32 && counts[1] >= 4 && counts[0] >= 8) ? "coverage_met" : "insufficient"
    printf "surveyed=%d total=%d positives=%d negatives=%d selected=%d selected_positive=%d selected_negative=%d status=%s\n",
        NR, total, available[1], available[0], size, counts[1], counts[0], status | "cat >&2"
}
