import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    id("com.google.gms.google-services")
    id("com.google.firebase.crashlytics")
}

val localProperties = Properties()
val localPropertiesFile = rootProject.file("local.properties")
if (localPropertiesFile.exists()) {
    localPropertiesFile.inputStream().use { localProperties.load(it) }
}
val mapsApiKey = localProperties.getProperty("MINGALARPAR_MAPS_API_KEY")
    ?: localProperties.getProperty("MAPS_API_KEY")
    ?: ""

val appwriteProjectId = "6ae4b0900030be62d5e3"
val appwriteEndpoint = "https://api.kaitykoko.net/v1"
    
val signingProperties = Properties()
val signingPropertiesFile = providers.gradleProperty("MINGALARPAR_SIGNING_PROPERTIES")
    .orNull
    ?.takeIf { it.isNotBlank() }
    ?.let(::file)
    ?: file("${System.getProperty("user.home")}/.config/google-play-upload-keys-v1/mingalarpar/signing.properties")
val hasReleaseSigning = signingPropertiesFile.isFile.also { available ->
    if (available) {
        signingPropertiesFile.inputStream().use(signingProperties::load)
    }
}
fun signingProperty(name: String): String =
    signingProperties.getProperty(name)?.trim().orEmpty()

android {
    namespace = "com.chris.mingalarpar"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.chris.mingalarpar"
        minSdk = 24
        targetSdk = 36
        versionCode = 56
        versionName = "1.8.3"
        testBuildType = "release"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        manifestPlaceholders["MAPS_API_KEY"] = mapsApiKey

        buildConfigField("String", "APPWRITE_PROJECT_ID", "\"$appwriteProjectId\"")
        buildConfigField("String", "APPWRITE_ENDPOINT", "\"$appwriteEndpoint\"")
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                val configuredStore = signingProperty("storeFile")
                require(configuredStore.isNotBlank()) {
                    "Missing storeFile in ${signingPropertiesFile.absolutePath}"
                }
                storeFile = file(configuredStore)
                storePassword = signingProperty("storePassword")
                keyAlias = signingProperty("keyAlias")
                keyPassword = signingProperty("keyPassword")
                require(storeFile?.isFile == true) {
                    "Release keystore not found: $configuredStore"
                }
                require(!storePassword.isNullOrBlank() && !keyAlias.isNullOrBlank() && !keyPassword.isNullOrBlank()) {
                    "Incomplete release signing properties in ${signingPropertiesFile.absolutePath}"
                }
            }
        }
    }

    buildTypes {
        release {
            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            } else {
                logger.warn(
                    "Release signing is not configured. Run the V26 security patch " +
                        "or provide -PCALLMETAXI_SIGNING_PROPERTIES=/secure/path.properties"
                )
            }
        }

        

        

        
}

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
buildFeatures {
        compose = true
        buildConfig = true
        resValues = true
    }
}

tasks.matching { task ->
    task.name.startsWith("assembleRelease", ignoreCase = true) ||
        task.name.startsWith("bundleRelease", ignoreCase = true) ||
        task.name.startsWith("packageRelease", ignoreCase = true)
}.configureEach {
    doFirst {
        check(hasReleaseSigning) {
            "Release signing is not configured. Expected ${signingPropertiesFile.absolutePath}"
        }
    }
}

dependencies {
    implementation(project(":core"))
    implementation("org.maplibre.gl:android-sdk:13.7.1")
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)

    implementation("androidx.concurrent:concurrent-futures:1.2.0")
    implementation("androidx.concurrent:concurrent-futures-ktx:1.2.0")

    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.0")
    implementation("androidx.navigation:navigation-compose:2.7.7")

    testImplementation(libs.junit)
    testImplementation("org.json:json:20231013")
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(platform("com.google.firebase:firebase-bom:32.7.0"))

    implementation("com.google.firebase:firebase-crashlytics")
    implementation("com.google.android.gms:play-services-maps:18.2.0")
    implementation("com.google.android.gms:play-services-location:21.1.0")
    implementation("com.google.maps.android:maps-compose:4.3.0")
    implementation("androidx.compose.material:material-icons-extended:1.5.4")
    implementation("com.google.firebase:firebase-messaging-ktx:24.0.1")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("androidx.lifecycle:lifecycle-process:2.8.7")



    implementation(files("libs/callme-appwrite-5.0.0-realtime-safe.aar"))
    implementation(platform("com.squareup.okhttp3:okhttp-bom:4.12.0"))
    implementation("com.squareup.okhttp3:okhttp")
    implementation("com.squareup.okhttp3:logging-interceptor")
    implementation("com.google.code.gson:gson:2.10.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.1")
    implementation("androidx.browser:browser:1.7.0")
}
