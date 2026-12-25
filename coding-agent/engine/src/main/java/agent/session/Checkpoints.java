package agent.session;

import agent.permission.Workspace;
import agent.tools.TextFiles;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Keeps a copy of each file as it was before a turn changed it. Covers Edit and Write. <b>Changes made by shell
 * commands are not covered</b>, because nobody can know beforehand which files a command will touch.
 */
public final class Checkpoints {

    /** @param kept files that somebody else changed after the agent, so they were left alone */
    public record Restored(List<String> restored, List<String> kept) {}

    /** @param copy null if the file did not exist */
    private record Original(Path copy) {}

    private final Workspace workspace;
    private final Path folder;
    private final Transcript transcript;
    private final List<Map<Path, Original>> turns = new ArrayList<>();
    private final Map<Path, String> lastWritten = new HashMap<>();
    private int copies;

    /** @param folder where the copies go. Must be outside the project. */
    public Checkpoints(Workspace workspace, Path folder, Transcript transcript) {
        this.workspace = workspace;
        this.folder = folder;
        this.transcript = transcript;
    }

    synchronized void beginTurn() {
        turns.add(new LinkedHashMap<>());
    }

    /** @param content null if the file does not exist yet */
    public synchronized void beforeChange(Path file, byte[] content) throws IOException {
        Map<Path, Original> turn = turns.getLast();
        if (turn.containsKey(file)) return; // only the state at the start of the turn counts
        Path copy = null;
        if (content != null) {
            Files.createDirectories(folder);
            copy = Files.write(folder.resolve(++copies + ".copy"), content);
        }
        turn.put(file, new Original(copy));
        transcript.write(new SessionEvent.CopySaved(
                file.toString(), copy == null ? null : copy.getFileName().toString()));
    }

    public synchronized void afterChange(Path file, String hash) {
        lastWritten.put(file, hash);
        transcript.write(new SessionEvent.FileWritten(file.toString(), hash));
    }

    synchronized void replay(SessionEvent.CopySaved event) {
        Path copy = event.copy() == null ? null : folder.resolve(Path.of(event.copy()).getFileName());
        if (copy != null) copies++;
        if (!turns.isEmpty()) turns.getLast().putIfAbsent(Path.of(event.file()), new Original(copy));
    }

    synchronized void replay(SessionEvent.FileWritten event) {
        lastWritten.put(Path.of(event.file()), event.hash());
    }

    synchronized void forgetFrom(int turn) {
        turns.subList(turn, turns.size()).clear();
    }

    synchronized void clear() {
        turns.clear();
    }

    /** Brings the files back to how they were before this turn, counted from 0. Forgets it and all later turns. */
    synchronized Restored restore(int turn) throws IOException {
        Map<Path, Original> originals = new LinkedHashMap<>();
        for (Map<Path, Original> later : turns.subList(turn, turns.size())) later.forEach(originals::putIfAbsent);

        var result = new Restored(new ArrayList<>(), new ArrayList<>());
        for (var entry : originals.entrySet()) {
            Path file = entry.getKey();
            Path copy = entry.getValue().copy();
            String name = workspace.display(file);
            String current = Files.isRegularFile(file) ? TextFiles.hash(Files.readAllBytes(file)) : null;
            if (!workspace.contains(file) || !lastWritten.getOrDefault(file, "").equals(current)) {
                result.kept().add(name + (copy == null ? " (created by the agent)" : " (old version: " + copy + ")"));
                continue;
            }
            if (copy == null) {
                Files.delete(file);
            } else {
                byte[] content = Files.readAllBytes(copy);
                Files.write(file, content);
                afterChange(file, TextFiles.hash(content));
            }
            result.restored().add(name);
        }
        forgetFrom(turn);
        return result;
    }
}
