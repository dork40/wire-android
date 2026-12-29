import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Release signing lives OUTSIDE the repo. keystore.properties (gitignored) points at it:
//   storeFile=/abs/path/wire-android.jks  storePassword=...  keyAlias=wire  keyPassword=...
val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
val hasReleaseKey = keystoreProps.getProperty("storeFile") != null

// The unit tests run on this computer and need the voice code (libopus) built for it as well.
val hostOpusDir = layout.buildDirectory.dir("host-opus")
val hostOpus by tasks.registering(Exec::class) {
    val source = file("src/main/cpp"); val out = hostOpusDir.get().asFile
    inputs.dir(source); outputs.file(File(out, "libwireopus.so"))
    environment("JAVA_HOME", System.getProperty("java.home"))
    commandLine("sh", "-c", "cmake -S '$source' -B '$out' -DCMAKE_BUILD_TYPE=Release -DCMAKE_C_FLAGS=-w >/dev/null && cmake --build '$out' --target wireopus -j 3 >/dev/null")
}

android {
    namespace = "net.dork40.wire"
    compileSdk = 35

    // Any lint warning not in lint-baseline.xml fails CI. Version-nag checks change with the
    // runner's SDK/Maven state, not with our code, so they stay off; bumps are done by hand.
    lint {
        disable += setOf("OldTargetApi", "GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion")
        baseline = file("lint-baseline.xml")
        warningsAsErrors = true
        abortOnError = true
    }

    defaultConfig {
        applicationId = "net.dork40.wire"
        minSdk = 29
        targetSdk = 35
        versionCode = 105
        versionName = "1.1.0-test3"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    ndkVersion = "27.0.12077973"
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.22.1" } }
    defaultConfig { externalNativeBuild { cmake { targets("wireopus"); cFlags("-O3") } } }

    signingConfigs {
        if (hasReleaseKey) {
            create("release") {
                storeFile = file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = if (hasReleaseKey) signingConfigs.getByName("release") else null
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true; buildConfig = true }
    packaging { resources { excludes += setOf("META-INF/versions/9/OSGI-INF/MANIFEST.MF", "META-INF/DEPENDENCIES") } }
    testOptions { unitTests.isIncludeAndroidResources = true; unitTests.all {
        it.systemProperty("wire.src", System.getenv("WIRE_SRC") ?: "")
        it.dependsOn(hostOpus)
        it.systemProperty("java.library.path", hostOpusDir.get().asFile.path)
    } }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("io.getstream:stream-webrtc-android:1.3.10")
    implementation("org.bouncycastle:bcprov-jdk18on:1.80")
    implementation("org.bouncycastle:bctls-jdk18on:1.80")
    implementation("io.coil-kt:coil-compose:2.7.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation(composeBom)
    testImplementation("androidx.compose.ui:ui-test-junit4")
    // Without its newer Bouncy Castle: the crypto tests have to run on the version the app ships.
    testImplementation("org.robolectric:robolectric:4.18.1") { exclude(group = "org.bouncycastle") }
    testImplementation("org.json:json:20240303")
    // On a device or emulator only: ./gradlew connectedDebugAndroidTest (what is really drawn, see ShareViewTest)
    androidTestImplementation("androidx.test:runner:1.5.0")
    androidTestImplementation("androidx.test:core:1.5.0")
}
