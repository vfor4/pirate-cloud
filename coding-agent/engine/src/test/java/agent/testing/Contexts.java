package agent.testing;

import agent.context.Compactor;
import agent.context.ContextBuilder;
import agent.tools.ToolRegistry;
import java.util.List;

/** Context parts for tests about something else: no reminders, and never a summary. */
public final class Contexts {

    private Contexts() {}

    public static ContextBuilder plain(ToolRegistry registry) {
        return new ContextBuilder("system prompt", registry.specs(), null);
    }

    public static Compactor never(ContextBuilder context) {
        return new Compactor(null, context, null, null, new Compactor.Settings(Long.MAX_VALUE / 4, 1), e -> {}, e -> {});
    }
}
