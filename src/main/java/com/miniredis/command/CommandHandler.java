package com.miniredis.command;

/**
 * The code that runs one command, e.g. LPUSH.
 *
 * It is a FUNCTIONAL INTERFACE: an interface with exactly one abstract method.
 * That means any lambda or method reference with the matching shape
 * (takes a Command, returns a String) can be used wherever a CommandHandler is
 * expected. So in ListCommands, {@code this::lpush} IS a CommandHandler.
 */
@FunctionalInterface
// ^ Optional annotation. It asks the compiler to check that the interface
//   really has exactly one abstract method, and documents the intent.
interface CommandHandler {

    /**
     * @param command the parsed command; its name is already known to match
     * @return the reply text
     * @throws CommandException for bad arguments
     */
    String handle(Command command);
}
