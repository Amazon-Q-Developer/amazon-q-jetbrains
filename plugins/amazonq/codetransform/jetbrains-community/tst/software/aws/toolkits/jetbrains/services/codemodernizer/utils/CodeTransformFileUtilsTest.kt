// Copyright 2026 Amazon.com, Inc. or its affiliates. All Rights Reserved.
// SPDX-License-Identifier: Apache-2.0

package software.aws.toolkits.jetbrains.services.codemodernizer.utils

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.exists
import kotlin.io.path.readText

class CodeTransformFileUtilsTest {
    @Rule
    @JvmField
    val folder = TemporaryFolder()

    @Test
    fun `unzipFile extracts a normal archive under the destination`() {
        val zip = folder.newFile("good.zip").toPath()
        ZipOutputStream(FileOutputStream(zip.toFile())).use { zos ->
            zos.putNextEntry(ZipEntry("sources/Foo.java"))
            zos.write("class Foo {}".toByteArray())
            zos.closeEntry()
        }
        val dest = folder.newFolder("out").toPath()

        assertThat(unzipFile(zip, dest)).isTrue()
        assertThat(dest.resolve("sources/Foo.java")).exists()
        assertThat(dest.resolve("sources/Foo.java").readText()).isEqualTo("class Foo {}")
    }

    @Test
    fun `unzipFile extracts an entry with an absolute name under the destination`() {
        val zip = folder.newFile("absolute.zip").toPath()
        ZipOutputStream(FileOutputStream(zip.toFile())).use { zos ->
            zos.putNextEntry(ZipEntry("/outside/file.txt"))
            zos.write("inside".toByteArray())
            zos.closeEntry()
        }
        val dest = folder.newFolder("out").toPath()

        assertThat(unzipFile(zip, dest)).isTrue()
        assertThat(dest.resolve("outside/file.txt").readText()).isEqualTo("inside")
    }

    @Test
    fun `unzipFile rejects an entry that resolves outside the destination with the shared message`() {
        val zip = folder.newFile("parent.zip").toPath()
        ZipOutputStream(FileOutputStream(zip.toFile())).use { zos ->
            zos.putNextEntry(ZipEntry("../outside.txt"))
            zos.write("outside".toByteArray())
            zos.closeEntry()
        }
        val dest = folder.newFolder("out").toPath()

        assertThatThrownBy { unzipFile(zip, dest) }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessage("Zip entry '../outside.txt' resolves outside the extraction directory")
    }

    @Test
    fun `unzipFile aborts on an entry that resolves outside the destination and writes nothing outside it`() {
        val zip = folder.newFile("outside.zip").toPath()
        ZipOutputStream(FileOutputStream(zip.toFile())).use { zos ->
            zos.putNextEntry(ZipEntry("good.txt"))
            zos.write("ok".toByteArray())
            zos.closeEntry()
            // java.util.zip.ZipFile returns this name verbatim (no normalization), so resolveZipEntryUnderRoot must reject it.
            zos.putNextEntry(ZipEntry("../outside.txt"))
            zos.write("outside".toByteArray())
            zos.closeEntry()
        }
        val dest = folder.newFolder("out").toPath()

        assertThatThrownBy { unzipFile(zip, dest) }
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThat(dest.parent.resolve("outside.txt").exists()).isFalse()
    }

    @Test
    fun `unzipFile with extractOnlySources rejects a source entry that resolves outside the destination`() {
        val zip = folder.newFile("outside-sources.zip").toPath()
        ZipOutputStream(FileOutputStream(zip.toFile())).use { zos ->
            zos.putNextEntry(ZipEntry("sources/../../outside.txt"))
            zos.write("outside".toByteArray())
            zos.closeEntry()
        }
        val dest = folder.newFolder("out").toPath()

        assertThatThrownBy { unzipFile(zip, dest, extractOnlySources = true) }
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThat(dest.parent.resolve("outside.txt").exists()).isFalse()
    }

    @Test
    fun `unzipFile with extractOnlySources extracts source entries and skips the others`() {
        val zip = folder.newFile("client-build.zip").toPath()
        ZipOutputStream(FileOutputStream(zip.toFile())).use { zos ->
            listOf("sources/Foo.java", "manifest.json").forEach { name ->
                zos.putNextEntry(ZipEntry(name))
                zos.write("x".toByteArray())
                zos.closeEntry()
            }
        }
        val dest = folder.newFolder("out").toPath()

        assertThat(unzipFile(zip, dest, extractOnlySources = true)).isTrue()
        assertThat(dest.resolve("sources/Foo.java")).exists()
        assertThat(dest.resolve("manifest.json")).doesNotExist()
    }

