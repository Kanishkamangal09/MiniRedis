package com.miniredis.command;

/**
 * Formats sorted-set scores the way Redis prints them.
 */
final class ScoreFormat {

    private ScoreFormat() {
    }

    /**
     * 10.0 as "10", 2.5 as "2.5", infinity as "inf". The output always parses
     * back to exactly the same double, which the append-only file relies on.
     */
    static String format(double value) {
        if (Double.isInfinite(value)) {
            return value > 0 ? "inf" : "-inf";
        }
        if (value == Math.rint(value) && Math.abs(value) < 1e15) {
            return String.valueOf((long) value);
            // ^ Math.rint rounds to the nearest whole number. If that changes
            //   nothing, the score is whole, so print it without ".0". The size
            //   limit avoids overflowing a long on huge numbers.
        }
        return String.valueOf(value);
    }
}
