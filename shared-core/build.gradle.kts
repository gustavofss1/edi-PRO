plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("org.jetbrains.kotlin.plugin.serialization")
}

kotlin {
    // Shared JVM target consumed cleanly by both :app (Android) and :desktopApp (Zorin OS / macOS / Windows).
    // commonMain is kept 100% pure Kotlin (zero java.* / android.*) so iosArm64()/iosSimulatorArm64()
    // can be enabled directly on macOS without changing any shared domain/math/serialization code.
    jvm {
        compilations.all {
            kotlinOptions.jvmTarget = "17"
        }
    }

    sourceSets {
        val commonMain by getting {
            dependencies {
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
                implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
            }
        }
        val commonTest by getting {
            dependencies {
                implementation(kotlin("test"))
            }
        }
        val jvmMain by getting {
            dependencies {
                // Uses standard JVM networking/zip/file APIs shared by Android & Desktop
            }
        }
        val jvmTest by getting {
            dependencies {
                implementation("junit:junit:4.13.2")
            }
        }
    }
}
