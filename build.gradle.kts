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
        goland("2026.3")
        // 2026.3 moved VCS out of the core plugin. plugin.xml still depends on the
        // com.intellij.modules.vcs alias, which is enough at runtime.
        bundledPlugin("com.intellij.platform.vcs")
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
            sinceBuild = "263"
            untilBuild = "263.*"
        }
    }

    pluginVerification {
        ides {
            create(IntelliJPlatformType.GoLand, "2026.3")
            create(IntelliJPlatformType.PyCharm, "2026.3")
            create(IntelliJPlatformType.RustRover, "2026.3")
        }
    }
}

// Preview-only sandbox. The primary dependency stays GoLand 2026.3.
// IntelliJ IDEA Community (IC) is not published for builds >= 253; the unified
// IntelliJ IDEA distribution is the license-free 263 target.
intellijPlatformTesting {
    runIde {
        register("runIdePreview") {
            type = IntelliJPlatformType.IntellijIdea
            version = "2026.3"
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
