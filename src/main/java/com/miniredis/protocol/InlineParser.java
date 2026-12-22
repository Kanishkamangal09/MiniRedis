package com.miniredis.protocol;

import java.util.ArrayList;
import java.util.List;

/**
 * Splits a typed command line into words, for "inline" commands: what a person
 * types into netcat or telnet, e.g. {@code SET greeting "hello world"}.
 *
 * Rules (a simplified version of Redis's own):
 * <ul>
 *   <li>Words are separated by spaces or tabs.</li>
 *   <li>Double quotes group words: {@code "hello world"} is ONE word.</li>
 *   <li>Inside quotes, a backslash escapes: \" \\ \n \r \t.</li>
 *   <li>An unclosed quote is an error.</li>
 * </ul>
 * Real clients like redis-cli do not use this format; they send RESP arrays,
 * where every word's length is given and no quoting is ever needed.
 */
public final class InlineParser {

    private InlineParser() {
    }

    /**
     * @return the words, or an empty list for a blank line
     * @throws ProtocolException on an unclosed quote
     */
    public static List<String> tokenize(String line) {
        List<String> words = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inWord = false;
        boolean inQuotes = false;

        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (inQuotes) {
                if (c == '\\' && i + 1 < line.length()) {
                    i++;
                    // ^ Consume the backslash; the NEXT character says what to add.
                    char next = line.charAt(i);
                    current.append(switch (next) {
                        case 'n' -> '\n';
                        case 'r' -> '\r';
                        case 't' -> '\t';
                        default -> next;
                        // ^ \" gives ", \\ gives \, anything else is kept as-is.
                    });
                } else if (c == '"') {
                    inQuotes = false;
                } else {
                    current.append(c);
                }
            } else if (c == '"') {
                inQuotes = true;
                inWord = true;
                // ^ inWord is set even for "" so an empty quoted string still
                //   counts as a (empty) word.
            } else if (c == ' ' || c == '\t') {
                if (inWord) {
                    words.add(current.toString());
                    current.setLength(0);
                    // ^ setLength(0) empties a StringBuilder for reuse.
                    inWord = false;
                }
            } else {
                current.append(c);
                inWord = true;
            }
        }
        if (inQuotes) {
            throw new ProtocolException("unbalanced quotes in request");
        }
        if (inWord) {
            words.add(current.toString());
        }
        return words;
    }
}
