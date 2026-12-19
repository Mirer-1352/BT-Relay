plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

val uiChecks = providers.gradleProperty("uiChecks").orNull == "true"

android {
    namespace = "com.blelay"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.blelay"
        minSdk = 35
        targetSdk = 37
        versionCode = 20301
        versionName = "2.3.1"
        testInstrumentationRunner = "com.blelay.protocol.LoopbackInstrumentation"
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        debug { applicationIdSuffix = ".debug" }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true; buildConfig = true }
    if (uiChecks) {
        testOptions.unitTests.isIncludeAndroidResources = true
    }
    sourceSets {
        getByName("test").kotlin.directories.add("src/sharedTest/kotlin")
        if (uiChecks) getByName("test").kotlin.directories.add("src/uiCheck/kotlin")
        getByName("androidTest").kotlin.directories.add("src/sharedTest/kotlin")
    }
}

abstract class PackageLicenses : DefaultTask() {
    @get:InputFiles @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val licenses: ConfigurableFileCollection
    @get:OutputDirectory
    abstract val output: DirectoryProperty

    @TaskAction fun copyLicenses() {
        val folder = output.get().asFile.apply { mkdirs() }
        licenses.forEach { it.copyTo(folder.resolve(it.name), overwrite = true) }
    }
}
androidComponents.onVariants { variant ->
    val notices = tasks.register<PackageLicenses>("package${variant.name.replaceFirstChar(Char::uppercase)}Licenses") {
        licenses.from(rootProject.files("LICENSE", "NOTICE", "licenses/Apache-2.0.txt"))
    }
    variant.sources.assets?.addGeneratedSourceDirectory(notices, PackageLicenses::output)
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.material3)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.bcprov)
    compileOnly(libs.xposed.api)
    testImplementation(libs.junit)
    if (uiChecks) {
        testImplementation("org.robolectric:robolectric:4.18")
        testImplementation("androidx.compose.ui:ui-test-junit4")
        debugImplementation("androidx.compose.ui:ui-test-manifest")
    }
}

if (uiChecks) tasks.withType<Test>().configureEach {
    maxHeapSize = "2800m"
    systemProperty("robolectric.dependency.repo.url", "https://repo.maven.apache.org/maven2")
    systemProperty("maven.repo.local", System.getenv("BTRELAY_TEST_MAVEN")
        ?: layout.buildDirectory.dir("robolectric/repository").get().asFile.absolutePath)
    systemProperty("user.home", layout.buildDirectory.dir("robolectric/home").get().asFile.absolutePath)
    systemProperty("btrelay.snapshots", layout.buildDirectory.dir("reports/ui").get().asFile.absolutePath)
    environment("NATIVE_RUNTIME_TMPDIR", System.getenv("TEMP") ?: System.getProperty("java.io.tmpdir"))
}
