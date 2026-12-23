plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.google.devtools.ksp)
}

android {
  namespace = "com.example"
  compileSdk { version = release(36) { minorApiLevel = 1 } }
  ndkVersion = "27.3.13750724"

  defaultConfig {
    applicationId = "com.jrs.ffvoice"
    minSdk = 24
    targetSdk = 36
    versionCode = 4
    versionName = "2.1.2"

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    val authBaseUrl = System.getenv("JRS_AUTH_BASE_URL") ?: "https://jrs-ff-voice-server.vercel.app"
    buildConfigField("String", "AUTH_BASE_URL", "\"$authBaseUrl\"")

    // Release signing certificate SHA-256 pinning (64 lowercase/uppercase hex chars, no colons).
    // Supply via CI env JRS_EXPECTED_CERT_SHA256 or Gradle property -PjrsExpectedCertSha256=<hex>.
    // When left as the placeholder, package-name verification still runs strictly and a safe
    // non-lockout diagnostic note is emitted so initial debug/test builds keep working.
    val rawExpectedCert = (
      (project.findProperty("jrsExpectedCertSha256") as? String)
        ?: System.getenv("JRS_EXPECTED_CERT_SHA256")
        ?: ""
      ).trim().replace(":", "").lowercase()
    val validExpectedCertHex = rawExpectedCert.matches(Regex("^[0-9a-f]{64}$"))
    val expectedCertForNative = if (validExpectedCertHex) {
      rawExpectedCert
    } else {
      "UNSET_CONFIGURE_RELEASE_CERT_SHA256"
    }
    val rawEnforceSig = (
      (project.findProperty("jrsEnforceSignatureCheck") as? String)
        ?: System.getenv("JRS_ENFORCE_SIGNATURE_CHECK")
        ?: ""
      ).trim().lowercase()
    val enforceSignatureCheck = when (rawEnforceSig) {
      "true", "1", "yes" -> true
      "false", "0", "no" -> false
      else -> validExpectedCertHex
    }
    buildConfigField("boolean", "SIGNATURE_PIN_CONFIGURED", validExpectedCertHex.toString())
    buildConfigField("boolean", "SIGNATURE_PIN_ENFORCED", enforceSignatureCheck.toString())

    externalNativeBuild {
      cmake {
        arguments += listOf(
          "-DJRS_EXPECTED_PACKAGE_NAME=com.jrs.ffvoice",
          "-DJRS_EXPECTED_CERT_SHA256=$expectedCertForNative",
          "-DJRS_ENFORCE_SIGNATURE_CHECK=${if (enforceSignatureCheck) "ON" else "OFF"}"
        )
      }
    }

    ndk {
      abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
    }
  }

  // Do not remove or modify these signingConfigs. They are necessary for building, installing,
  // and updating Android apps in AI Studio.
  signingConfigs {
    create("release") {
      val keystorePath = System.getenv("KEYSTORE_PATH") ?: "${rootDir}/my-upload-key.jks"
      storeFile = file(keystorePath)
      storePassword = System.getenv("STORE_PASSWORD")
      keyAlias = "upload"
      keyPassword = System.getenv("KEY_PASSWORD")
    }
    create("debugConfig") {
      storeFile = file("${rootDir}/debug.keystore")
      storePassword = "android"
      keyAlias = "androiddebugkey"
      keyPassword = "android"
    }
  }

  buildTypes {
    release {
      isCrunchPngs = false
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      ndk {
        debugSymbolLevel = "NONE"
      }
      // Do not remove or modify this signingConfig assignment. It is necessary for Android apps in
      // AI Studio.
      signingConfig = signingConfigs.getByName("release")
    }
    debug {
      // Do not remove or modify this signingConfig assignment. It is necessary for Android apps in
      // AI Studio.
      signingConfig = signingConfigs.getByName("debugConfig")
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }
  buildFeatures {
    compose = true
    buildConfig = true
    aidl = true
  }
  externalNativeBuild {
    cmake {
      path = file("src/main/cpp/CMakeLists.txt")
      version = "3.22.1"
    }
  }
  testOptions {
    unitTests {
      isIncludeAndroidResources = true
      all {
        it.systemProperty(
          "robolectric.dependency.repo.url",
          "https://maven-central.storage-download.googleapis.com/maven2"
        )
        it.systemProperty("robolectric.dependency.repo.id", "mavenCentralMirror")
      }
    }
  }
  dependenciesInfo {
    includeInApk = false
    includeInBundle = true
  }
}

dependencies {
  implementation(platform(libs.androidx.compose.bom))
  implementation(libs.androidx.activity.compose)
  implementation(libs.androidx.compose.material.icons.core)
  implementation(libs.androidx.compose.material.icons.extended)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.graphics)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.androidx.room.ktx)
  implementation(libs.androidx.room.runtime)
  implementation(libs.androidx.security.crypto)
  implementation(libs.rikka.shizuku.api)
  implementation(libs.rikka.shizuku.provider)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.coroutines.core)

  ksp(libs.androidx.room.compiler)

  testImplementation(libs.androidx.compose.ui.test.junit4)
  testImplementation(libs.androidx.core)
  testImplementation(libs.androidx.junit)
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.robolectric)
  androidTestImplementation(platform(libs.androidx.compose.bom))
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  androidTestImplementation(libs.androidx.espresso.core)
  androidTestImplementation(libs.androidx.junit)
  androidTestImplementation(libs.androidx.runner)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
  debugImplementation(libs.androidx.compose.ui.tooling)
}
