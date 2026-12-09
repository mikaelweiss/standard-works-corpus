// L1: headless chat state (ChatSession, ChatWorkspace), conversation stores, and Markdown parsing.
// An Android library only so SqliteConversationStore can open the platform SQLite through
// SQLiteOpenHelper; nothing here imports Android UI. Unit tests run on the JVM and exercise the
// same SQL against sqlite-jdbc.
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "dev.openchatui.core"
    compileSdk = 37

    defaultConfig {
        minSdk = 26
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    explicitApi()
}

dependencies {
    api(project(":openchat-models"))
    api(project(":openchat-transports"))

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.sqlite.jdbc)
    testRuntimeOnly(libs.junit.platform.launcher)
}
