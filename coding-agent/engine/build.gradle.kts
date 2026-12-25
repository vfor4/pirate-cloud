plugins {
    application
}

repositories {
    mavenCentral()
}

dependencies {
    // Used for HTTP, types and streaming only. The agent loop is our own.
    implementation("com.anthropic:anthropic-java:3.27.0")
    // The official MCP SDK, with the part for Jackson 2, because the Anthropic SDK needs that one.
    implementation("io.modelcontextprotocol.sdk:mcp-core:2.2.1")
    implementation("io.modelcontextprotocol.sdk:mcp-json-jackson2:2.2.1")
    runtimeOnly("org.slf4j:slf4j-nop:2.0.16") // the MCP SDK logs through slf4j, we do not need that
    // Same version the MCP SDK brings, so there is only one Jackson on the classpath.
    implementation("com.fasterxml.jackson.core:jackson-databind:2.21.9")

    testImplementation("org.junit.jupiter:junit-jupiter:5.14.5")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

java {
    toolchain { languageVersion = JavaLanguageVersion.of(21) }
}

application {
    applicationName = "agent"
    mainClass = "agent.Main"
}

tasks.withType<JavaCompile> {
    options.encoding = "UTF-8"
}

// Tests that call the real API and cost money. The build only compiles them. Run them with: gradlew :engine:liveTest
val liveTest by sourceSets.creating {
    compileClasspath += sourceSets.main.get().output
    runtimeClasspath += sourceSets.main.get().output
}
configurations["liveTestImplementation"].extendsFrom(configurations.testImplementation.get())
configurations["liveTestRuntimeOnly"].extendsFrom(configurations.testRuntimeOnly.get())

tasks.register<Test>("liveTest") {
    description = "Calls the real API. Needs ANTHROPIC_API_KEY and costs money."
    group = "verification"
    testClassesDirs = liveTest.output.classesDirs
    classpath = liveTest.runtimeClasspath
    outputs.upToDateWhen { false }
    testLogging { showStandardStreams = true }
}

tasks.check {
    dependsOn(tasks.named("compileLiveTestJava"))
}

tasks.test {
    // Some tests start real processes and wait on purpose, so running test classes side by side saves time.
    maxParallelForks = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 4)
    // Unit tests can never reach the real API with this key. One test also checks that it does not leak.
    environment("ANTHROPIC_API_KEY", "test-key-of-the-build")
}

tasks.withType<Test> {
    useJUnitPlatform()
    testLogging {
        events("passed", "failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
