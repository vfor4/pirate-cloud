package agent.trace;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

class RedactorTest {

    private final Redactor redactor = new Redactor(Arrays.asList("very-private-value", null, "abc"));

    @Test
    void hidesKnownValuesAndKnownFormats() {
        assertEquals("a [REDACTED] b", redactor.redact("a very-private-value b"));
        assertEquals("k=[REDACTED]", redactor.redact("k=sk-ant-" + "api03-abcdefghijklmnop"));
        assertEquals("[REDACTED];", redactor.redact("AKIA" + "ABCDEFGHIJKLMNOP;"));
    }

    @Test
    void hidesAWholePrivateKeyEvenWithHeadersOrWithoutAnEnd() {
        String begin = "-----BEGIN RSA " + "PRIVATE KEY-----\nDEK-Info: AES-128\nMIIabc\n";
        assertEquals("x [REDACTED] y", redactor.redact("x " + begin + "-----END RSA PRIVATE KEY----- y"));
        assertEquals("x [REDACTED]", redactor.redact("x " + begin));
    }

    @Test
    void leavesNormalTextAlone() {
        assertEquals("abc is too short to hide", redactor.redact("abc is too short to hide"));
    }
}
