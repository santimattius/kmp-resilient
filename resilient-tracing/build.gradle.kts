import org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.androidKMPLibrary)
    alias(libs.plugins.mavenPublish)
    alias(libs.plugins.dokka)
}

kotlin {
    android {
        namespace = "io.github.santimattius.resilient.tracing"
        compileSdk =
            libs.versions.android.compileSdk
                .get()
                .toInt()
        minSdk =
            libs.versions.android.minSdk
                .get()
                .toInt()
        @OptIn(ExperimentalKotlinGradlePluginApi::class)
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_11)
        }
        withHostTestBuilder {}.configure {}
    }

    jvm {
        compilations.all {
            compilerOptions.configure {
                jvmTarget.set(JvmTarget.JVM_11)
            }
        }
        testRuns["test"].executionTask.configure {
            useJUnitPlatform()
        }
    }

    js(IR) {
        browser()
        nodejs()
    }

    macosArm64()

    // The explicit Android/JVM hierarchy disables the default source-set template.
    val iosMain = sourceSets.create("iosMain") { dependsOn(sourceSets.commonMain.get()) }
    val iosTest = sourceSets.create("iosTest") { dependsOn(sourceSets.commonTest.get()) }
    listOf(
        iosX64(),
        iosArm64(),
        iosSimulatorArm64(),
    ).forEach { iosTarget ->
        val main = iosTarget.compilations.getByName("main")
        main.defaultSourceSet.dependsOn(iosMain)
        main.defaultSourceSet.kotlin.srcDir("src/iosSignpostInterop/kotlin")
        main.cinterops.create("signpost") {
            defFile(project.file("src/nativeInterop/cinterop/signpost.def"))
            includeDirs(project.file("src/nativeInterop/cinterop"))
        }
        iosTarget.compilations.getByName("test").defaultSourceSet.dependsOn(iosTest)
        iosTarget.binaries.framework {
            baseName = "ResilientTracing"
            isStatic = true
        }
    }

    sourceSets {
        commonMain.dependencies {
            implementation(libs.kotlinx.coroutines.core)
            api(project(":shared"))
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.kotlinx.coroutines.test)
        }
        // androidx.tracing publishes only Android and desktop JVM variants: keep it out of JS and Native.
        val jvmAndAndroidMain by creating {
            dependsOn(commonMain.get())
            dependencies {
                api(libs.androidx.tracing)
            }
        }
        androidMain.get().dependsOn(jvmAndAndroidMain)
        jvmMain.get().dependsOn(jvmAndAndroidMain)
        val jvmTest by getting {
            dependencies {
                implementation(libs.junit5.api)
                implementation(libs.androidx.tracing.wire)
                runtimeOnly(libs.junit5.engine)
            }
        }
    }
}

dokka {
    dokkaSourceSets.configureEach {
        // All three leaves compile the same private binding. Document the public API in iosMain.
        if (name in setOf("iosArm64Main", "iosSimulatorArm64Main", "iosX64Main")) {
            suppress.set(true)
        }
    }
}

mavenPublishing {
    coordinates(
        groupId = project.group.toString(),
        artifactId = "resilient-tracing",
        version = project.version.toString(),
    )
}
