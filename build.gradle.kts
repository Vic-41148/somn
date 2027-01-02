// Top-level build file
buildscript {
    configurations.classpath {
        resolutionStrategy {
            force(
                "org.bouncycastle:bcprov-jdk18on:1.87",
                "org.bouncycastle:bcpkix-jdk18on:1.87",
                "org.bouncycastle:bcutil-jdk18on:1.87",
                "com.fasterxml.jackson.core:jackson-core:2.23.1",
                "com.fasterxml.jackson.core:jackson-databind:2.23.1",
                "com.fasterxml.jackson.dataformat:jackson-dataformat-xml:2.23.1",
                "com.fasterxml.jackson.dataformat:jackson-dataformat-yaml:2.23.1",
                "com.fasterxml.jackson.datatype:jackson-datatype-jsr310:2.23.1",
                "com.fasterxml.jackson.datatype:jackson-datatype-jdk8:2.23.0",
                // Build/plugin classpath variant of the guava pin below; it resolves the -jre
                // artifact, so it needs its own entry.
                "com.google.guava:guava:33.8.0-jre",
                // Kover's coverage reporter drags freemarker 2.3.32 onto the build classpath.
                // GHSA template path traversal covers <= 2.3.34 and is fixed in 2.3.35.
                "org.freemarker:freemarker:2.3.35",
                // AboutLibraries plugin 14.2.1 drags Apache Ivy 2.5.3 onto the build classpath.
                // GHSA-j482-hm6j-v5jj (CVE-2026-26032) path traversal covers < 2.6.0.
                "org.apache.ivy:ivy:2.6.0",
            )
        }
    }
}

// LiteRT (com.google.ai.edge.litert) drags guava 33.5.0-android onto the shipped runtime
// classpath. GHSA-xxph-c9ww-hj94 (CVE-2026-102554) covers everything <= 33.7.1 and is fixed in
// 33.7.2, so pin the first patched 33.8.0 release. Forced rather than declared: no module of ours
// asks for guava directly, and a force keeps the whole graph on one version.
subprojects {
    configurations.configureEach {
        resolutionStrategy.force(
            "com.google.guava:guava:33.8.0-android",
            // AGP's lint tool drags bouncycastle 1.80.2 into every module's androidLintTool
            // configuration. GHSA RSA verification covers < 1.85; 1.87 matches the
            // buildscript-classpath pin above.
            "org.bouncycastle:bcprov-jdk18on:1.87",
            "org.bouncycastle:bcpkix-jdk18on:1.87",
            "org.bouncycastle:bcutil-jdk18on:1.87",
        )
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.hilt.android) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.cyclonedx) apply false
    alias(libs.plugins.kover)
    alias(libs.plugins.aboutlibraries.plugin) apply false
}

// Informational coverage aggregation (tier 3): `./gradlew koverHtmlReport` at the root
// merges unit-test coverage across every module that applies Kover and has tests. This is
// deliberately report-only in the nightly workflow — no gate until a baseline trend exists
// and per-module thresholds are set from real numbers (core:domain measured 78% lines).
dependencies {
    kover(project(":core:domain"))
    kover(project(":core:audio"))
    kover(project(":core:data"))
    kover(project(":core:ui"))
    kover(project(":core:health"))
    kover(project(":feature:alarm"))
    kover(project(":feature:tracking"))
    kover(project(":feature:onboarding"))
    kover(project(":feature:settings"))
}

// Guardrail: the compose foundation version each module COMPILES against must equal the version
// :app actually SHIPS on its debug runtime classpath. This class of drift broke the habits forms
// in production once: the BOM pinned foundation 1.7.6 while androidx.emoji2's transitive
// constraint forced 1.9.0 onto the app runtime; modules compiled a FlowRow call against 1.7.6's
// signature and it crashed at runtime with NoSuchMethodError. The BOM bump (2025.08.01) fixed it;
// this task makes a recurrence fail CI instead of a user's phone.
//
// Scope note: only each module's COMPILE classpath is compared, because that is the axis that can
// drift silently — the app runtime is the aggregate of all module runtime classpaths, so :app's
// debugRuntimeClasspath is the authoritative "shipped" version. Debug is sufficient: foundation
// resolution is identical across debug/release (the only buildType-specific dep is ui-tooling,
// which is debugImplementation and unrelated).
tasks.register("verifyComposeFoundationAlignment") {
    group = "verification"
    description = "Fails if any module compiles against a compose foundation version that differs from what :app ships."
    // Resolves project configurations at execution time, which the configuration cache forbids.
    // If the cache is ever enabled, fail fast with this message instead of a cryptic error.
    notCompatibleWithConfigurationCache("resolves project configurations at execution time")
    doLast {
        val groupId = "androidx.compose.foundation"
        val artifactId = "foundation"

        fun foundationVersions(project: Project, configurationName: String): Set<String> {
            val config = project.configurations.findByName(configurationName) ?: return emptySet()
            return config.incoming.resolutionResult.allComponents
                .mapNotNull { it.id as? org.gradle.api.artifacts.component.ModuleComponentIdentifier }
                .filter { it.group == groupId && it.module == artifactId }
                .map { it.version }
                .toSet()
        }

        val shipped = foundationVersions(rootProject.project(":app"), "standaloneDebugRuntimeClasspath")
        if (shipped.size != 1) {
            throw GradleException(
                ":app standaloneDebugRuntimeClasspath resolves compose foundation to $shipped — expected exactly " +
                    "one version. Something (a transitive constraint?) is producing an incoherent compose graph."
            )
        }
        val shippedVersion = shipped.single()

        val offenders = StringBuilder()
        fun audit(project: Project) {
            val compileVersions = foundationVersions(project, "standaloneDebugCompileClasspath")
            // Modules without foundation on their compile classpath don't compile compose layout
            // code, so they can't drift — skip them.
            if (compileVersions.isNotEmpty() && compileVersions != setOf(shippedVersion)) {
                offenders.appendLine("  ${project.path}: compiles against foundation $compileVersions but :app ships $shippedVersion")
            }
        }

        // :app is a subproject too, so subprojects covers the app module and every library module.
        rootProject.subprojects.forEach(::audit)

        if (offenders.isNotEmpty()) {
            throw GradleException(
                "Compose foundation version drift — modules compile against a different foundation " +
                    "than :app ships (this class of mismatch crashed the habits forms with " +
                    "NoSuchMethodError on FlowRow before the 2025.08.01 BOM bump):\n$offenders"
            )
        }
        logger.lifecycle("OK: every module compiles against compose foundation $shippedVersion (matches :app runtime).")
    }
}
