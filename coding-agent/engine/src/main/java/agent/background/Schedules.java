package agent.background;

import agent.background.BackgroundSettings.Schedule;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.Locale;

/**
 * Creates the tasks of the schedules when it is time. This is no service of the operating system: it only works while
 * {@link TaskManager} runs.
 *
 * <p>If nothing was running at that time, the task starts as soon as possible, but only once and only within a day.
 * After two weeks of holiday, you do not want to find 14 branches.
 */
final class Schedules {

    static final Duration CATCH_UP = Duration.ofDays(1);
    private static final Duration ON_TIME = Duration.ofMinutes(5);
    private static final ObjectMapper JSON = new ObjectMapper();

    private final Path file;
    private final TaskStore store;

    Schedules(Path file, TaskStore store) {
        this.file = file;
        this.store = store;
    }

    void addDueTasks(BackgroundSettings settings, LocalDateTime now) throws IOException {
        for (var project : settings.projects().entrySet()) {
            for (Schedule schedule : project.getValue().schedules()) {
                addIfDue(Path.of(project.getKey()), schedule, now);
            }
        }
    }

    private void addIfDue(Path project, Schedule schedule, LocalDateTime now) throws IOException {
        if (schedule.name() == null || !schedule.name().matches("[A-Za-z0-9-]{1,30}")) {
            throw new IOException("A schedule needs a name of letters, digits and -, not '" + schedule.name() + "'.");
        }
        if (schedule.task() == null || schedule.task().isBlank()) throw new IOException(schedule.name() + " has no task.");
        if (!Files.isDirectory(project)) throw new IOException(schedule.name() + " is for a folder that does not exist: " + project);
        String key = project + "|" + schedule.name() + "|" + schedule.at() + "|" + schedule.days();
        LocalDateTime due = lastTime(schedule, now);
        // A new schedule starts with its next time. Otherwise one for 02:30 would run at once when you write it at 10:00.
        LocalDateTime since = firstSeen(key, now);
        if (due == null || !due.isAfter(since) || due.isBefore(now.minus(CATCH_UP))) return;

        String place = Integer.toHexString(project.toString().hashCode() & 0xffff);
        String time = due.format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmm"));
        String label = schedule.name() + ", due " + due.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
                + (due.isBefore(now.minus(ON_TIME)) ? ", late because nothing was running then" : "");
        // The id contains the time, and an id can only be used once. That is all it takes to never start one twice.
        store.add(schedule.name() + "-" + place + "-" + time, project, schedule.task(), label, "");
    }

    /** The last time it should have run, or null if the days are empty of any match. */
    static LocalDateTime lastTime(Schedule schedule, LocalDateTime now) {
        LocalTime at = LocalTime.parse(schedule.at());
        for (int daysAgo = 0; daysAgo <= 7; daysAgo++) {
            LocalDateTime time = now.toLocalDate().minusDays(daysAgo).atTime(at);
            if (!time.isAfter(now) && isDay(schedule, time.getDayOfWeek())) return time;
        }
        return null;
    }

    private static boolean isDay(Schedule schedule, DayOfWeek day) {
        String name = day.getDisplayName(TextStyle.SHORT, Locale.ENGLISH);
        return schedule.days().isEmpty() || schedule.days().stream().anyMatch(name::equalsIgnoreCase);
    }

    private LocalDateTime firstSeen(String key, LocalDateTime now) throws IOException {
        ObjectNode seen = Files.exists(file) ? (ObjectNode) JSON.readTree(Files.readString(file)) : JSON.createObjectNode();
        if (seen.has(key)) return LocalDateTime.parse(seen.get(key).asText());
        Files.createDirectories(file.getParent());
        Files.writeString(file, JSON.writeValueAsString(seen.put(key, now.toString())));
        return now;
    }
}
