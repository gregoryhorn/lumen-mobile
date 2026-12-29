plugins {
    id("com.android.application") version "8.13.2"
    id("org.jetbrains.kotlin.android") version "2.3.0"
    id("org.jetbrains.kotlin.plugin.compose") version "2.3.0"
}
android {
    val privateMobile = providers.gradleProperty("privateMobile").orNull == "true"
    namespace = "dev.gregory.lumenlive"
    compileSdk = 36
    defaultConfig {
        applicationId = "dev.gregory.lumenlive"
        minSdk = 30
        targetSdk = 36
        val client = providers.environmentVariable("LUMEN_TRAKT_CLIENT_ID").orNull.orEmpty()
        require(client.isEmpty() || client.matches(Regex("[A-Za-z0-9_-]{32,80}")))
        require(!privateMobile || client.isNotEmpty()) { "Set LUMEN_TRAKT_CLIENT_ID for the private phone build." }
        buildConfigField("String", "TRAKT_CLIENT_ID", "\"$client\"")
        versionCode = 1
        versionName = "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildTypes.getByName("debug") {
        if (providers.gradleProperty("fixtureInstall").orNull == "true") applicationIdSuffix = ".fixture"
    }
    if (providers.gradleProperty("localTvPerf").orNull == "true") {
        buildTypes.getByName("release").signingConfig = signingConfigs.getByName("debug")
    }
    val phoneFixture = providers.gradleProperty("mobileFixture").orNull == "true"
    buildTypes.create("mobile") {
        initWith(buildTypes.getByName("release"))
        matchingFallbacks += listOf("release")
        applicationIdSuffix = if (phoneFixture) ".mobile.fixture" else ".mobile"
        isDebuggable = phoneFixture
        signingConfig = signingConfigs.getByName("debug")
    }
    require(!privateMobile || !phoneFixture) { "The mobile fixture cannot include the private catalogue." }
    if (phoneFixture) sourceSets.getByName("mobile").res.srcDir("src/debug/res")
    androidResources { noCompress += "lumen" }
    providers.gradleProperty("publicCatalogue").orNull?.let { path ->
        val dir = file(path)
        require(dir.listFiles()?.singleOrNull()?.let {
            it.isFile && it.name == "public-catalogue.lumen" && it.length() > 8
        } == true) { "The public catalogue directory must contain only public-catalogue.lumen." }
        sourceSets.getByName("main").assets.srcDir(dir)
    }
    val catalogue = providers.gradleProperty("privateCatalogue").orNull
        ?: if (privateMobile) file("${System.getProperty("user.home")}/.local/share/lumen-live/private-seed").path else null
    catalogue?.let { path ->
        val dir = file(path)
        val privateTv = providers.gradleProperty("localTvPerf").orNull == "true"
        require((privateTv || privateMobile) &&
            dir.listFiles()?.singleOrNull()?.let { it.isFile && it.name == "catalogue.lumen" && it.length() > 8 } == true) {
            "The private catalogue directory must contain only catalogue.lumen."
        }
        if (privateTv) sourceSets.getByName("release").assets.srcDir(dir)
        if (!phoneFixture) sourceSets.getByName("mobile").assets.srcDir(dir)
    }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.12.00"))
    implementation("androidx.activity:activity-compose:1.12.2")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.ui:ui-viewbinding")
    implementation("dev.hermes.tvui:tv-compose:0.1.0-motion.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.code.gson:gson:2.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    val media3 = "1.9.0"
    for (part in listOf("exoplayer", "exoplayer-hls", "ui", "datasource-okhttp")) {
        implementation("androidx.media3:media3-$part:$media3")
    }
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
    androidTestImplementation(platform("androidx.compose:compose-bom:2025.12.00"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
}
