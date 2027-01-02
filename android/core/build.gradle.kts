// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
}

group = "io.github.shohei0205.yamamuki"

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

// 画面内の配信対象外の陸地を判定する表は iOS 版と共有する。
tasks.processResources {
    from("../../ios/YamamukiCore/Sources/YamamukiCore/Resources/peak-land.txt")
}

dependencies {
    api(libs.kotlinx.coroutines.core)
    api(libs.ktor.client.core)
    // 地形データの Zstandard の展開。JVM 用の jar(テスト用)。Android のアプリは同じものの aar に差し替える。
    implementation(libs.zstd.jni)

    testImplementation(kotlin("test"))
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.ktor.client.mock)
}
