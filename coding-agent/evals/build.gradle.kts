plugins {
    application
}

repositories {
    mavenCentral()
}

dependencies {
    implementation(project(":engine"))
    implementation("com.fasterxml.jackson.core:jackson-databind:2.21.9")

    testImplementation("org.junit.jupiter:junit-jupiter:5.14.5")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

java {
    toolchain { languageVersion = JavaLanguageVersion.of(21) }
}

application {
    mainClass = "agent.evals.EvalMain"
}

tasks.withType<JavaCompile> {
    options.encoding = "UTF-8"
}

tasks.test {
    useJUnitPlatform()
    inputs.dir("tasks")
    inputs.dir("variants")
    environment("ANTHROPIC_API_KEY", "test-key-of-the-build") // can never reach the real API
    testLogging {
        events("passed", "failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
