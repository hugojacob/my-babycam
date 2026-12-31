/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

plugins {
  alias(libs.plugins.kotlin.jvm)
  jacoco
}

kotlin {
  jvmToolchain(21)
}

tasks.withType<Test>().configureEach {
  useJUnitPlatform()
}

tasks.withType<JacocoReport>().configureEach {
  reports {
    xml.required.set(true)
    html.required.set(true)
  }
}

dependencies {
  implementation(libs.kotlinx.coroutines.core)

  testImplementation(libs.junit5.jupiter)
  testRuntimeOnly(libs.junit5.platform.launcher)
}
