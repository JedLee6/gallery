/*
 * Copyright 2025 Google LLC
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

import java.io.File
import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
  alias(libs.plugins.android.application)
  // Note: set apply to true to enable google-services (requires google-services.json).
  alias(libs.plugins.google.services) apply false
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.kotlin.serialization)
  alias(libs.plugins.protobuf)
  alias(libs.plugins.hilt.application)
  alias(libs.plugins.oss.licenses)
  alias(libs.plugins.ksp)
}

android {
  namespace = "com.google.ai.edge.gallery"
  compileSdk { this.version = release(37) { minorApiLevel = 1 } }

  val keystoreProperties = Properties()
  val keystorePropertiesFile = rootProject.file("keystore.properties")
  if (keystorePropertiesFile.isFile) {
    keystorePropertiesFile.reader(Charsets.UTF_8).use { keystoreProperties.load(it) }
  }

  val localProperties = Properties()
  val localPropertiesFile = rootProject.file("local.properties")
  if (localPropertiesFile.isFile) {
    localPropertiesFile.reader(Charsets.UTF_8).use { localProperties.load(it) }
  }

  fun configValue(envKey: String, propKey: String): String? =
    System.getenv(envKey)?.trim()?.takeIf { it.isNotBlank() }
      ?: providers.gradleProperty(propKey).orNull?.trim()?.takeIf { it.isNotBlank() }
      ?: keystoreProperties.getProperty(propKey)?.trim()?.takeIf { it.isNotBlank() }
      ?: localProperties.getProperty(propKey)?.trim()?.takeIf { it.isNotBlank() }

  val hfOauthClientId = configValue("HF_OAUTH_CLIENT_ID", "hf.oauth.clientId").orEmpty()
  val hfOauthRedirectUri = configValue("HF_OAUTH_REDIRECT_URI", "hf.oauth.redirectUri").orEmpty()
  val hfOauthRedirectScheme =
    configValue("HF_OAUTH_REDIRECT_SCHEME", "hf.oauth.redirectScheme")
      ?: hfOauthRedirectUri.substringBefore("://", "").takeIf {
        hfOauthRedirectUri.contains("://") && it.isNotBlank()
      }
      ?: "com.google.ai.edge.gallery.jedlee.oauth"

  defaultConfig {
    applicationId = "com.google.ai.edge.gallery.jedlee"
    minSdk = 31
    targetSdk = 37
    versionCode = 60
    versionName = "1.0.25"

    // Needed for HuggingFace OAuth workflows when HF_OAUTH_CLIENT_ID / HF_OAUTH_REDIRECT_URI
    // are configured; otherwise the app prompts for a manual HuggingFace token without crashing.
    manifestPlaceholders["appAuthRedirectScheme"] = hfOauthRedirectScheme
    manifestPlaceholders["applicationName"] = "com.google.ai.edge.gallery.GalleryApplication"
    manifestPlaceholders["appIcon"] = "@mipmap/ic_launcher"

    buildConfigField("String", "FEEDBACK_API_KEY", "\"\"")
    buildConfigField(
      "String",
      "HF_OAUTH_CLIENT_ID",
      "\"${hfOauthClientId.replace("\\", "\\\\").replace("\"", "\\\"")}\"",
    )
    buildConfigField(
      "String",
      "HF_OAUTH_REDIRECT_URI",
      "\"${hfOauthRedirectUri.replace("\\", "\\\\").replace("\"", "\\\"")}\"",
    )

    ndk { abiFilters += listOf("arm64-v8a") }

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
  }

  val releaseStorePath = configValue("ANDROID_KEYSTORE_PATH", "storeFile")
  val releaseStorePassword = configValue("ANDROID_KEYSTORE_PASSWORD", "storePassword")
  val releaseKeyAlias = configValue("ANDROID_KEY_ALIAS", "keyAlias")
  val releaseKeyPassword = configValue("ANDROID_KEY_PASSWORD", "keyPassword")
  val releaseStoreFile =
    releaseStorePath?.let { path -> File(path).takeIf { it.isAbsolute } ?: rootProject.file(path) }
  val hasReleaseSigning =
    releaseStoreFile?.isFile == true &&
      releaseStorePassword != null &&
      releaseKeyAlias != null &&
      releaseKeyPassword != null

  signingConfigs {
    if (hasReleaseSigning) {
      create("release") {
        storeFile = releaseStoreFile
        storePassword = releaseStorePassword
        keyAlias = releaseKeyAlias
        keyPassword = releaseKeyPassword
        enableV1Signing = true
        enableV2Signing = true
        enableV3Signing = true
      }
    }
  }

  buildTypes {
    release {
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      signingConfig =
        if (hasReleaseSigning) signingConfigs.getByName("release")
        else signingConfigs.getByName("debug")
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }
  buildFeatures {
    compose = true
    buildConfig = true
  }
  packaging { jniLibs { pickFirsts.add("**/liblitertlm_jni.so") } }
}

