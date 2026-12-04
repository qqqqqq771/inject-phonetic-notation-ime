plugins {
    alias(libs.plugins.kotlin.multiplatform)
}

// The pinyin engine is plain common Kotlin; every target is Kotlin/Native.
//   mingwX64            -> linked into the Windows TSF text service (ime-windows)
//   androidNativeArm64  -> linked into libpinyin.so (engine-jni) for phones
//   androidNativeX64    -> linked into libpinyin.so (engine-jni) for x86_64 emulators
kotlin {
    mingwX64()
    androidNativeArm64()
    androidNativeX64()

    sourceSets {
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}

// Engine tests run natively on the Windows host and read the real dictionary.
tasks.withType<org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeTest>().configureEach {
    environment("PINYIN_DICT", rootProject.file("dict/pinyin_dict.txt").absolutePath)
    environment("JA_DICT", rootProject.file("dict/ja_dict.txt").absolutePath)
}
