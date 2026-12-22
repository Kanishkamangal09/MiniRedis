package com.miniredis.command;

import com.miniredis.protocol.InlineParser;
import com.miniredis.protocol.ProtocolException;

import java.util.List;
import java.util.Locale;

/**
 * Turns the words of a client request into a {@link Command}.
 *
 * Since Phase 8 the words usually come ready-made from a RESP array (see
 * RespReader), so this class mostly just separates the name from the
 * arguments. {@link #parse(String)} still accepts a typed line, which is how
 * tests and inline (netcat) commands arrive.
 */
public final class CommandParser {

    private CommandParser() {
    }

    /**
     * Builds a Command from words, e.g. [set, name, alice].
     *
     * <ul>
     *   <li>The command name is upper-cased: set, Set and SET are the same.</li>
     *   <li>Arguments keep their exact content: values are user data.</li>
     * </ul>
     *
     * @throws CommandException if there are no words
     */
    public static Command fromWords(List<String> words) {
        if (words == null || words.isEmpty()) {
            throw new CommandException("empty command");
        }
        String name = words.get(0).toUpperCase(Locale.ROOT);
        // ^ Locale.ROOT means "no language-specific rules". Plain toUpperCase()
        //   uses the computer's language setting, and in Turkish "i" becomes
        //   a dotted capital "İ", so "ping" would become "PİNG" and fail to
        //   match. A classic, real-world bug.
        List<String> args = List.copyOf(words.subList(1, words.size()));
        // ^ List.copyOf makes an immutable copy, so nobody can change the
        //   arguments behind the command's back.
        return new Command(name, args);
    }

    /**
     * Parses a typed line such as {@code set greeting "hello world"}.
     * Words are split on whitespace; double quotes group words (see
     * {@link InlineParser}).
     *
     * @param line the raw text
     * @return the parsed command
     * @throws CommandException if the line is blank or has an unclosed quote
     */
    public static Command parse(String line) {
        if (line == null) {
            throw new CommandException("empty command");
        }
        try {
            return fromWords(InlineParser.tokenize(line));
        } catch (ProtocolException e) {
            throw new CommandException("Protocol error: " + e.getMessage());
        }
    }
}
