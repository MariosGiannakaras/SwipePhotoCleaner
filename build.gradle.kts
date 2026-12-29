// Diagnostic only. Do not merge before graph, compatibility and audit gates pass.
// Keep plugin versions and application dependency declarations unchanged.
buildscript {
    dependencies {
        constraints {
            add("classpath", "com.google.guava:guava:33.8.0-jre") {
                because("Build-only CVE-2026-102554 mitigation; preserve JRE flavor")
            }
            add("classpath", "org.apache.commons:commons-lang3:3.18.0") {
                because("Build-only CVE-2025-48924 mitigation")
            }
            add("classpath", "org.bitbucket.b_c:jose4j:0.9.6") {
                because("Build-only CVE-2024-29371 mitigation")
            }
            add("classpath", "org.jdom:jdom2:2.0.6.1") {
                because("Build-only CVE-2021-33813 mitigation")
            }
            add("classpath", "org.bouncycastle:bcprov-jdk18on:1.85") {
                because("Build-only CVE-2026-8763, CVE-2026-12860 and CVE-2026-13506 mitigation")
            }
            add("classpath", "org.bouncycastle:bcpkix-jdk18on:1.85") {
                because("Build-only CVE-2026-5588 mitigation; keep Bouncy Castle versions aligned")
            }
            add("classpath", "org.bouncycastle:bcutil-jdk18on:1.85") {
                because("Keep Bouncy Castle build-only provider, PKIX and utility versions aligned")
            }
        }
    }
}

plugins {
    id("com.android.application") version "9.5.0" apply false
    // AGP 9 uses built-in Kotlin; Compose aligns the Kotlin Gradle plugin.
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.21" apply false
    id("com.google.devtools.ksp") version "2.3.14" apply false
}
