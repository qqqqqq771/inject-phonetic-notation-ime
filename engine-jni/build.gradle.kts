plugins {
    alias(libs.plugins.kotlin.multiplatform)
}

// Kotlin/Native shared library loaded by the Android IME through JNI:
//   build/bin/<target>/releaseShared/libpinyin.so
kotlin {
    listOf(androidNativeArm64(), androidNativeX64()).forEach { target ->
        target.binaries.sharedLib {
            baseName = "pinyin"
        }
    }

    sourceSets {
        androidNativeMain.dependencies {
            implementation(project(":engine"))
        }
        all {
            languageSettings.optIn("kotlinx.cinterop.ExperimentalForeignApi")
            languageSettings.optIn("kotlin.experimental.ExperimentalNativeApi")
        }
    }
}
