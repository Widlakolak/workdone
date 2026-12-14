# Porównanie dwóch baseline.tsv. Wartości graniczne filtra rozstrzyga PostgreSQL.
BEGIN {
    FS = "\t"
    if (ARGC != 3 || ARGV[1] == ARGV[2]) exit 2
}

function reject(message) {
    print message, FILENAME, FNR
    failed = 1
    exit 2
}

{
    if (NF != 8 || $1 !~ /^(stored|cache)$/ || length($2) != 32 || length($3) != 64 ||
        $4 !~ /^[0-9]+$/ || $5 !~ /^[0-9]+([.][0-9]+)?([eE][+-]?[0-9]+)?$/ ||
        $5 + 0 > 2 || $6 !~ /^[1-9][0-9]*$/ || length($7) != 32)
        reject("Niewłaściwy format")
    key = $1 "/" $2
    if (seen[FILENAME, key]++) reject("Powtórzone wejście")
    if (FILENAME == ARGV[1]) {
        binary[key] = $3
        eligible[key] = $4
        nearest[key] = $5
        ties[key] = $6 "/" $7
        next
    }
    if (!(key in binary) || ("x" binary[key]) != ("x" $3)) reject("Inny zbiór wejść")
    delta = $5 - nearest[key]
    if (delta < 0) delta = -delta
    if ($4 != eligible[key] || delta > 1e-9 || ties[key] != ($6 "/" $7)) {
        print key, "eligible", eligible[key], $4, "delta", delta, "ties", ties[key], $6 "/" $7
        differences++
    }
    delete binary[key]
    matched++
}

END {
    if (failed || !matched) exit 2
    for (key in binary) reject("Brak wejścia " key)
    print "inputs", matched, "differences", differences + 0
    if (differences) exit 1
}
