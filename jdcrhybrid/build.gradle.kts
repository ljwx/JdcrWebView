plugins {
    alias(jdcr.plugins.android.library)
    alias(jdcr.plugins.kotlin.android)
    `maven-publish`
}

android {
    namespace = "com.jdcr.hybrid"
    compileSdk = 35

    defaultConfig {
        minSdk = 24

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        consumerProguardFiles("consumer-rules.pro")
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    kotlinOptions {
        jvmTarget = "11"
    }
}

dependencies {
    api(libs.androidx.lifecycle.runtime.ktx)
    api(jdcr.kotlinx.coroutines.core)
    implementation(jdcr.kotlinx.coroutines.android)
    implementation("androidx.webkit:webkit:1.11.0")
    api(jdcr.kotlinx.serialization.json)
    testImplementation(libs.junit)
    api(jdcr.jdcr.log)
}

afterEvaluate {
    publishing {
        publications {
            create<MavenPublication>("release") {
                from(components["release"]) //release debug
                // JitPack 会自动填充 groupId 和 version，
                // 但为了本地测试，你可以保留这些：
                groupId = "com.github.jdcr"
                artifactId = "hybrid"
                version = "1.0.0-SNAPSHOT"
            }
        }
    }
}
