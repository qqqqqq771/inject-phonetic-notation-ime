pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "kmp-pinyin-ime"

// Core pinyin engine: pure Kotlin, compiled by Kotlin/Native for every target.
include(":engine")
// Kotlin/Native JNI bridge -> libpinyin.so for the Android IME.
include(":engine-jni")
// Kotlin/Native TSF text service -> KmpPinyinIme.dll for Windows.
include(":ime-windows")
// Android InputMethodService (26-key keyboard UI) that hosts libpinyin.so.
include(":androidApp")
