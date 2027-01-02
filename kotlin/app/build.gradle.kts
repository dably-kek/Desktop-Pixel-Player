plugins {
    kotlin("jvm")
    id("org.jetbrains.compose")
    id("org.jetbrains.kotlin.plugin.compose")
}

group = "com.pixelplayer"
version = rootProject.file("../VERSION").readText().trim().ifEmpty { "0.0.0" }

kotlin {
    jvmToolchain(21)
}

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(compose.components.resources)
    // JNA maps the pure C ABI exported by rust/src/ffi_c.rs (no JNI glue).
    implementation("net.java.dev.jna:jna:5.15.0")

    testImplementation(kotlin("test"))
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
}

compose.desktop {
    application {
        mainClass = "com.pixelplayer.app.MainKt"

        nativeDistributions {
            // Packaging is intentionally deferred until feature parity.
            // targetFormats(...) will be configured when release packaging is wired.
            packageName = "PixelPlayer"
            packageVersion = version.toString()
        }
    }
}
