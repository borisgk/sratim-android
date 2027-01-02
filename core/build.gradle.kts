plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.rus9n.sratim.core"
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    defaultConfig {
        minSdk = 28
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    buildTypes {
        create("staging") {
            initWith(getByName("release"))
        }
    }
}

dependencies {
    api(libs.androidx.core.ktx)
    api(libs.retrofit)
    api(libs.retrofit.gson)
    api(libs.gson)
    api(libs.okhttp)
    api(libs.okhttp.logging)
    api(libs.androidx.datastore.preferences)
    api(libs.androidx.lifecycle.runtime.ktx)
    api(libs.androidx.lifecycle.viewmodel.compose)
    api(libs.androidx.media3.exoplayer)
    testImplementation(libs.junit)
}
