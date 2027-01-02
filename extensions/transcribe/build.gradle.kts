import com.android.build.api.dsl.ApplicationExtension

dependencies {
    implementation(project(":extensions:transcribe:library"))
    compileOnly(project(":extensions:shared:library"))
    compileOnly(libs.morphe.extensions.library)
}

configure<ApplicationExtension> {
    namespace = "app.morphe.extension"
    compileSdk = 37

    defaultConfig {
        minSdk = 26
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        jniLibs {
            // Extension APKs only ship classes.dex; the sherpa-onnx native library is
            // downloaded and loaded at runtime by SharedOnnxRuntime.
            excludes += "**/*.so"
        }
    }
}
