package agent.evals;

import agent.config.Config;
import agent.llm.PriceTable;
import agent.tools.Container;
import agent.tools.Processes;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Without {@code --approve} it only shows what a run would cost. */
public final class EvalMain {

    private static final String HELP = """
            Options
              --variants a,b     default: all in evals/variants, and "unattended"
              --tasks a,b        default: all in evals/tasks
              --runs <n>         how often each task runs with each variant. Default: 3
              --parallel <n>     default: 3
              --approve <usd>    really run. No run starts that could go over this amount
              --report <folder>  only show the report of an earlier run""";

    // My guess for a typical run, from the size of the tasks. Compare it with the first real report.
    private static final int NEW_TOKENS = 15_000;
    private static final int CACHED_TOKENS = 90_000;
    private static final int OUTPUT_TOKENS = 4_000;

    public static void main(String[] args) throws Exception {
        var out = new PrintStream(System.out, true, StandardCharsets.UTF_8);
        try {
            run(args, out);
        } catch (IllegalArgumentException e) {
            out.println("Error: " + e.getMessage() + "\n" + HELP);
            System.exit(2);
        }
        System.exit(0); // the SDK's threads would keep the program alive
    }

    private static void run(String[] args, PrintStream out) throws IOException, InterruptedException {
        Path root = Path.of("").toAbsolutePath();
        List<String> variantNames = null;
        List<String> taskNames = null;
        int runs = 3;
        int parallel = 3;
        double approved = 0;
        for (int i = 0; i < args.length; i += 2) {
            if (i + 1 == args.length) throw new IllegalArgumentException(args[i] + " needs a value");
            String value = args[i + 1];
            switch (args[i]) {
                case "--variants" -> variantNames = List.of(value.split(","));
                case "--tasks" -> taskNames = List.of(value.split(","));
                case "--runs" -> runs = Integer.parseInt(value);
                case "--parallel" -> parallel = Integer.parseInt(value);
                case "--approve" -> approved = Double.parseDouble(value);
                case "--report" -> {
                    out.println(Report.of(EvalRunner.read(Path.of(value))));
                    return;
                }
                default -> throw new IllegalArgumentException("Unknown option " + args[i]);
            }
        }
        List<EvalRunner.Variant> variants = variants(root, variantNames);
        List<EvalTask> tasks = EvalTask.loadAll(root.resolve("tasks"));
        if (taskNames != null) {
            List<String> wanted = taskNames;
            tasks = tasks.stream().filter(task -> wanted.contains(task.name())).toList();
        }
        if (tasks.isEmpty()) throw new IllegalArgumentException("No such task");

        double guess = 0;
        for (var variant : variants) guess += tasks.size() * runs * guessPerRun(variant.config());
        out.printf(Locale.US, "%d variants x %d tasks x %d runs = %d runs. My guess: $%.2f, probably between $%.2f and "
                + "$%.2f.%n", variants.size(), tasks.size(), runs, variants.size() * tasks.size() * runs, guess,
                guess / 2, guess * 2);
        if (approved <= 0) {
            out.println("Nothing was started. To run it, add --approve <usd>. No run starts that could go over that amount.");
            return;
        }
        for (var variant : variants) {
            if (variant.container() == null) continue;
            String problem = Container.problem(Processes.find("docker").orElse(null), variant.container().image());
            if (problem != null) throw new IllegalArgumentException(variant.name() + " needs Docker. " + problem);
        }
        Path folder = root.resolve("results").resolve(
                LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")));
        List<RunResult> results = new EvalRunner(folder, null, approved, out).run(variants, tasks, runs, parallel);
        if (results.isEmpty()) return;
        String report = Report.of(results);
        Files.writeString(folder.resolve("report.md"), report);
        out.println("\n" + report + "\nEverything, also the traces for the Inspector, is in " + folder);
    }

    /**
     * This variant has the settings of the baseline, but works like a background task. It has no file, because the
     * difference is not a setting.
     */
    static final String UNATTENDED = "unattended";
    private static final Container.Settings CONTAINER = new Container.Settings("maven:3-eclipse-temurin-21", 2, 1024);

    static List<EvalRunner.Variant> variants(Path root, List<String> names) throws IOException {
        if (names == null) {
            try (var files = Files.list(root.resolve("variants"))) {
                names = new ArrayList<>(
                        files.map(file -> file.getFileName().toString().replace(".json", "")).sorted().toList());
            }
            names.add(UNATTENDED);
        }
        List<EvalRunner.Variant> variants = new ArrayList<>();
        for (String name : names) {
            if (name.equals(UNATTENDED)) {
                variants.add(new EvalRunner.Variant(name, List.of(root.resolve("eval-config.json")), CONTAINER));
                continue;
            }
            Path file = root.resolve("variants").resolve(name + ".json");
            if (!Files.exists(file)) throw new IllegalArgumentException("No such variant: " + name);
            variants.add(new EvalRunner.Variant(name, List.of(root.resolve("eval-config.json"), file), null));
        }
        return variants;
    }

    private static double guessPerRun(Config config) {
        var prices = new PriceTable(config.prices());
        String model = config.models().main();
        return prices.cost(model, 0, OUTPUT_TOKENS, 0, NEW_TOKENS) + 10 * prices.cost(model, 0, 0, CACHED_TOKENS / 10, 0);
    }
}
