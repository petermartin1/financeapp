plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
    alias(libs.plugins.kotlinSerialization)
    alias(libs.plugins.kover)
}

kotlin {
    jvm("desktop")

    sourceSets {
        val commonMain by getting {
            dependencies {
                implementation(compose.runtime)
                implementation(compose.foundation)
                implementation(compose.material3)
                implementation(compose.materialIconsExtended)
                implementation(compose.ui)
                implementation(compose.components.resources)

                implementation(libs.kotlinx.coroutines.core)
                implementation(libs.kotlinx.datetime)
                implementation(libs.kotlinx.serialization.json)

                // H2 Database with encryption support
                implementation(libs.h2.database)

                // Exposed ORM
                implementation(libs.exposed.core)
                implementation(libs.exposed.dao)
                implementation(libs.exposed.jdbc)
                implementation(libs.exposed.kotlin.datetime)

                implementation(libs.ktor.client.core)
                implementation(libs.ktor.client.content.negotiation)
                implementation(libs.ktor.serialization.json)

                implementation(libs.koin.core)
                implementation(libs.koin.compose)

                // Argon2id key derivation
                implementation(libs.bouncycastle)
            }
        }

        val desktopMain by getting {
            dependencies {
                implementation(libs.ktor.client.okhttp)
            }
        }

        val commonTest by getting {
            dependencies {
                implementation(kotlin("test"))
                implementation(libs.kotlinx.coroutines.test)
                implementation(libs.turbine)
                // Ktor MockEngine: exercise the real Yahoo client without the network.
                implementation(libs.ktor.client.mock)
            }
        }

        val desktopTest by getting {
            dependencies {
                implementation(kotlin("test"))
                implementation(kotlin("test-junit"))
                // Compose UI tests (createComposeRule) run headless on the desktop JVM.
                implementation(compose.desktop.uiTestJUnit4)
                implementation(compose.desktop.currentOs)
            }
        }
    }
}

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompilationTask<*>>().configureEach {
    compilerOptions.freeCompilerArgs.add("-Xexpect-actual-classes")
}

// Run tests headless so UI tests never open windows or steal focus on the desktop.
tasks.withType<Test>().configureEach {
    systemProperty("java.awt.headless", "true")
    // macOS: no Dock icon or focus stealing from test JVMs.
    systemProperty("apple.awt.UIElement", "true")
    // Each test keeps its in-memory H2 database alive (DB_CLOSE_DELAY=-1) and the Compose UI tests
    // add more; the 512 MB default heap runs out.
    maxHeapSize = "2g"
    // Those databases are never closed, so a single JVM running the whole suite fills even 2 GB
    // (about 1,700 databases by the end). A fresh test JVM every 100 classes caps the build-up.
    forkEvery = 100
    // Several test JVMs at once (each may use the 2 GB above), leaving most cores and memory free.
    maxParallelForks = (Runtime.getRuntime().availableProcessors() / 3).coerceIn(1, 4)
    // TODO 7.1: the large-ledger timing test is opt-in (-Pperf), so the normal suite stays fast.
    systemProperty("financeapp.perf", if (project.hasProperty("perf")) "true" else "false")
    // TODO 7.6: more random sequences (-PrandomRuns=500), or one again (-PrandomSeed=1234).
    // TODO 5.7: check category guesses against an exported file (-PguessCsv=/path/to/transactions.csv).
    for (name in listOf("randomRuns", "randomSeed", "guessCsv")) {
        project.findProperty(name)?.let { systemProperty("financeapp.$name", it) }
    }
}
