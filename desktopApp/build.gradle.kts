import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("org.jetbrains.compose")
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

sourceSets {
    main {
        // Share all 90 bundled Google Fonts directly from app/src/main/assets with zero duplication!
        resources.srcDir(rootProject.file("app/src/main/assets"))
    }
}

dependencies {
    implementation(project(":shared-core"))
    implementation(compose.desktop.linux_x64)
    implementation(compose.material3)
    implementation(compose.materialIconsExtended)

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")

    // Native Linux x64 / macOS / Windows ONNX Runtime JVM (exact same OrtSession API as Android!)
    implementation("com.microsoft.onnxruntime:onnxruntime:1.20.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
}

tasks.register<Jar>("packageUberJar") {
    group = "distribution"
    description = "Builds a single self-contained Uber-JAR for Zorin OS Linux x64 (.deb packaging)"
    archiveBaseName.set("edipro-desktop")
    archiveClassifier.set("linux-x64")
    archiveVersion.set("1.0.0")
    isZip64 = true
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE

    val ciRunNumber = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 20

    manifest {
        attributes(
            "Main-Class" to "com.edipro.desktop.MainKt",
            "Implementation-Title" to "EdiPRO Studio",
            "Implementation-Version" to "2.0.$ciRunNumber"
        )
    }

    from(sourceSets.main.get().output)
    dependsOn(configurations.runtimeClasspath)
    from({
        configurations.runtimeClasspath.get()
            .filter { it.name.endsWith(".jar") }
            .map { zipTree(it) }
    }) {
        exclude(
            "META-INF/*.SF",
            "META-INF/*.DSA",
            "META-INF/*.RSA",
            "META-INF/LICENSE*",
            "META-INF/NOTICE*",
            "ai/onnxruntime/native/osx-*/**",
            "ai/onnxruntime/native/win-*/**",
            "ai/onnxruntime/native/linux-aarch64/**"
        )
    }
}
