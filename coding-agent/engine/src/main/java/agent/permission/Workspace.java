package agent.permission;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;

/** The one folder the file tools may touch. Every path from the model passes through here. */
public final class Workspace {

    private static final boolean WINDOWS = File.separatorChar == '\\';

    private final Path root;

    public Workspace(Path root) throws IOException {
        this.root = root.toRealPath();
        if (!Files.isDirectory(this.root)) throw new IOException("Not a folder: " + root);
    }

    public Path root() {
        return root;
    }

    /** How a path is shown to the model: relative to the root, with forward slashes on every system. */
    public String display(Path path) {
        String relative = root.relativize(path).toString().replace('\\', '/');
        return relative.isEmpty() ? "." : relative;
    }

    /**
     * Turns a path from the model into the real one, or explains why it is not allowed. All links are followed, so
     * the result has one single name. Otherwise a permission rule could be avoided by using another name.
     */
    public Path resolve(String path) throws AccessRefusedException {
        Path target;
        try {
            target = root.resolve(path).normalize();
        } catch (InvalidPathException e) {
            throw new AccessRefusedException("'" + path + "' is not a valid path: " + e.getReason());
        }
        // Compare the text first. Only looking at a path like \\server\share would already contact that server.
        Path real = target.startsWith(root) ? follow(target) : null;
        if (real == null || !real.startsWith(root)) {
            throw new AccessRefusedException("'" + path + "' is outside the workspace. Only files inside " + root
                    + " are allowed.");
        }
        for (Path part : root.relativize(real)) {
            // Windows drops the dot when it creates the file, so ".vscode." would become ".vscode" behind our back.
            if (WINDOWS && part.toString().endsWith(".")) {
                throw new AccessRefusedException("'" + path + "' has a name that ends with a dot.");
            }
        }
        return real;
    }

    /** The real path. For a file that does not exist yet, that of its nearest folder plus the rest. Null if unclear. */
    private static Path follow(Path path) {
        try {
            Path existing = path;
            while (!Files.exists(existing, LinkOption.NOFOLLOW_LINKS)) {
                existing = existing.getParent();
                if (existing == null) return null;
            }
            return existing.toRealPath().resolve(existing.relativize(path)).normalize();
        } catch (IOException | SecurityException e) {
            return null; // for example a link to nowhere
        }
    }

    /** Like {@link #resolve}, and also refuses files that usually hold secrets. */
    public Path resolveReadable(String path) throws AccessRefusedException {
        Path real = resolve(path);
        // Also check the name that was asked for: .env may be a link to a file with a harmless name.
        if (isSecret(real) || isSecret(root.resolve(path).normalize())) {
            throw new AccessRefusedException("'" + path + "' looks like a file with secrets, so you cannot read or "
                    + "change it. Ask the user if you need something from it.");
        }
        return real;
    }

    /** True if the path stays inside the workspace after following all links. */
    public boolean contains(Path path) {
        Path real = follow(path);
        return real != null && real.startsWith(root);
    }

    /**
     * For searches over many files: following the links of each file is slow, once per folder is enough. Only valid
     * for files that are not links themselves.
     */
    public boolean isReadableFolder(Path folder) {
        try {
            Path real = folder.toRealPath();
            return real.startsWith(root) && !SecretFiles.isInSecretFolder(root.relativize(real));
        } catch (IOException e) {
            return false;
        }
    }

    private boolean isSecret(Path path) {
        return SecretFiles.isSecret(root.relativize(path));
    }
}
