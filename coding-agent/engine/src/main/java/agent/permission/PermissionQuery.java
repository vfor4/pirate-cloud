package agent.permission;

import agent.tools.Access;

/**
 * What the engine knows about one call. There is no place for the model's reasons, on purpose: nothing the model
 * says can count as permission.
 *
 * @param subject what the call touches. For file tools the real path, relative to the workspace and with forward
 *     slashes. For Bash the exact command.
 */
public record PermissionQuery(String tool, Access access, String subject) {}
