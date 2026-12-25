package agent.permission;

import agent.tools.Access;
import agent.tools.Proposal;
import java.io.IOException;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Stream;

/** The one way to a tool: asks the engine, asks the user if needed, and turns the answer into yes or no. */
public final class PermissionGate {

    /**
     * @param decision what happened, for the trace: allowed, denied, allowed once, ...
     * @param message for the model if the answer is no
     */
    public record Verdict(boolean allowed, String decision, String why, String message) {}

    private static final String NO_DETOURS = " Do not try to get the same result in another way. Go on without it, or "
            + "tell the user what you need and why.";

    private static final String NOBODY_THERE = " Nobody can approve it now. Solve the task in a way that does not need "
            + "it. If there is none, finish what you can and say in your last answer what is missing.";

    private final PermissionEngine engine;
    private final RuleStore rules;
    private final Approver approver;
    private final ReentrantLock oneQuestionAtATime = new ReentrantLock();
    private volatile Mode mode;

    public PermissionGate(PermissionEngine engine, RuleStore rules, Approver approver, Mode mode) {
        this.engine = engine;
        this.rules = rules;
        this.approver = approver;
        this.mode = mode;
    }

    public Mode mode() {
        return mode;
    }

    /** Unattended is only safe together with a container. So nobody gets into it or out of it later. */
    public void setMode(Mode mode) {
        if (mode == Mode.UNATTENDED || this.mode == Mode.UNATTENDED) {
            throw new IllegalArgumentException("The mode unattended belongs to background tasks. It cannot be switched.");
        }
        this.mode = mode;
    }

    public Verdict check(String callId, String tool, Access access, Proposal proposal) throws InterruptedException {
        var query = new PermissionQuery(tool, access, proposal.subject());
        try {
            return switch (engine.check(query, mode, rules.rules())) {
                case Decision.Allow allow -> new Verdict(true, "allowed", allow.why(), "");
                case Decision.Deny deny -> new Verdict(false, "denied", deny.why(),
                        "Not allowed (" + deny.why() + ")."
                                + (mode == Mode.UNATTENDED ? NOBODY_THERE : NO_DETOURS));
                case Decision.Ask ask -> askUser(callId, query, proposal, ask);
            };
        } catch (RuntimeException e) {
            // If the check itself is broken, the answer is no.
            return new Verdict(false, "denied", "permission check failed: " + e, "The permission check failed, so "
                    + "nothing was done. This is a problem of the program, not of your call. Tell the user.");
        }
    }

    private Verdict askUser(String callId, PermissionQuery query, Proposal proposal, Decision.Ask ask)
            throws InterruptedException {
        Rule always = ask.fromRule() ? null : ruleForAlways(query);
        var request = new ApprovalRequest(callId, query.tool(), proposal.title(), ask.why(), proposal.preview(), always);
        Approver.Answer answer;
        oneQuestionAtATime.lockInterruptibly();
        try {
            answer = approver.ask(request);
        } finally {
            oneQuestionAtATime.unlock();
        }
        return switch (answer) {
            case Approver.AllowOnce once -> new Verdict(true, "allowed once by the user", ask.why(), "");
            case Approver.AllowAlways forever -> {
                String decision = "allowed always by the user";
                try {
                    if (always != null) rules.remember(always);
                } catch (IOException e) {
                    decision = "allowed once by the user (the rule could not be saved: " + e.getMessage() + ")";
                }
                yield new Verdict(true, decision, ask.why(), "");
            }
            case Approver.Deny deny -> new Verdict(false, "denied by the user", ask.why(),
                    "This was not approved." + (deny.reason().isBlank() ? "" : " Reason: " + deny.reason() + ".")
                            + NO_DETOURS);
        };
    }

    /** The narrowest rule: exactly this command or this file. */
    private static Rule ruleForAlways(PermissionQuery query) {
        boolean isEdit = query.access() == Access.EDIT;
        // A file that is really called "*" would otherwise turn into a rule for all files.
        if (isEdit && Stream.of("*", "?", "{", "}", ",").anyMatch(query.subject()::contains)) return null;
        if (!isEdit) return new Rule(Rule.Effect.ALLOW, query.tool(), query.subject());
        // Without a slash, a pattern matches this name in every folder.
        String pattern = query.subject().contains("/") ? query.subject() : "./" + query.subject();
        return new Rule(Rule.Effect.ALLOW, "Edit", pattern);
    }
}