    @Test
    fun `unzipFile with isSqlMetadata extracts the basename under the destination`() {
        val zip = folder.newFile("sql.zip").toPath()
        // A real zip separates folders with '/' on every platform, including Windows.
        ZipOutputStream(FileOutputStream(zip.toFile())).use { zos ->
            zos.putNextEntry(ZipEntry("nested/dir/meta.sct"))
            zos.write("S".toByteArray())
            zos.closeEntry()
        }
        val dest = folder.newFolder("out").toPath()

        assertThat(unzipFile(zip, dest, isSqlMetadata = true)).isTrue()
        assertThat(dest.toFile().list()).containsExactly("meta.sct")
    }

    @Test
    fun `unzipFile with isSqlMetadata flattens backslash entry names and skips backslash folder entries`() {
        val zip = folder.newFile("sql-backslash.zip").toPath()
        ZipOutputStream(FileOutputStream(zip.toFile())).use { zos ->
            // ZipEntry.isDirectory checks only for a trailing '/', so this folder entry reaches the flattening step.
            zos.putNextEntry(ZipEntry("nested\\dir\\"))
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("nested\\dir\\meta.sct"))
            zos.write("S".toByteArray())
            zos.closeEntry()
        }
        val dest = folder.newFolder("out").toPath()

        assertThat(unzipFile(zip, dest, isSqlMetadata = true)).isTrue()
        assertThat(dest.toFile().list()).containsExactly("meta.sct")
    }

    @Test
    fun `unzipFile writes no entry when one entry is rejected`() {
        val zip = folder.newFile("mixed.zip").toPath()
        ZipOutputStream(FileOutputStream(zip.toFile())).use { zos ->
            listOf("first.txt", "../outside.txt", "last.txt").forEach { name ->
                zos.putNextEntry(ZipEntry(name))
                zos.write("x".toByteArray())
                zos.closeEntry()
            }
        }
        val dest = folder.newFolder("out").toPath()

        assertThatThrownBy { unzipFile(zip, dest) }
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThat(dest.resolve("first.txt").exists()).isFalse()
        assertThat(dest.resolve("last.txt").exists()).isFalse()
        assertThat(dest.parent.resolve("outside.txt").exists()).isFalse()
    }

    @Test
    fun `extractSctMetadataFile returns the sct file from a metadata zip`() {
        val zip = folder.newFile("metadata.zip").toPath()
        ZipOutputStream(FileOutputStream(zip.toFile())).use { zos ->
            zos.putNextEntry(ZipEntry("project.sct"))
            zos.write("<project/>".toByteArray())
            zos.closeEntry()
        }
        val dest = folder.newFolder("sql")

        assertThat(extractSctMetadataFile(zip, dest)).isEqualTo(dest.resolve("project.sct"))
    }

    @Test
    fun `extractSctMetadataFile returns null and extracts nothing when an entry is rejected`() {
        val zip = folder.newFile("metadata-rejected.zip").toPath()
        ZipOutputStream(FileOutputStream(zip.toFile())).use { zos ->
            // ".." is rejected on every platform, also after the SQL metadata flattening to the last name segment.
            listOf("project.sct", "..").forEach { name ->
                zos.putNextEntry(ZipEntry(name))
                zos.write("x".toByteArray())
                zos.closeEntry()
            }
        }
        val dest = folder.newFolder("sql")

        assertThat(extractSctMetadataFile(zip, dest)).isNull()
        assertThat(dest.listFiles()).isEmpty()
    }

    @Test
    fun `extractSctMetadataFile returns null for a file that is not a zip`() {
        // The SQL metadata file chooser accepts any file, and ZipFile throws an IOException for one that is not a zip.
        val notZip = folder.newFile("metadata.zip")
        notZip.writeText("this is not a zip archive")
        val dest = folder.newFolder("sql")

        assertThat(extractSctMetadataFile(notZip.toPath(), dest)).isNull()
        assertThat(dest.listFiles()).isEmpty()
    }
}
