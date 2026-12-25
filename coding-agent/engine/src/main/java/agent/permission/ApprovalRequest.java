package agent.permission;

import agent.tools.Preview;

/**
 * A question to the user.
 *
 * @param why the rule or mode that made us ask
 * @param alwaysRule what "always allow" would store, or null if it cannot be offered
 */
public record ApprovalRequest(String callId, String tool, String title, String why, Preview preview, Rule alwaysRule) {}
