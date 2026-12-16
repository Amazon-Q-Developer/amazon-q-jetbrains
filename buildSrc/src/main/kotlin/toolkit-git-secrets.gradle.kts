// Copyright 2023 Amazon.com, Inc. or its affiliates. All Rights Reserved.
// SPDX-License-Identifier: Apache-2.0

import de.undercouch.gradle.tasks.download.Download
import de.undercouch.gradle.tasks.download.Verify
import org.gradle.nativeplatform.platform.internal.DefaultNativePlatform

plugins {
    id("de.undercouch.download")
}

val downloadGitSecrets = tasks.register<Download>("downloadGitSecrets") {
    src("https://raw.githubusercontent.com/awslabs/git-secrets/7d6b970cbd3c216353cb22b383b70c150140662e/git-secrets")
    dest("$buildDir/git-secrets")
    onlyIfModified(true)
    useETag(true)
}

val verifyGitSecrets = tasks.register<Verify>("verifyGitSecrets") {
    dependsOn(downloadGitSecrets)
    src("$buildDir/git-secrets")
    algorithm("SHA-256")
    checksum("775e3f0d2f2f8e4b5922115f1235f7369805de76f4efc69cb674bcba5590d0fa")
}

val registerGitSecrets = tasks.register<Exec>("registerGitSecrets") {
    onlyIf { !DefaultNativePlatform.getCurrentOperatingSystem().isWindows }
    dependsOn(verifyGitSecrets)
    workingDir(project.rootDir)
    commandLine("git", "config", "--add", "secrets.allowed", "123456789012")
}

val registerAwsPatterns = tasks.register<Exec>("registerAwsPatterns") {
    onlyIf { !DefaultNativePlatform.getCurrentOperatingSystem().isWindows }
    dependsOn(verifyGitSecrets)
    workingDir(project.rootDir)
    val path = "$buildDir${File.pathSeparator}"
    environment["PATH"] = path + (environment["PATH"] ?: "")
    commandLine("/bin/sh", "$buildDir/git-secrets", "--register-aws")
}

val gitSecretsCheck = tasks.register<Exec>("gitSecrets") {
    onlyIf { !DefaultNativePlatform.getCurrentOperatingSystem().isWindows }
    dependsOn(verifyGitSecrets, registerGitSecrets, registerAwsPatterns)
    workingDir(project.rootDir)
    val path = "$buildDir${File.pathSeparator}"
    environment["PATH"] = path + (environment["PATH"] ?: "")
    commandLine("/bin/sh", "$buildDir/git-secrets", "--scan")
}

tasks.findByName("check")?.let {
    it.dependsOn(gitSecretsCheck)
}
