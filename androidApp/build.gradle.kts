import com.android.build.api.variant.ApplicationAndroidComponentsExtension

plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "com.kmp.pinyin.ime"
    compileSdk {
        version = release(36)
    }

    defaultConfig {
        applicationId = "com.kmp.pinyin.ime"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1.0.0"
        ndk {
            // Must match the Kotlin/Native targets built by :engine-jni.
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // No release keystore is configured; sign with the debug key so the APK installs.
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

/**
 * Collects the Kotlin/Native engine (libpinyin.so, built by :engine-jni) into the
 * per-ABI layout AGP expects for jniLibs.
 */
abstract class CollectNativeLibs : DefaultTask() {
    @get:InputFiles
    abstract val arm64: ConfigurableFileCollection

    @get:InputFiles
    abstract val x64: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @get:Inject
    abstract val fs: FileSystemOperations

    @TaskAction
    fun collect() {
        fs.sync {
            from(arm64) { into("arm64-v8a") }
            from(x64) { into("x86_64") }
            into(outputDir)
        }
    }
}

val jniBin = rootProject.layout.projectDirectory.dir("engine-jni/build/bin")
val collectNativeLibs = tasks.register<CollectNativeLibs>("collectNativeLibs") {
    arm64.from(jniBin.file("androidNativeArm64/releaseShared/libpinyin.so"))
        .builtBy(":engine-jni:linkReleaseSharedAndroidNativeArm64")
    x64.from(jniBin.file("androidNativeX64/releaseShared/libpinyin.so"))
        .builtBy(":engine-jni:linkReleaseSharedAndroidNativeX64")
    outputDir.set(layout.buildDirectory.dir("generated/kotlinNativeJniLibs"))
}

extensions.getByType<ApplicationAndroidComponentsExtension>().onVariants { variant ->
    variant.sources.jniLibs?.addGeneratedSourceDirectory(collectNativeLibs, CollectNativeLibs::outputDir)
    // The dictionary (dict/pinyin_dict.txt) ships as an asset.
    variant.sources.assets?.addStaticSourceDirectory(rootProject.file("dict").absolutePath)
}
