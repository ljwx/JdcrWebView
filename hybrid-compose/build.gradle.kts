import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.multiplatform.library)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.kotlin.compose)
    `maven-publish`
}

group = providers.gradleProperty("group").getOrElse("com.github.jdcr")
version = providers.gradleProperty("version").getOrElse("1.0.0-SNAPSHOT")

kotlin {
    compilerOptions { freeCompilerArgs.add("-Xexpect-actual-classes") }
    jvmToolchain(17)
    android {
        namespace = "com.jdcr.hybrid.compose"
        compileSdk { version = release(37) { minorApiLevel = 1 } }
        minSdk = 24
        withHostTest {}
        compilerOptions { jvmTarget = JvmTarget.JVM_11 }
    }
    iosArm64()
    iosSimulatorArm64()
    sourceSets {
        commonTest.dependencies { implementation(kotlin("test")) }
        named("androidHostTest") { dependencies { implementation(libs.junit) } }
        androidMain.dependencies { implementation(libs.androidx.lifecycle.runtime.compose) }
        commonMain.dependencies {
            api(project(":jdcrhybrid"))
            api(libs.compose.ui)
        }
    }
}

// JitPack 会去掉 iOS 元数据 URL 中的 classifier，两个文件名均提供相同内容。
publishing.publications.withType<MavenPublication>().configureEach {
    if (name.startsWith("ios")) {
        val metadata = "${name}MetadataElements"
        artifact(providers.provider { tasks.getByName(metadata).outputs.files.singleFile }) {
            extension = "jar"
            builtBy(providers.provider { tasks.getByName(metadata) })
        }
        pom.packaging = "klib"
    }
}
