plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "co.mcpos.android"
    compileSdk = 35
    defaultConfig {
        applicationId = "co.mcpos.android"
        minSdk = 29
        targetSdk = 35
        versionCode = 14
        versionName = "0.2.11-alpha"
        val key = providers.gradleProperty("mcposPublicKey").orNull ?: ""
        require(key.isEmpty() || key.matches(Regex("sb_publishable_[A-Za-z0-9_-]+"))) { "Only a Supabase publishable client key is supported." }
        buildConfigField("String", "SUPABASE_PUBLIC_KEY", "\"" + key + "\"")
    }
    buildFeatures { buildConfig = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}

dependencies { testImplementation("junit:junit:4.13.2") }
