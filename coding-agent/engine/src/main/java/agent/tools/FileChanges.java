package agent.tools;

import agent.permission.Workspace;
import agent.session.Checkpoints;
import agent.trace.Redactor;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** What Edit and Write have in common: the checks before a change, and the change itself. */
public final class FileChanges {

    private static final long MAX_BYTES = 5_000_000;

    /** @param before null if the file does not exist yet */
    record Change(Path file, String name, byte[] before, String after) {
        Proposal toProposal() {
            String old = before == null ? null : new String(before, StandardCharsets.UTF_8);
            return new Proposal(name, name, new Preview.Edit(name, old, after));
        }
    }

    private final Workspace workspace;
    private final ReadLog readLog;
    private final Checkpoints checkpoints;

    public FileChanges(Workspace workspace, ReadLog readLog, Checkpoints checkpoints) {
        this.workspace = workspace;
        this.readLog = readLog;
        this.checkpoints = checkpoints;
    }

    Path resolve(String path) throws IOException {
        Path file = workspace.resolveReadable(path);
        if (Files.isDirectory(file)) throw new IOException(workspace.display(file) + " is a folder.");
        return file;
    }

    String name(Path file) {
        return workspace.display(file);
    }

    /** The current content, but only if the model knows this version of the file. */
    byte[] readKnown(Path file, boolean needsWholeFile) throws IOException {
        String name = name(file);
        if (Files.size(file) > MAX_BYTES) throw new IOException(name + " is too large to change with this tool.");
        byte[] bytes = Files.readAllBytes(file);
        String problem = readLog.problem(file, name, TextFiles.hash(bytes), needsWholeFile);
        if (problem != null) throw new IOException(problem);
        return bytes;
    }

    String decode(Path file, byte[] bytes) throws IOException {
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            // Read shows a replacement for such characters. Saving that would damage every one of them.
            throw new IOException(name(file) + " is not a UTF-8 text file, so changing it here would damage it.");
        }
    }

    /** Read hides the Windows line ends from the model, so put them back. */
    static String withLineEndsOf(String existing, String text) {
        String plain = text.replace("\r\n", "\n");
        return existing.contains("\r\n") ? plain.replace("\n", "\r\n") : plain;
    }

    /** The model may copy text in which we hid a secret. Saving that would replace the real secret in the file. */
    static void refuseHiddenSecrets(String before, String newText) throws IOException {
        if (newText.contains(Redactor.MARK) && !before.contains(Redactor.MARK)) {
            throw new IOException("Your text contains " + Redactor.MARK + ". This stands for a secret that was hidden "
                    + "from you. Saving it would destroy the real value. Use Edit and leave that line out.");
        }
    }

    void save(Change change) throws IOException {
        byte[] after = change.after().getBytes(StandardCharsets.UTF_8);
        checkpoints.beforeChange(change.file(), change.before()); // no copy, no change: an error here stops us
        Files.createDirectories(change.file().getParent());
        Files.write(change.file(), after);
        String hash = TextFiles.hash(after);
        readLog.wrote(change.file(), hash);
        checkpoints.afterChange(change.file(), hash);
    }
}
