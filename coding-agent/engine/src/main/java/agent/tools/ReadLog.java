package agent.tools;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.BitSet;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Remembers which version of a file the model has seen. An edit based on an old version would destroy newer work,
 * for example something you typed in the meantime.
 */
public final class ReadLog {

    private record Seen(String hash, BitSet lines, int lineCount) {
        boolean isComplete() {
            return lines.cardinality() >= lineCount;
        }
    }

    private final Map<Path, Seen> files = new LinkedHashMap<>();
    /** When we last compared a file with what the model saw. Saves reading unchanged files on every step. */
    private final Map<Path, FileTime> checked = new LinkedHashMap<>();

    synchronized void sawLines(Path file, String hash, int first, int last, int lineCount) {
        Seen seen = files.get(file);
        if (seen == null || !seen.hash().equals(hash)) {
            seen = new Seen(hash, new BitSet(), lineCount);
            files.put(file, seen);
        }
        if (last >= first) seen.lines().set(first, last + 1);
    }

    /** After a change by the agent itself. Line numbers may have moved, so partial knowledge starts again at zero. */
    synchronized void wrote(Path file, String hash) {
        Seen before = files.get(file);
        boolean knowsAll = before == null || before.isComplete();
        files.put(file, new Seen(hash, new BitSet(), knowsAll ? 0 : Integer.MAX_VALUE));
    }

    /** What is wrong with changing this file now, in words for the model. Null if nothing is. */
    synchronized String problem(Path file, String name, String currentHash, boolean needsWholeFile) {
        Seen seen = files.get(file);
        if (seen == null) return "Read " + name + " first. You can only change a file whose content you have seen.";
        if (!seen.hash().equals(currentHash)) {
            return name + " has changed since you read it, so somebody else worked on it. Read it again and then "
                    + "decide what to change.";
        }
        if (needsWholeFile && !seen.isComplete()) {
            return "You have only seen a part of " + name + ", and Write would delete the rest. Use Edit, or read the "
                    + "whole file first.";
        }
        return null;
    }

    /** Files that are different now from what the model saw, because of the user or of a command. */
    public synchronized List<Path> changedOutside() {
        List<Path> changed = new ArrayList<>();
        files.forEach((file, seen) -> {
            try {
                FileTime modified = Files.getLastModifiedTime(file);
                if (modified.equals(checked.get(file))) return;
                if (TextFiles.hash(Files.readAllBytes(file)).equals(seen.hash())) checked.put(file, modified);
                else changed.add(file);
            } catch (IOException e) {
                changed.add(file); // most likely it was deleted
            }
        });
        return changed;
    }

    /** After a rewind or a summary the model no longer has what it read. */
    public synchronized void clear() {
        files.clear();
        checked.clear();
    }
}
