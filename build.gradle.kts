/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

// Top-level build file where you can add configuration options common to all sub-projects/modules.
plugins {
  alias(libs.plugins.android.application) apply false
  alias(libs.plugins.android.library) apply false
  alias(libs.plugins.compose.compiler) apply false
  alias(libs.plugins.kotlin.serialization) apply false
  alias(libs.plugins.kotlin.jvm) apply false
  alias(libs.plugins.ksp) apply false
  alias(libs.plugins.roborazzi) apply false
}

apply(plugin = "jacoco")

tasks.register<JacocoReport>("jacocoMergedReport") {
  group = "verification"
  description = "Generates merged JaCoCo coverage report across all modules."

  val jvmModules = listOf(":core:model", ":core:alerts", ":core:onvif")
  val androidModules = listOf(":core:data", ":core:streaming", ":app")

  val classExcludes = listOf(
    "**/R.class",
    "**/R$*.class",
    "**/BuildConfig.*",
    "**/Manifest*.*",
    "**/*Test*.*",
    "android/**/*.*",
    "**/*_Impl*",
    "**/*_Factory*",
    "**/ComposableSingletons*",
  )

  reports {
    xml.required.set(true)
    html.required.set(true)
  }

  val classDirs = files()
  val sourceDirs = files()
  val execData = files()

  jvmModules.forEach { path ->
    dependsOn("$path:compileKotlin", "$path:test")
    val sub = project(path)
    val buildDir = sub.layout.buildDirectory
    classDirs.from(
      buildDir.dir("classes/kotlin/main").map { fileTree(it) { exclude(classExcludes) } },
    )
    sourceDirs.from(sub.file("src/main/kotlin"), sub.file("src/main/java"))
    execData.from(buildDir.file("jacoco/test.exec"))
  }

  androidModules.forEach { path ->
    dependsOn("$path:compileDebugKotlin", "$path:testDebugUnitTest")
    val sub = project(path)
    val buildDir = sub.layout.buildDirectory
    classDirs.from(
      buildDir.dir("intermediates/built_in_kotlinc/debug/compileDebugKotlin/classes").map {
        fileTree(it) { exclude(classExcludes) }
      },
    )
    sourceDirs.from(sub.file("src/main/kotlin"), sub.file("src/main/java"))
    execData.from(buildDir.file("outputs/unit_test_code_coverage/debugUnitTest/testDebugUnitTest.exec"))
  }

  classDirectories.setFrom(classDirs)
  sourceDirectories.setFrom(sourceDirs)
  executionData.setFrom(execData.filter { it.exists() })
}
