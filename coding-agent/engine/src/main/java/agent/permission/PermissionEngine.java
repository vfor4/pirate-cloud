package agent.permission;

import java.util.List;

/** Decides about one call. No files, no clock, no memory: the same question always gets the same answer. */
public interface PermissionEngine {
    Decision check(PermissionQuery query, Mode mode, List<Rule> rules);
}
