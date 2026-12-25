package agent.testing;

import agent.permission.Approver;
import agent.permission.Decision;
import agent.permission.Mode;
import agent.permission.PermissionEngine;
import agent.permission.PermissionGate;
import agent.permission.RuleStore;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.List;

/** Permission set-ups for tests about something else. */
public final class Permissions {

    private Permissions() {}

    public static PermissionGate allowAll() {
        return gate((query, mode, rules) -> new Decision.Allow("test"), Approver.NOBODY);
    }

    public static PermissionGate gate(PermissionEngine engine, Approver approver) {
        try {
            return new PermissionGate(
                    engine, new RuleStore(Path.of("no-such-folder/permissions.json"), List.of()), approver, Mode.DEFAULT);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
