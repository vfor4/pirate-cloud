package agent.permission;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;

/** The one folder the file tools may touch. Every path from the model passes through here. */
public final class Workspace {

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

    /** Turns a path from the model into a real one, or explains why it is not allowed. */
    public Path resolve(String path) throws AccessRefusedException {
        Path target;
        try {
            target = root.resolve(path).normalize();
        } catch (InvalidPathException e) {
            throw new AccessRefusedException("'" + path + "' is not a valid path: " + e.getReason());
        }
        // Compare the text first. Only looking at a path like \\server\share would already contact that server.
        if (!target.startsWith(root) || !contains(target)) {
            throw new AccessRefusedException("'" + path + "' is outside the workspace. Only files inside " + root
                    + " are allowed.");
        }
        return target;
    }

    /** Like {@link #resolve}, and also refuses files that usually hold secrets. */
    public Path resolveReadable(String path) throws AccessRefusedException {
        Path target = resolve(path);
        if (isSecret(target)) {
            throw new AccessRefusedException("'" + path + "' looks like a file with secrets, so reading it is not "
                    + "allowed. Ask the user if you need something from it.");
        }
        return target;
    }

    /** True if the path stays inside the workspace after following all links. */
    public boolean contains(Path path) {
        try {
            Path existing = path;
            while (!Files.exists(existing, LinkOption.NOFOLLOW_LINKS)) {
                existing = existing.getParent();
                if (existing == null) return false;
            }
            return existing.toRealPath().startsWith(root);
        } catch (IOException | SecurityException e) {
            return false; // for example a link to nowhere
        }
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

    /** Checks the name and the real target, so that a link called notes.txt cannot lead to .env. */
    public boolean isSecret(Path path) {
        if (SecretFiles.isSecret(root.relativize(path))) return true;
        try {
            return Files.exists(path) && SecretFiles.isSecret(root.relativize(path.toRealPath()));
        } catch (IOException | IllegalArgumentException e) {
            return true;
        }
    }
}
