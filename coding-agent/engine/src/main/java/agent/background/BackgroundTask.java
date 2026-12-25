package agent.background;

import com.fasterxml.jackson.annotation.JsonIgnore;
import java.nio.file.Path;
import java.time.Instant;

/**
 * One task and how far it is.
 *
 * @param id also the name of its folder, its session and, with "agent/" in front, its branch
 * @param project the folder of the repository
 * @param schedule the name of the schedule that created it, or null
 * @param created and started, finished: times as text, or null
 * @param folder the project inside the working copy, or null if there is no working copy
 * @param base the commit it started from, or null if there is no working copy
 * @param gitData see {@link Git.Worktree#data}
 * @param starts how often its work was started or resumed
 * @param note one line for people: what it waits for, or how it ended
 */
public record BackgroundTask(
        String id, String project, String text, String schedule, State state, String created, String started,
        String finished, String folder, String base, String gitData, int starts, double costUsd, String note) {

    public enum State { QUEUED, RUNNING, NEEDS_REVIEW, FAILED, CANCELLED }

    static BackgroundTask create(String id, Path project, String text, String schedule, String note) {
        return new BackgroundTask(id, project.toString(), text, schedule, State.QUEUED, Instant.now().toString(), null,
                null, null, null, null, 0, 0, note);
    }

    @JsonIgnore
    public boolean isOver() {
        return state != State.QUEUED && state != State.RUNNING;
    }

    @JsonIgnore
    public String branch() {
        return "agent/" + id;
    }

    BackgroundTask waiting(String reason) {
        return new BackgroundTask(id, project, text, schedule, state, created, started, finished, folder, base, gitData, starts,
                costUsd, reason);
    }

    BackgroundTask running() {
        return new BackgroundTask(id, project, text, schedule, State.RUNNING, created,
                started == null ? Instant.now().toString() : started, null, folder, base, gitData, starts + 1, costUsd, "");
    }

    /** The program ended while this was running. */
    BackgroundTask interrupted() {
        return new BackgroundTask(id, project, text, schedule, State.QUEUED, created, started, null, folder, base, gitData, starts,
                costUsd, "Goes on after a restart.");
    }

    BackgroundTask in(Git.Worktree worktree, Path folder) {
        return new BackgroundTask(id, project, text, schedule, state, created, started, finished, folder.toString(),
                worktree.base(),
                worktree.data().toString(), starts, costUsd, note);
    }

    BackgroundTask over(State end, double cost, String result) {
        return new BackgroundTask(id, project, text, schedule, end, created, started, Instant.now().toString(), folder, base,
                gitData, starts, cost, result);
    }

    /** After the working copy was deleted. */
    BackgroundTask withoutWorktree(State end, String result) {
        return new BackgroundTask(id, project, text, schedule, end, created, started, finished, null, null, null, starts,
                costUsd, result);
    }
}
