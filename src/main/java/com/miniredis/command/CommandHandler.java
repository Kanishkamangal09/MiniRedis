package com.miniredis.command;

import com.miniredis.protocol.Reply;

/**
 * The code that runs one command, e.g. LPUSH.
 *
 * It is a FUNCTIONAL INTERFACE: an interface with exactly one abstract method.
 * That means any lambda or method reference with the matching shape
 * (takes a Command, returns a Reply) can be used wherever a CommandHandler is
 * expected. So in ListCommands, {@code this::lpush} IS a CommandHandler.
 */
@FunctionalInterface
// ^ Optional annotation. It asks the compiler to check that the interface
//   really has exactly one abstract method, and documents the intent.
interface CommandHandler {

    /**
     * @param command the parsed command; its name is already known to match
     * @return the typed reply (since Phase 8; it was a String before)
     * @throws CommandException for bad arguments
     */
    Reply handle(Command command);
}
