plugins {
    kotlin("jvm")
}

@Suppress("UnstableApiUsage") // the test-suites DSL is incubating in this Gradle line
testing {
    suites {}
}
