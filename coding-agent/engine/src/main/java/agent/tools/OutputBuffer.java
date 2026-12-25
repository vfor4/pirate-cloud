package agent.tools;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Keeps the start and the end of an output of any size. The end matters most: that is where a build says what went
 * wrong.
 */
final class OutputBuffer {

    static final int HEAD = 5_000;
    static final int TAIL = 20_000;

    private final ByteArrayOutputStream head = new ByteArrayOutputStream();
    private final byte[] tail = new byte[TAIL]; // a ring: the newest bytes overwrite the oldest
    private long tailBytes;

    synchronized void add(byte[] bytes, int length) {
        int toHead = Math.min(length, HEAD - head.size());
        head.write(bytes, 0, toHead);
        for (int i = toHead; i < length; i++) tail[(int) (tailBytes++ % TAIL)] = bytes[i];
    }

    /** Returns at the end of the stream, or when the program behind it was killed. */
    void readAll(InputStream in) {
        byte[] buffer = new byte[8192];
        try {
            for (int n; (n = in.read(buffer)) >= 0; ) add(buffer, n);
        } catch (IOException e) {
            // The process was killed. What arrived so far is all there is.
        }
    }

    synchronized String text() {
        String start = head.toString(StandardCharsets.UTF_8);
        if (tailBytes <= TAIL) {
            var all = new ByteArrayOutputStream();
            all.writeBytes(head.toByteArray());
            all.write(tail, 0, (int) tailBytes);
            return clean(all.toString(StandardCharsets.UTF_8));
        }
        int split = (int) (tailBytes % TAIL);
        byte[] end = Arrays.copyOf(Arrays.copyOfRange(tail, split, TAIL), TAIL);
        System.arraycopy(tail, 0, end, TAIL - split, split);
        return clean(start + "\n[... " + (tailBytes - TAIL) + " bytes left out here. To see them, run the command "
                + "again with | grep or | head, or write the output to a file. ...]\n"
                + new String(end, StandardCharsets.UTF_8));
    }

    /** Removes colours and Windows line ends. They cost tokens and tell the model nothing. */
    private static String clean(String text) {
        return text.replaceAll("\u001b\\[[0-9;?]*[A-Za-z]", "").replace("\r\n", "\n").stripTrailing();
    }
}
