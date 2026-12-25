package agent.context;

import agent.message.Block;
import agent.message.Msg;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** The answer to /context: what fills the context window. */
public final class ContextReport {

    private ContextReport() {}

    public static String of(ContextBuilder context, Compactor.Settings settings, List<Msg> messages) {
        Map<String, Long> parts = new LinkedHashMap<>();
        parts.put("System prompt", ContextSize.estimate(context.system()));
        parts.put("Tool descriptions",
                context.tools().stream().mapToLong(tool -> ContextSize.estimate(tool.toString())).sum());
        for (Msg message : messages) {
            switch (message) {
                case Msg.User user -> user.blocks().forEach(block ->
                        parts.merge(category(block), ContextSize.estimate(block), Long::sum));
                case Msg.Reminder reminder -> parts.merge("Reminders", ContextSize.estimate(reminder), Long::sum);
                case Msg.Assistant answer -> answer.blocks().forEach(block ->
                        parts.merge(category(block), ContextSize.estimate(block), Long::sum));
            }
        }

        // Only the total is measured. So the estimates of the parts are stretched to fit it.
        long total = context.size(messages);
        double scale = (double) total / Math.max(1, parts.values().stream().mapToLong(Long::longValue).sum());
        var text = new StringBuilder(String.format(Locale.US, "Context: %,d of %,d tokens (%d%%). Summarized at %,d.%n",
                total, settings.budgetTokens(), 100 * total / settings.budgetTokens(), settings.limit()));
        parts.forEach((name, tokens) -> text.append(String.format(Locale.US, "  %-22s %,9d  %3.0f%%%n",
                name, Math.round(tokens * scale), 100 * tokens * scale / Math.max(1, total))));
        return text.append("The total comes from the API. The parts are estimated.").toString().replace("\r\n", "\n");
    }

    private static String category(Block block) {
        return switch (block) {
            case Block.Text(String text) when text.startsWith(ProjectInstructions.HEADER) -> "AGENT.md";
            case Block.Text(String text) when text.startsWith(Compactor.SUMMARY_HEADER) -> "Summary";
            case Block.Text text -> "Texts of you and agent";
            case Block.ToolResult result -> "Tool results";
            case Block.ToolUse use -> "Tool calls";
            case Block.Thinking thinking -> "Thinking";
            case Block.Other other -> "Other";
        };
    }
}
