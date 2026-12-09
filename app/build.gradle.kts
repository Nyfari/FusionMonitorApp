plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "br.com.nyfari.fusionmonitorapp"
    compileSdk {
        version = release(36) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "br.com.nyfari.fusionmonitorapp"
        minSdk = 17
        targetSdk = 36
        versionCode = 12
        versionName = "0.12.0-Alpha"

        // Necessário para evitar o limite de 64k métodos no Android 4.2 (Dalvik)
        multiDexEnabled = true

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            optimization {
                enable = false
            }
        }
    }

    buildFeatures {
        viewBinding = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }
}

dependencies {
    // Versões fixadas para manter compatibilidade com API 17 (Android 4.2)
    //noinspection NewerVersionAvailable
    implementation("androidx.activity:activity-ktx:1.8.2")
    //noinspection NewerVersionAvailable
    implementation("androidx.appcompat:appcompat:1.6.1")
    //noinspection NewerVersionAvailable
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    //noinspection NewerVersionAvailable
    implementation("androidx.core:core-ktx:1.12.0")
    //noinspection NewerVersionAvailable
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    //noinspection NewerVersionAvailable
    implementation("com.google.android.material:material:1.10.0")

    // Transporte WebSocket RFC 6455 (OkHttp 3.12.x LTS suporta API 9+ sem StandardCharsets),
    // descoberta mDNS e decodificação QR offline em versões livres de APIs >= 19
    //noinspection NewerVersionAvailable
    implementation("com.squareup.okhttp3:okhttp:3.12.13")
    //noinspection NewerVersionAvailable
    implementation("org.jmdns:jmdns:3.6.5")
    //noinspection NewerVersionAvailable
    implementation("com.google.zxing:core:3.3.3")

    // Suporte ao Multidex para API inferior a 21
    //noinspection UseTomlInstead
    implementation("androidx.multidex:multidex:2.0.1")

    testImplementation(libs.junit)
    // Implementação pura de org.json para testes locais na JVM (no APK usa a nativa do Android)
    //noinspection NewerVersionAvailable
    testImplementation("org.json:json:20260814")
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
}