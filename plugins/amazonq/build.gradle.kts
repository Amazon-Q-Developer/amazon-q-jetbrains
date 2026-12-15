// Copyright 2024 Amazon.com, Inc. or its affiliates. All Rights Reserved.
// SPDX-License-Identifier: Apache-2.0

import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import de.undercouch.gradle.tasks.download.Download
import org.jetbrains.intellij.platform.gradle.tasks.PrepareSandboxTask
import software.aws.toolkits.gradle.changelog.tasks.GeneratePluginChangeLog
import software.aws.toolkits.gradle.hashesByFileName
import software.aws.toolkits.gradle.verifySha384ByFileName

plugins {
    id("toolkit-publishing-conventions")
    id("toolkit-publish-root-conventions")
    id("toolkit-jvm-conventions")
    id("toolkit-testing")
    id("de.undercouch.download")
}

buildscript {
    dependencies {
        classpath(libs.bundles.jackson)
    }
}

val changelog = tasks.register<GeneratePluginChangeLog>("pluginChangeLog") {
    includeUnreleased.set(true)
    changeLogFile.value(layout.buildDirectory.file("changelog/change-notes.xml"))
}

tasks.jar {
    dependsOn(changelog)
    from(changelog) {
        into("META-INF")
    }
}

dependencies {
    implementation(project(":plugin-core-q"))
    implementation(project(":plugin-amazonq:chat"))
    implementation(project(":plugin-amazonq:codetransform"))
    implementation(project(":plugin-amazonq:codewhisperer"))
    implementation(project(":plugin-amazonq:mynah-ui"))
    implementation(project(":plugin-amazonq:shared"))
    implementation(libs.bundles.jackson)
    implementation(libs.lsp4j)

    testImplementation(project(":plugin-core-q"))
}

intellijPlatform {
    // buildSearchableOptions launches a headless IDE whose main class was removed in 2024.2+ (fails on 2026.1); index is optional
    buildSearchableOptions = false
}

tasks.check {
    val serviceSubdirs = project(":plugin-amazonq").subprojects
    serviceSubdirs.forEach { serviceSubDir ->
        val subDirs = serviceSubDir.subprojects
        subDirs.forEach { insideService->
            dependsOn(":plugin-amazonq:${serviceSubDir.name}:${insideService.name}:check")
        }
    }
}

val downloadFlareManifest by tasks.registering(Download::class) {
    src("https://aws-toolkit-language-servers.amazonaws.com/qAgenticChatServer/0/manifest.json")
    dest(layout.buildDirectory.file("flare/manifest.json"))
    onlyIfModified(true)
    useETag(true)
}

data class FlareManifest(
    val versions: List<FlareVersion>,
)

data class FlareVersion(
    val serverVersion: String,
    val thirdPartyLicenses: String,
    val targets: List<FlareTarget>,
)

data class FlareTarget(
    val platform: String,
    val arch: String,
    val contents: List<FlareContent>
)

data class FlareContent(
    val url: String,
    val hashes: List<String>? = null,
)

val flareManifestFile = downloadFlareManifest.map { it.outputFiles.first() }
val flareManifest = flareManifestFile.map { jacksonObjectMapper().disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).readValue(it.readText(), FlareManifest::class.java) }

// use darwin-aarch64 because its the smallest and we're going to throw away everything platform specific
val latestFlare = flareManifest.map { it.versions.first() }
val darwinFlare = latestFlare.map { it.targets.first { target -> target.platform == "darwin" && target.arch == "arm64" } }
val flareHashesByFileName = darwinFlare.map { target -> hashesByFileName(target.contents.map { content -> content.url to content.hashes.orEmpty() }) }

val downloadFlareArtifacts by tasks.registering(Download::class) {
    dependsOn(downloadFlareManifest)
    inputs.files(downloadFlareManifest)

    val latestVersion = latestFlare.map { it.serverVersion }
    val licensesUrl = latestFlare.map { it.thirdPartyLicenses }
    val contentUrls = darwinFlare.map { it.contents.map { content -> content.url } }

    val destination = layout.buildDirectory.dir(latestVersion.map { "flare/$it" })
    outputs.dir(destination)

    src(contentUrls.zip(licensesUrl) { left, right -> left + right})
    dest(destination)
    onlyIfModified(true)
    useETag(true)
}

val prepareBundledFlare by tasks.registering(Copy::class) {
    dependsOn(downloadFlareArtifacts)
    inputs.files(downloadFlareArtifacts)
    inputs.property("flareHashes", flareHashesByFileName)

    val dest = layout.buildDirectory.dir("tmp/extractFlare")
    into(dest)
    from(downloadFlareArtifacts.map { it.outputFiles.filterNot { file -> file.name.endsWith(".zip") } })

    // Checks each content file of the darwin/arm64 target, of any type, before anything is copied.
    // The third-party licenses file has no hash in the manifest and is not checked.
    doFirst {
        verifySha384ByFileName(downloadFlareArtifacts.get().outputFiles, flareHashesByFileName.get())
    }

    doLast {
        val zips = downloadFlareArtifacts.get().outputFiles.filter { it.name.endsWith(".zip") }

        copy {
            into(dest)
            includeEmptyDirs = false
            zips.forEach {
                dest.get().file(it.parentFile.name).asFile.createNewFile()
                from(zipTree(it)) {
                    include("*.js")
                    include("*.txt")
                    // Include stripped indexing folder for @file, @folder, @code support
                    include("indexing/lspServer.js")
                    include("indexing/dist/extension.js")
                    include("indexing/dist/tree-sitter.wasm")
                    include("indexing/dist/tree-sitter-wasms/**")
                    // Exclude heavy platform-specific native binaries and models
                    exclude("indexing/dist/bin/**")
                    exclude("indexing/dist/build/**")
                    exclude("indexing/models/**")
                }
            }
        }
    }
}

tasks.withType<PrepareSandboxTask>().configureEach {
    from(file("contrib/QCT-Maven-1-0-156-0.jar")) {
        into(intellijPlatform.projectName.map { "$it/lib" })
    }
    from(prepareBundledFlare) {
        into(intellijPlatform.projectName.map { "$it/flare" })
    }
}
