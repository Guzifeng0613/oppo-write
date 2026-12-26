plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.guzifeng.oppowrite"
    compileSdk = 37
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "com.guzifeng.oppowrite"
        minSdk = 29
        targetSdk = 37
        versionCode = 15
        versionName = "1.5.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk { abiFilters += setOf("arm64-v8a", "x86_64") }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    packaging {
        jniLibs.useLegacyPackaging = true
        resources {
            excludes += setOf("META-INF/DEPENDENCIES", "META-INF/LICENSE", "META-INF/LICENSE.txt", "META-INF/NOTICE", "META-INF/NOTICE.txt")
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    // PDFBox-Android：用于 API < 37 设备/模拟器的字符级文本坐标提取，以及导出 PDF 标准高亮批注写回
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    // Parse and sanitize Zotero's HTML note fragments entirely offline.
    implementation("org.jsoup:jsoup:1.21.2")
    // Bundled Latin recognizer. Image-only PDFs must work without Play Services or a model download.
    implementation("com.google.mlkit:text-recognition:16.0.1")
    // Small word-level CNN for stylus selections. Uses the packaged CPU runtime on both supported ABIs.
    implementation("com.google.ai.edge.litert:litert:1.4.1")

    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    testImplementation("org.json:json:20231013")
}

// PDFBox loads its glyph lists from the classpath in JVM tests. Use the same
// assets as the app so a clean checkout can run the PDF selection tests.
androidComponents {
    onVariants { variant ->
        val assets = variant.artifacts.get(com.android.build.api.artifact.SingleArtifact.ASSETS)
        variant.hostTests[com.android.build.api.variant.HostTestBuilder.UNIT_TEST_TYPE]?.configureTestTask { task ->
            task.classpath += files(assets)
        }
    }
}

// Optional host suite for the native Android 17 reader. No test renderer ships in the APK.
if (providers.gradleProperty("readerTests").isPresent) {
    android.sourceSets.getByName("test").java.srcDir("src/readerTest/java")
    android.testOptions.unitTests.isIncludeAndroidResources = true
    dependencies { testImplementation("org.robolectric:robolectric:4.18.1") }
    val testJava = providers.gradleProperty("readerTestJava").orNull
    val offlineSdk = providers.gradleProperty("readerSdkDir").orNull
    tasks.withType<Test>().configureEach {
        maxHeapSize = "520m"
        jvmArgs("-XX:ActiveProcessorCount=2", "-XX:+UseSerialGC", "-XX:+ExitOnOutOfMemoryError")
        testJava?.let { executable = it }
        offlineSdk?.let {
            systemProperty("robolectric.dependency.dir", it)
            systemProperty("robolectric.offline", "true")
        }
        testLogging { exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
    }
}
