import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.compose.multiplatform)
}

group = "com.nihil.music"
version = "1.0.0"

java {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(libs.compose.multiplatform.material3)
    implementation(libs.compose.multiplatform.icons)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.swing)
}

compose.desktop {
    application {
        mainClass = "com.nihil.music.desktop.MainKt"

        nativeDistributions {
            targetFormats(TargetFormat.Msi, TargetFormat.Exe)
            packageName = "NihilMusic"
            packageVersion = "1.0.0"
            description = "Nihil Music"
            vendor = "Arcanihil"
            copyright = "© 2026 Arcanihil"

            windows {
                menuGroup = "Nihil Music"
                shortcut = true
                iconFile.set(project.file("src/main/resources/nihil_music.ico"))
            }
            modules("java.net.http", "jdk.crypto.ec")
        }
        jvmArgs(
            "-Xms32m",
            "-Xmx256m",
            "-XX:+UseG1GC",
            "-XX:MinHeapFreeRatio=15",
            "-XX:MaxHeapFreeRatio=35",
        )
    }
}
