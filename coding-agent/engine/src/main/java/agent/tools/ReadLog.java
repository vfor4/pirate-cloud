package agent.tools;

import java.nio.file.Path;
import java.util.BitSet;
import java.util.HashMap;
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

    private final Map<Path, Seen> files = new HashMap<>();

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

    /** After a rewind the model no longer remembers what it read. */
    public synchronized void clear() {
        files.clear();
    }
}
