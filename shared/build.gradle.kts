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

// The suite opens hundreds of in-memory H2 databases (DB_CLOSE_DELAY=-1 keeps each alive for the
// JVM's lifetime) plus headless Compose UI tests; the 512m default test heap runs out.
tasks.withType<Test>().configureEach {
    maxHeapSize = "2g"
}

// Run tests headless so UI tests never open windows or steal focus on the desktop.
tasks.withType<Test>().configureEach {
    systemProperty("java.awt.headless", "true")
    // macOS: no Dock icon or focus stealing from test JVMs.
    systemProperty("apple.awt.UIElement", "true")
}
