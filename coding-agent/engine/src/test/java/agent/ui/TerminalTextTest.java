package agent.ui;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class TerminalTextTest {

    @Test
    void theDiffShowsTheChangeWithAFewLinesAround() {
        assertEquals("""
                    2   b
                    3   c
                    4   d
                    5 - e
                    5 + X
                    6 + Y
                    7   f
                """.replaceAll("(?m)^ {4}", "    "), DiffText.of("a\nb\nc\nd\ne\nf\n", "a\nb\nc\nd\nX\nY\nf\n"));
        assertEquals("    1 + a\n", DiffText.of(null, "a\n"));
        assertEquals("    1   a\n    2 - a\n", DiffText.of("a\na\n", "a\n"));
    }

    @Test
    void theUserSeesInvisibleCharactersBeforeApproving() {
        // The first turns the text around on screen, the second jumps back to the start of the line.
        assertEquals("rm <U+202E>x<U+000D>ls", TerminalUi.visible("rm \u202Ex\rls"));
        assertEquals("line\n\tnext", TerminalUi.visible("line\r\n\tnext"));
    }
}
