// Builds the VS Code extension with npm, so that one Gradle command builds and tests everything.
plugins {
    base
}

evaluationDependsOn(":engine")

val npm = if (System.getProperty("os.name").startsWith("Windows")) "npm.cmd" else "npm"

val npmInstall = tasks.register<Exec>("npmInstall") {
    inputs.files("package.json", "package-lock.json")
    outputs.file("node_modules/.package-lock.json")
    commandLine(npm, "ci", "--no-audit", "--no-fund")
}

val compile = tasks.register<Exec>("compile") {
    dependsOn(npmInstall)
    inputs.files("package.json", "tsconfig.json", fileTree("src"), fileTree("test"), fileTree("webview"))
    outputs.dir("out")
    commandLine(npm, "run", "build")
}

/** The extension brings the engine along: all jars in one folder. */
val copyEngine = tasks.register<Sync>("copyEngine") {
    from(project(":engine").tasks.named("installDist")) {
        include("agent/lib/*.jar")
        include("lib/*.jar")
        eachFile { path = name }
        includeEmptyDirs = false
    }
    into("engine/lib")
}

val unitTest = tasks.register<Exec>("unitTest") {
    dependsOn(compile)
    commandLine(npm, "test")
}

tasks.assemble { dependsOn(compile, copyEngine) }
tasks.check { dependsOn(unitTest) }

tasks.register<Exec>("vscodeTest") {
    description = "Runs the extension in a real VS Code against a fake API. Opens a window for a moment. Free."
    group = "verification"
    dependsOn(tasks.assemble)
    commandLine(npm, "run", "test:vscode")
}
