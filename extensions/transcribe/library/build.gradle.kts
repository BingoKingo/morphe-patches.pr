import com.android.build.api.dsl.LibraryExtension

plugins {
    alias(libs.plugins.android.library)
}

configure<LibraryExtension> {
    namespace = "app.morphe.extension.transcribe"
    compileSdk = 37

    defaultConfig {
        minSdk = 26
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // Logger calls android.util.Log, which throws in local unit tests unless stubbed.
    testOptions.unitTests.isReturnDefaultValues = true
}

dependencies {
    // Java bindings only. The AAR with the native library is downloaded at runtime
    // by SharedOnnxRuntime, so it is not packaged into any extension APK.
    implementation(libs.sherpa.onnx.jvm)
    // Reads the tar.bz2 model archives (BZip2 + POSIX tar).
    implementation(libs.commons.compress)
    // JNA classes only; libjnidispatch.so is downloaded with the runtime by SharedOnnxRuntime.
    implementation(libs.jna)
    compileOnly(libs.annotation)
    compileOnly(project(":extensions:shared:library"))
    compileOnly(libs.morphe.extensions.library)
    testImplementation(libs.junit)
    testImplementation(libs.morphe.extensions.library)
    testImplementation(project(":extensions:shared:library"))
    testImplementation(testFixtures(project(":extensions:shared:library")))
}
