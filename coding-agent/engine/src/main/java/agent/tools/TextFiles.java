package agent.tools;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

final class TextFiles {

    private static final int PEEK_BYTES = 8_000;

    private TextFiles() {}

    /**
     * Opens a UTF-8 text file, or returns null if it is binary. The test is the one git uses: text has no zero byte
     * near the start. Broken characters are replaced, so that an old file in another encoding does not stop the agent.
     */
    static BufferedReader openIfText(Path file) throws IOException {
        InputStream in = new BufferedInputStream(Files.newInputStream(file));
        try {
            in.mark(PEEK_BYTES);
            for (byte b : in.readNBytes(PEEK_BYTES)) {
                if (b == 0) {
                    in.close();
                    return null;
                }
            }
            in.reset();
        } catch (IOException e) {
            in.close();
            throw e;
        }
        var decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPLACE)
                .onUnmappableCharacter(CodingErrorAction.REPLACE);
        return new BufferedReader(new InputStreamReader(in, decoder));
    }

    static String shorten(String line, int max) {
        return line.length() <= max ? line : line.substring(0, max) + "... [line cut]";
    }
}
