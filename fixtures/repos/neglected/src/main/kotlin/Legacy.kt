// Written in a hurry years ago and never touched since: one function does the whole import.

fun importEverything(rows: List<String>): Int {
    var total = 0
    for (row in rows) {
        if (row.startsWith("k1")) {
            total += 1
        }
        if (row.startsWith("k2")) {
            total += 2
        }
        if (row.startsWith("k3")) {
            total += 3
        }
        if (row.startsWith("k4")) {
            total += 4
        }
        if (row.startsWith("k5")) {
            total += 5
        }
        if (row.startsWith("k6")) {
            total += 6
        }
        if (row.startsWith("k7")) {
            total += 7
        }
        if (row.startsWith("k8")) {
            total += 8
        }
        if (row.startsWith("k9")) {
            total += 9
        }
        if (row.startsWith("k10")) {
            total += 10
        }
        if (row.startsWith("k11")) {
            total += 11
        }
        if (row.startsWith("k12")) {
            total += 12
        }
        if (row.startsWith("k13")) {
            total += 13
        }
        if (row.startsWith("k14")) {
            total += 14
        }
        if (row.startsWith("k15")) {
            total += 15
        }
        if (row.startsWith("k16")) {
            total += 16
        }
        if (row.startsWith("k17")) {
            total += 17
        }
        if (row.startsWith("k18")) {
            total += 18
        }
        if (row.startsWith("k19")) {
            total += 19
        }
        if (row.startsWith("k20")) {
            total += 20
        }
        if (row.startsWith("k21")) {
            total += 21
        }
        if (row.startsWith("k22")) {
            total += 22
        }
        if (row.startsWith("k23")) {
            total += 23
        }
        if (row.startsWith("k24")) {
            total += 24
        }
        if (row.startsWith("k25")) {
            total += 25
        }
        if (row.startsWith("k26")) {
            total += 26
        }
        if (row.startsWith("k27")) {
            total += 27
        }
        if (row.startsWith("k28")) {
            total += 28
        }
        if (row.startsWith("k29")) {
            total += 29
        }
        if (row.startsWith("k30")) {
            total += 30
        }
        if (row.startsWith("k31")) {
            total += 31
        }
        if (row.startsWith("k32")) {
            total += 32
        }
        if (row.startsWith("k33")) {
            total += 33
        }
        if (row.startsWith("k34")) {
            total += 34
        }
    }
    return total
}

fun describe(total: Int): String = if (total > 100) "large" else "small"

fun double(value: Int): Int {
    return value * 2
}
