import org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeTest

plugins {
    alias(libs.plugins.kotlin.multiplatform)
}

// Kotlin/Native Windows input method: a TSF text input processor (in-proc COM server),
// and its settings app (键位设置), a GUI executable built from the same sources.
//   build/bin/mingwX64/releaseShared/KmpPinyinIme.dll
//   build/bin/mingwX64/releaseExecutable/KmpPinyinSettings.exe
//   build/dist/KmpPinyin/  (DLL + settings app + dictionaries + icon + install scripts), via :ime-windows:dist
kotlin {
    mingwX64 {
        compilations.getByName("main") {
            cinterops.create("tsf")
        }
        binaries.sharedLib {
            baseName = "KmpPinyinIme"
            linkerOpts(project.file("src/KmpPinyinIme.def").absolutePath)
        }
        binaries.executable {
            baseName = "KmpPinyinSettings"
            entryPoint = "com.kmp.pinyin.windows.settings.main"
            linkerOpts("-Wl,--subsystem,windows")
        }
    }

    sourceSets {
        mingwX64Main.dependencies {
            implementation(project(":engine"))
        }
        mingwX64Test.dependencies {
            implementation(kotlin("test"))
        }
        all {
            languageSettings.optIn("kotlinx.cinterop.ExperimentalForeignApi")
            languageSettings.optIn("kotlin.experimental.ExperimentalNativeApi")
        }
    }
}

tasks.withType<KotlinNativeTest>().configureEach {
    environment("KMP_PINYIN_DICT", rootProject.file("dict/pinyin_dict.txt").absolutePath)
    environment("KMP_JA_DICT", rootProject.file("dict/ja_dict.txt").absolutePath)
    environment("KMP_PINYIN_USER_DIR", layout.buildDirectory.dir("test-user").get().asFile.absolutePath)
    // Every run starts with no learned words and default keys: tests must not depend on earlier runs.
    doFirst { layout.buildDirectory.dir("test-user").get().asFile.run { deleteRecursively(); mkdirs() } }
}

val dist by tasks.registering(Sync::class) {
    group = "distribution"
    description = "Assembles the installable Windows input method into build/dist/KmpPinyin."
    from(tasks.named("linkReleaseSharedMingwX64")) { include("*.dll") }
    from(tasks.named("linkReleaseExecutableMingwX64")) { include("*.exe") }
    from(rootProject.file("dict/pinyin_dict.txt"))
    from(rootProject.file("dict/ja_dict.txt"))
    from(layout.projectDirectory.dir("dist"))
    into(layout.buildDirectory.dir("dist/KmpPinyin"))
}
