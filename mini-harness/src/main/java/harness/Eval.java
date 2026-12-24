package harness;

import java.nio.file.*;
import java.util.List;
import java.util.Map;

/** Measures the harness: change one thing (prompt, tool, model, limits), run again, compare. */
class Eval {
    interface Check { boolean passes(Path root) throws Exception; }

    record Task(String name, Map<String, String> files, String prompt, Check check) {}

    static final List<Task> TASKS = List.of(
            new Task("create-file", Map.of(),
                    "Create hello.txt containing exactly: hello harness",
                    root -> Files.readString(root.resolve("hello.txt")).strip().equals("hello harness")),
            new Task("fix-bug", Map.of("Calc.java", "class Calc {\n    static int add(int a, int b) { return a - b; }\n}\n"),
                    "The add method gives wrong results. Fix it.",
                    root -> Files.readString(root.resolve("Calc.java")).replace(" ", "").matches("(?s).*return(a\\+b|b\\+a);.*")),
            new Task("find-info", Map.of("a.txt", "nothing here", "conf/app.properties", "name=demo\nport=9137\n"),
                    "Find the configured port and write only the number to answer.txt",
                    root -> Files.readString(root.resolve("answer.txt")).strip().equals("9137")));

    static void run(Llm llm) throws Exception {
        int passed = 0;
        for (Task task : TASKS) {
            Path root = Files.createTempDirectory("harness-eval-");
            for (var file : task.files().entrySet()) {
                Path path = root.resolve(file.getKey());
                Files.createDirectories(path.getParent());
                Files.writeString(path, file.getValue());
            }
            long before = llm.totalTokens();
            // Nobody is watching, so file edits in the temp folder are allowed but shell commands are not.
            Main.newAgent(llm, root, (tool, details) -> !tool.equals("run_command")).run(task.prompt());
            boolean ok;
            try {
                ok = task.check().passes(root);
            } catch (NoSuchFileException e) {
                ok = false;
            }
            if (ok) passed++;
            System.out.printf("%s %-12s %d tokens  (%s)%n", ok ? "PASS" : "FAIL", task.name(), llm.totalTokens() - before, root);
        }
        System.out.println(passed + "/" + TASKS.size() + " passed");
    }
}
