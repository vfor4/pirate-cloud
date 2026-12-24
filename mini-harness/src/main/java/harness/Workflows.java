package harness;

import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * The five workflow patterns from "Building effective agents".
 * In a workflow YOUR CODE decides the steps. In Agent.java THE MODEL decides them.
 */
class Workflows {
    private static final String WRITER = "You are a clear, concise writer. Reply with the requested content only.";
    private final Llm llm;

    Workflows(Llm llm) {
        this.llm = llm;
    }

    String run(String name, String input) throws Exception {
        return switch (name) {
            case "chain" -> chain(input);
            case "route" -> route(input);
            case "parallel" -> parallel(input);
            case "vote" -> vote(input);
            case "orchestrate" -> orchestrate(input);
            case "evaluate" -> evaluate(input);
            default -> throw new IllegalArgumentException("Unknown workflow: " + name);
        };
    }

    /** 1. Prompt chaining: each step uses the previous output, with a check in plain code between steps. */
    String chain(String topic) {
        String outline = llm.ask(WRITER, "Write an outline of 3 to 5 bullet points, one per line starting with '- ', for: " + topic);
        long bullets = outline.lines().filter(line -> line.startsWith("- ")).count();
        if (bullets < 3 || bullets > 5) throw new IllegalStateException("Gate failed, bad outline:\n" + outline);
        log("outline passed the gate:\n" + outline);
        return llm.ask(WRITER, "Write a short article that follows this outline:\n" + outline);
    }

    /** 2. Routing: classify first, then use a specialized prompt. */
    String route(String question) {
        String label = llm.ask("Classify the question. Reply with exactly one word: code, math or general.", question)
                .strip().toLowerCase();
        log("routed to: " + label);
        String specialist = switch (label) {
            case "code" -> "You are a senior programmer. Answer with a short, working example.";
            case "math" -> "You are a math tutor. Show each step, then the final answer.";
            default -> "You are a helpful assistant. Answer briefly.";
        };
        return llm.ask(specialist, question);
    }

    /** 3a. Parallelization by sectioning: different views of the same input at the same time. */
    String parallel(String text) throws Exception {
        List<String> views = List.of("correctness", "security", "readability");
        List<String> reviews = inParallel(views.stream()
                .map(view -> ask("You review only the " + view + " of what you are given. Be brief.", text)).toList());
        var report = new StringBuilder();
        for (int i = 0; i < views.size(); i++) report.append("## ").append(views.get(i)).append('\n').append(reviews.get(i)).append("\n\n");
        return report.toString();
    }

    /** 3b. Parallelization by voting: the same question several times, and the majority wins. */
    String vote(String question) throws Exception {
        var voter = ask("Answer the yes/no question. Reply with exactly one word: yes or no.", question);
        List<String> votes = inParallel(List.of(voter, voter, voter));
        long yes = votes.stream().filter(v -> v.strip().toLowerCase().startsWith("yes")).count();
        return (yes >= 2 ? "yes" : "no") + " (" + yes + " of 3 voted yes)";
    }

    /** 4. Orchestrator-workers: the model picks the subtasks, workers do them, the model combines them. */
    String orchestrate(String goal) throws Exception {
        String plan = llm.ask("You split work into independent subtasks.",
                "Split this into 2 to 4 subtasks, one per line, with no other text:\n" + goal);
        List<String> subtasks = plan.lines().filter(line -> !line.isBlank()).limit(4).toList();
        log("subtasks:\n" + String.join("\n", subtasks));
        List<String> results = inParallel(subtasks.stream()
                .map(task -> ask(WRITER, "Overall goal: " + goal + "\nDo only this subtask: " + task)).toList());
        return llm.ask(WRITER, "Combine these parts into one answer to: " + goal + "\n\n" + String.join("\n\n---\n\n", results));
    }

    /** 5. Evaluator-optimizer: one call writes, another judges, until it passes or we run out of tries. */
    String evaluate(String task) {
        String draft = llm.ask(WRITER, task);
        for (int round = 1; round <= 3; round++) {
            String verdict = llm.ask("You are a strict reviewer. If the draft fully meets the task, reply with only PASS. "
                    + "Otherwise list what to fix.", "Task: " + task + "\n\nDraft:\n" + draft);
            log("review " + round + ": " + verdict);
            if (verdict.strip().equals("PASS")) return draft;
            draft = llm.ask(WRITER, "Task: " + task + "\n\nDraft:\n" + draft + "\n\nFix these problems:\n" + verdict);
        }
        return draft + "\n\n[Stopped after 3 reviews; this last version was not reviewed]";
    }

    private java.util.concurrent.Callable<String> ask(String system, String prompt) {
        return () -> llm.ask(system, prompt);
    }

    private static List<String> inParallel(List<java.util.concurrent.Callable<String>> calls) throws Exception {
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<String> results = new java.util.ArrayList<>();
            for (Future<String> future : pool.invokeAll(calls)) results.add(future.get());
            return results;
        }
    }

    private static void log(String message) {
        System.out.println("  [workflow] " + message);
    }
}
