import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.multiplatform.library)
    `maven-publish`
}

group = providers.gradleProperty("group").getOrElse("com.github.jdcr")
version = providers.gradleProperty("version").getOrElse("1.0.0-SNAPSHOT")

kotlin {
    compilerOptions { freeCompilerArgs.add("-Xexpect-actual-classes") }
    jvmToolchain(17)
    android {
        namespace = "com.jdcr.hybrid"
        compileSdk { version = release(37) { minorApiLevel = 1 } }
        minSdk = 24
        compilerOptions { jvmTarget = JvmTarget.JVM_11 }
        withHostTest {}
        androidResources.enable = true
        optimization.consumerKeepRules.apply {
            publish = true
            file("consumer-rules.pro")
        }
    }
    jvm()
    iosArm64()
    iosSimulatorArm64()
    sourceSets {
        named("jvmMain") { kotlin.srcDir("src/jvmSharedMain/kotlin") }
        androidMain { kotlin.srcDir("src/jvmSharedMain/kotlin") }
        commonMain.dependencies {
            api(libs.coroutines.core)
            api(libs.serialization.json)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.coroutines.test)
        }
        androidMain.dependencies {
            api(libs.androidx.lifecycle.runtime.ktx)
            implementation(libs.androidx.core.ktx)
            implementation(libs.androidx.webkit)
            implementation(libs.coroutines.android)
        }
        named("androidHostTest") {
            dependencies {
                implementation(libs.junit)
            }
        }
    }
}

// JitPack 会去掉 iOS 元数据 URL 中的 classifier，两个文件名均提供相同内容。
publishing.publications.withType<MavenPublication>().configureEach {
    if (name == "android") artifactId = "hybrid"
    if (name.startsWith("ios")) {
        val metadata = "${name}MetadataElements"
        artifact(providers.provider { tasks.getByName(metadata).outputs.files.singleFile }) {
            extension = "jar"
            builtBy(providers.provider { tasks.getByName(metadata) })
        }
        pom.packaging = "klib"
    }
}

// 仅导出脚本。由应用决定哪些可信页面一起放入 Xcode 的 assets 文件夹。
tasks.register<Copy>("exportIosBridge") {
    group = "build"
    from("src/androidMain/assets/jdcr-hybrid.js")
    into(layout.buildDirectory.dir("ios-resources/assets"))
}
