package com.miniredis.command;

/**
 * Argument checking and parsing shared by every command group, so all
 * commands report errors with the same wording.
 */
final class Args {

    private Args() {
    }

    /** Fails unless the command has exactly {@code expected} arguments. */
    static void exactly(Command command, int expected) {
        if (command.argCount() != expected) {
            throw wrongCount(command, "" + expected);
        }
    }

    /** Fails unless the command has at least {@code minimum} arguments. */
    static void atLeast(Command command, int minimum) {
        if (command.argCount() < minimum) {
            throw wrongCount(command, "at least " + minimum);
        }
    }

    private static CommandException wrongCount(Command command, String expected) {
        return new CommandException("wrong number of arguments for '" + command.name()
                + "' (expected " + expected + ", got " + command.argCount() + ")");
        // ^ Returns the exception instead of throwing it, so callers write
        //   "throw wrongCount(...)". That keeps the compiler aware that the
        //   caller stops there.
    }

    /** Parses any whole number, e.g. a list index like -1. */
    static long parseLong(String text) {
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException e) {
            throw new CommandException("value is not an integer or out of range");
        }
    }

    /** Parses a whole number that must be greater than zero, e.g. a TTL. */
    static long parsePositiveLong(String text) {
        long value = parseLong(text);
        if (value <= 0) {
            throw new CommandException("invalid expire time, must be > 0");
        }
        return value;
    }

    /**
     * Parses a sorted-set score. Accepts decimals ("2.5") and, like Redis,
     * "inf", "+inf" and "-inf". Rejects "NaN" (not a number), which cannot be
     * ordered and would break the sorted set.
     */
    static double parseScore(String text) {
        switch (text.toLowerCase()) {
            case "inf", "+inf" -> {
                return Double.POSITIVE_INFINITY;
            }
            case "-inf" -> {
                return Double.NEGATIVE_INFINITY;
            }
            default -> {
                // fall through to normal parsing below
            }
        }
        double value;
        try {
            value = Double.parseDouble(text);
        } catch (NumberFormatException e) {
            throw new CommandException("value is not a valid float");
        }
        if (Double.isNaN(value)) {
            throw new CommandException("value is not a valid float");
        }
        return value;
    }
}
