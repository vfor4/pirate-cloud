package agent.permission;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Files that usually hold secrets. The agent may know that they exist, but not what is inside. */
public final class SecretFiles {

    private static final Set<String> HARMLESS =
            Set.of(".env.example", ".env.sample", ".env.template", ".env.dist");
    private static final Set<String> FOLDERS = Set.of(".ssh", ".aws", ".gnupg");
    private static final Set<String> NAMES = Set.of(
            ".env", ".envrc", ".netrc", "_netrc", ".git-credentials", ".pgpass", ".htpasswd", "credentials",
            "credentials.json");
    private static final List<Pattern> PATTERNS = List.of(
            Pattern.compile("\\.env\\..+"),
            Pattern.compile(".+\\.(env|pem|key|p12|pfx|jks|keystore|kdbx)"),
            Pattern.compile("id_(rsa|dsa|ecdsa|ed25519).*(?<!\\.pub)"));

    private SecretFiles() {}

    static boolean isInSecretFolder(Path path) {
        for (Path part : path) {
            if (FOLDERS.contains(part.toString().toLowerCase(Locale.ROOT))) return true;
        }
        return false;
    }

    public static boolean isSecret(Path path) {
        if (path.getFileName() == null) return false;
        if (isInSecretFolder(path)) return true;
        String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        if (HARMLESS.contains(name)) return false;
        return NAMES.contains(name) || PATTERNS.stream().anyMatch(pattern -> pattern.matcher(name).matches());
    }
}