kotlin {
  compilerOptions {
    jvmTarget.set(JvmTarget.JVM_11)
    freeCompilerArgs.addAll("-Xskip-metadata-version-check")
  }
}

dependencies {
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.activity.compose)
  implementation(platform(libs.androidx.compose.bom))
  implementation(libs.androidx.ui)
  implementation(libs.androidx.ui.graphics)
  implementation(libs.androidx.ui.tooling.preview)
  implementation(libs.androidx.material3)
  implementation(libs.androidx.compose.navigation)
  implementation(libs.kotlinx.serialization.json)
  implementation(libs.kotlin.reflect)
  implementation(libs.material.icon.extended)
  implementation(libs.androidx.work.runtime)
  implementation(libs.androidx.datastore)
  implementation(libs.com.google.code.gson)
  implementation(libs.androidx.lifecycle.process)
  implementation(libs.androidx.security.crypto)
  implementation(libs.androidx.webkit)
  implementation(libs.litertlm)
  implementation(libs.litert.api)
  implementation(libs.commonmark)
  implementation(libs.richtext)
  implementation(libs.camerax.core)
  implementation(libs.camerax.camera2)
  implementation(libs.camerax.lifecycle)
  implementation(libs.camerax.view)
  implementation(libs.openid.appauth)
  implementation(libs.androidx.splashscreen)
  implementation(libs.protobuf.javalite)
  implementation(libs.protobuf.kotlin.lite)
  implementation(libs.hilt.android)
  implementation(libs.hilt.navigation.compose)
  implementation(libs.play.services.oss.licenses)
  implementation(platform(libs.firebase.bom))
  implementation(libs.firebase.analytics)
  implementation(libs.firebase.messaging)
  implementation(libs.androidx.exifinterface)
  implementation(libs.moshi.kotlin)
  ksp(libs.hilt.android.compiler)
  ksp("org.jetbrains.kotlin:kotlin-metadata-jvm:2.4.0")
  annotationProcessor("org.jetbrains.kotlin:kotlin-metadata-jvm:2.4.0")
  testImplementation(libs.junit)
  androidTestImplementation(libs.androidx.junit)
  androidTestImplementation(libs.androidx.espresso.core)
  androidTestImplementation(platform(libs.androidx.compose.bom))
  androidTestImplementation(libs.androidx.ui.test.junit4)
  androidTestImplementation(libs.hilt.android.testing)
  debugImplementation(libs.androidx.ui.tooling)
  debugImplementation(libs.androidx.ui.test.manifest)
  ksp(libs.moshi.kotlin.codegen)
  implementation(libs.mlkit.genai.prompt)
  implementation(libs.mcp.kotlin.sdk)
  implementation(libs.ktor.client.android)
  implementation(libs.ktor.client.core)
  implementation(libs.tasks.vision)
  implementation(libs.tasks.retrieval)
  implementation(libs.tasks.audio)
  implementation(libs.tasks.decision)
  implementation(libs.androidx.media3.exoplayer)
  implementation(libs.androidx.media3.transformer)
  implementation(libs.androidx.media3.ui)
  implementation(libs.coil.compose)
  implementation(libs.androidx.xr.projected)
  implementation(libs.mlkit.genai.common)
  implementation(libs.mlkit.genai.speech.recognition)
  implementation(libs.mlkit.genai.text.to.speech)
  implementation(libs.mlkit.genai.schema)
  ksp(libs.mlkit.genai.schema.compiler)
  implementation(libs.mlkit.genai.decision)
  implementation(libs.mlkit.language.id)
  implementation(libs.androidx.pdf.core)
  implementation(libs.androidx.pdf.document.service)
  implementation(libs.onnxruntime.android)
}

configurations.all { resolutionStrategy.force("org.jetbrains.kotlin:kotlin-metadata-jvm:2.4.0") }

protobuf {
  protoc { artifact = "com.google.protobuf:protoc:4.26.1" }
  generateProtoTasks {
    all().forEach { task ->
      task.builtins {
        create("java") { option("lite") }
        create("kotlin") { option("lite") }
      }
    }
  }
}
