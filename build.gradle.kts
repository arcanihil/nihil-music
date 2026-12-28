plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.compose.multiplatform) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.hilt.android) apply false
}

// Keep Gradle build/ folders out of Google Drive-synced Desktop on Windows to prevent
// AccessDeniedException / "Unable to delete directory" file-locking errors.
// Portable: CI, Linux/macOS, and clones outside \Desktop\ keep the standard local build/ folder.
allprojects {
    val isWindows = System.getProperty("os.name").orEmpty().contains("win", ignoreCase = true)
    val inDesktop = rootProject.projectDir.absolutePath.contains("\\Desktop\\", ignoreCase = true)
    if (isWindows && inDesktop && System.getenv("CI").isNullOrBlank()) {
        val localRoot = File(System.getProperty("user.home"), ".gradle-builds/${rootProject.name}")
        val rel = if (this == rootProject) "root" else path.removePrefix(":").replace(":", "/")
        layout.buildDirectory.set(File(localRoot, rel))
    }
}
