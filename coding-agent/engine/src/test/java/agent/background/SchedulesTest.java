package agent.background;

import static org.junit.jupiter.api.Assertions.*;

import agent.background.BackgroundSettings.Schedule;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SchedulesTest {

    private static final LocalDateTime MONDAY_10 = LocalDateTime.of(2026, 12, 21, 10, 0);

    @TempDir Path temp;
    private Path project;
    private TaskStore store;

    @BeforeEach
    void setUp() throws IOException {
        project = Files.createDirectories(temp.resolve("project")).toRealPath();
        store = new TaskStore(temp);
    }

    /** A new object each time, as after a restart. */
    private void look(LocalDateTime now, String... days) throws IOException {
        var schedule = new Schedule("night", "02:30", List.of(days), "Update the libraries");
        BackgroundSettings loaded = BackgroundSettings.load(temp);
        BackgroundSettings.Project d = loaded.defaults();
        var settings = new BackgroundSettings(2, 5, d, Map.of(project.toString(), new BackgroundSettings.Project(
                d.image(), d.cpus(), d.memoryMb(), null, null, 1, 1, 1, 1, 1, List.of(), false, List.of(schedule))));
        new Schedules(temp.resolve("background/schedules.json"), store).addDueTasks(settings, now);
    }

    @Test
    void startsWithItsNextTimeAndThenOnceADay() throws IOException {
        look(MONDAY_10);
        assertEquals(0, store.list().size(), "02:30 was before I wrote the schedule");
        look(MONDAY_10.plusHours(16));
        assertEquals(0, store.list().size(), "02:00, not yet");
        for (int i = 0; i < 5; i++) look(MONDAY_10.plusHours(17));
        assertEquals(1, store.list().size(), "never twice, also not after a restart");
        assertEquals("Update the libraries", store.list().getFirst().text());
        assertTrue(store.list().getFirst().schedule().startsWith("night, due 2026-12-22 02:30"));
        look(MONDAY_10.plusHours(17 + 24));
        assertEquals(2, store.list().size());
    }

    @Test
    void aMissedRunIsDoneOnceAndOnlyWithinADay() throws IOException {
        look(MONDAY_10);
        look(MONDAY_10.plusDays(14)); // the computer was off for two weeks
        assertEquals(1, store.list().size());
        assertTrue(store.list().getFirst().schedule().contains("late"));

        look(MONDAY_10.plusDays(14), "MON", "WED"); // a changed schedule counts as new
        look(MONDAY_10.plusDays(18), "MON", "WED"); // Friday: the run of Wednesday is too old
        assertEquals(1, store.list().size());
    }

    @Test
    void knowsTheDaysOfTheWeek() {
        var schedule = new Schedule("x", "02:30", List.of("THU"), "x");
        assertEquals(LocalDateTime.of(2026, 12, 17, 2, 30), Schedules.lastTime(schedule, MONDAY_10));
        assertNull(Schedules.lastTime(new Schedule("x", "02:30", List.of("Donnerstag"), "x"), MONDAY_10));
    }
}
