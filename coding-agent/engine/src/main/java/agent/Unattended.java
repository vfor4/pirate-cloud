package agent;

import agent.tools.CommandRunner;
import java.nio.file.Path;
import java.util.List;

/**
 * What a session needs when nobody is there to approve anything. Only somebody who brings an isolated place for the
 * commands can start such a session. You cannot switch to this mode in a chat.
 *
 * @param sessionId is resumed if it exists, otherwise a new session gets this id
 * @param commands must be isolated from this computer
 * @param project the original project. Its deny and ask rules count, its allow rules do not.
 * @param mcpTools full names of the MCP tools that this job may use
 * @param userHooks whether the user's hooks run. They run on this computer.
 */
public record Unattended(
        String sessionId, CommandRunner commands, Path project, List<String> mcpTools, boolean userHooks) {}
