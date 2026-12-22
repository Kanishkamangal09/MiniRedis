package com.miniredis.protocol;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class InlineParserTest {

    @Test
    void splitsOnWhitespace() {
        assertEquals(List.of("SET", "a", "b"), InlineParser.tokenize("  SET \t a   b "));
    }

    @Test
    void quotesGroupWords() {
        assertEquals(List.of("SET", "k", "hello world"), InlineParser.tokenize("SET k \"hello world\""));
    }

    @Test
    void escapesInsideQuotes() {
        assertEquals(List.of("say \"hi\"\n\\"), InlineParser.tokenize("\"say \\\"hi\\\"\\n\\\\\""));
    }

    @Test
    void emptyQuotesAreAnEmptyWord() {
        assertEquals(List.of("SET", "k", ""), InlineParser.tokenize("SET k \"\""));
    }

    @Test
    void blankLineHasNoWords() {
        assertEquals(List.of(), InlineParser.tokenize("   "));
    }

    @Test
    void unclosedQuoteIsAnError() {
        assertThrows(ProtocolException.class, () -> InlineParser.tokenize("SET k \"oops"));
    }
}
