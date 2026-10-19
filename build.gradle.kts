import org.gradle.api.plugins.JavaPluginExtension
import org.gradle.api.tasks.testing.Test
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.language.jvm.tasks.ProcessResources
import org.jetbrains.intellij.platform.gradle.IntelliJPlatformType
import org.jetbrains.intellij.platform.gradle.TestFrameworkType

plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.intellij.platform")
}

dependencies {
    testImplementation("junit:junit:4.13.2")

    intellijPlatform {
        goland("2026.2.3")
        testFramework(TestFrameworkType.Platform)
    }
}

kotlin {
    jvmToolchain(25)
}

extensions.configure<JavaPluginExtension> {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(25))
    }
}

intellijPlatform {
    pluginConfiguration {
        ideaVersion {
            sinceBuild = "262"
            untilBuild = "262.*"
        }
    }
}

// Preview-only sandbox. The primary dependency stays GoLand 2026.2.3.
// IntelliJ IDEA Community (IC) is not published for builds >= 253; the unified
// IntelliJ IDEA distribution is the license-free 262 target.
intellijPlatformTesting {
    runIde {
        register("runIdePreview") {
            type = IntelliJPlatformType.IntellijIdea
            version = "2026.2.3"
            useInstaller = true
        }
    }
}

tasks.withType<Test>().configureEach {
    maxHeapSize = "2g"
}

tasks.named<ProcessResources>("processResources") {
    from("scripts") {
        into("scripts")
    }
}
