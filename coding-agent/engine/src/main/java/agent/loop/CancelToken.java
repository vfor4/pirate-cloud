package agent.loop;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** The stop button for one turn. It can be pressed from another thread. */
public final class CancelToken {

    private final CountDownLatch cancelled = new CountDownLatch(1);
    private final List<Runnable> actions = new ArrayList<>();

    public boolean isCancelled() {
        return cancelled.getCount() == 0;
    }

    public void cancel() {
        List<Runnable> toRun;
        synchronized (this) {
            if (isCancelled()) return;
            cancelled.countDown();
            toRun = List.copyOf(actions);
            actions.clear();
        }
        toRun.forEach(Runnable::run); // outside the lock, because an action may call back into this token
    }

    /** Runs {@code action} on cancel, or right now if that already happened. Close the result to unregister. */
    public Registration onCancel(Runnable action) {
        synchronized (this) {
            if (!isCancelled()) {
                actions.add(action);
                return () -> {
                    synchronized (this) {
                        actions.remove(action);
                    }
                };
            }
        }
        action.run();
        return () -> {};
    }

    /** Sleeps, but wakes up at once on cancel. Returns true if the turn was cancelled. */
    public boolean sleep(Duration time) {
        try {
            return cancelled.await(time.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return true;
        }
    }

    public interface Registration extends AutoCloseable {
        @Override
        void close();
    }
}
