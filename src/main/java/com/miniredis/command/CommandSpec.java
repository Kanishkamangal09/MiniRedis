package com.miniredis.command;

/**
 * A registered command: the code that runs it, plus whether it changes data.
 *
 * Only commands that change data ("writes") are recorded in the append-only
 * file. GET or LRANGE change nothing, so replaying them would be pointless.
 *
 * @param handler the code that runs the command
 * @param writes  true if the command may change data
 */
record CommandSpec(CommandHandler handler, boolean writes) {

    /** A command that only reads, e.g. GET. */
    static CommandSpec reads(CommandHandler handler) {
        return new CommandSpec(handler, false);
    }

    /** A command that may change data, e.g. SET. */
    static CommandSpec writes(CommandHandler handler) {
        return new CommandSpec(handler, true);
    }
    // ^ Two small factory methods so registrations read like sentences:
    //   "GET", reads(this::get)    "SET", writes(this::set)
}
