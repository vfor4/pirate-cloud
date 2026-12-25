package agent.ui;

import agent.llm.Usage;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.PrintStream;

/** Shows events as text. The answer goes to {@code out}, everything about the work goes to {@code info}. */
public final class TerminalUi implements EventSink {

    private final PrintStream out;
    private final PrintStream info;
    private final boolean streamText;
    private boolean lineIsOpen;
    private boolean unfinishedTextIsVisible;

    /** @param streamText show text while it arrives. Off for one-shot mode, where only the final answer counts. */
    public TerminalUi(PrintStream out, PrintStream info, boolean streamText) {
        this.out = out;
        this.info = info;
        this.streamText = streamText;
    }

    @Override
    public synchronized void emit(AgentEvent event) {
        switch (event) {
            case AgentEvent.TextDelta(String text) -> {
                if (!streamText || text.isEmpty()) return;
                out.print(clean(text));
                out.flush();
                lineIsOpen = !text.endsWith("\n");
                unfinishedTextIsVisible = true;
            }
            case AgentEvent.StreamReset(String reason) -> {
                note("[" + reason + (unfinishedTextIsVisible ? " Ignore the unfinished text above.]" : "]"));
                unfinishedTextIsVisible = false;
            }
            case AgentEvent.ToolStarted started -> note("  > " + started.tool() + " " + brief(started.input()));
            case AgentEvent.ToolFinished finished -> {
                if (finished.isError()) note("  ! " + finished.tool() + ": " + firstLine(finished.text()));
            }
            case AgentEvent.ModelCallFinished(Usage usage) -> {
                note("  [in %d, cache read %d, cache write %d, out %d, $%.4f]".formatted(usage.input(),
                        usage.cacheRead(), usage.cacheWrite(), usage.output(), usage.costUsd()));
                unfinishedTextIsVisible = false;
            }
            case AgentEvent.TurnFinished(var result) -> note(
                    "[%s, %d steps, $%.4f]".formatted(result.end(), result.steps(), result.costUsd()));
        }
    }

    /** Removes control characters. Otherwise text from a file could move the cursor and fake what you see. */
    public static String clean(String text) {
        return text.replaceAll("[\\p{Cntrl}&&[^\\n\\t]]", "");
    }

    private void note(String text) {
        if (lineIsOpen) out.println();
        lineIsOpen = false;
        out.flush();
        info.println(clean(text));
        info.flush();
    }

    private static String brief(JsonNode input) {
        return firstLine(input.toString());
    }

    private static String firstLine(String text) {
        String line = text.lines().findFirst().orElse("");
        return line.length() <= 160 ? line : line.substring(0, 160) + "...";
    }
}
