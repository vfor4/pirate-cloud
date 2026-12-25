package agent.session;

import agent.llm.Usage;
import java.util.Locale;

/** What the whole session has used so far, for /cost. */
final class Totals {

    private long calls;
    private long uncached;
    private long cacheWrite;
    private long cacheRead;
    private long output;
    private double costUsd;

    synchronized void add(Usage usage) {
        calls++;
        uncached += usage.input();
        cacheWrite += usage.cacheWrite();
        cacheRead += usage.cacheRead();
        output += usage.output();
        costUsd += usage.costUsd();
    }

    synchronized double costUsd() {
        return costUsd;
    }

    synchronized String report() {
        long input = uncached + cacheWrite + cacheRead;
        return String.format(Locale.US, """
                Session: $%.4f in %d model calls
                  Input   %,12d tokens, %d%% of them from the cache
                    new       %,10d
                    written   %,10d to the cache
                    read      %,10d from the cache, at a small part of the price
                  Output  %,12d tokens""",
                costUsd, calls, input, input == 0 ? 0 : 100 * cacheRead / input, uncached, cacheWrite, cacheRead, output);
    }
}
