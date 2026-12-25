package agent.trace;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Removes secrets from tool output before the model, the transcript or the trace can see them. This is a safety net
 * for known formats. It cannot recognise every secret.
 */
public final class Redactor {

    private static final String MARK = "[REDACTED]";

    private static final List<Pattern> KNOWN_FORMATS = List.of(
            Pattern.compile("sk-ant-[A-Za-z0-9_-]{16,}"),
            Pattern.compile("\\b(?:AKIA|ASIA)[A-Z0-9]{16}\\b"),
            Pattern.compile("\\bgh[pousr]_[A-Za-z0-9]{30,}"),
            Pattern.compile("\\bgithub_pat_[A-Za-z0-9_]{30,}"),
            Pattern.compile("-----BEGIN [A-Z ]*PRIVATE KEY-----(?s:.*?)(?:-----END [A-Z ]*PRIVATE KEY-----|\\z)"));

    private final List<String> knownSecrets;

    /** @param knownSecrets exact values to hide, for example the API key. Empty and very short ones are ignored. */
    public Redactor(List<String> knownSecrets) {
        this.knownSecrets = knownSecrets.stream().filter(secret -> secret != null && secret.length() >= 8).toList();
    }

    public String redact(String text) {
        for (String secret : knownSecrets) text = text.replace(secret, MARK);
        for (Pattern format : KNOWN_FORMATS) text = format.matcher(text).replaceAll(Matcher.quoteReplacement(MARK));
        return text;
    }
}
