/*
 * Copyright (C) 2026 The FlorisBoard Contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package dev.patrickgold.florisboard.ime.io

import kotlinx.serialization.KSerializer
import kotlinx.serialization.StringFormat
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okio.Buffer
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.buffer
import okio.openZip
import okio.sink
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.uuid.Uuid

private const val MAX_UNZIP_ENTRIES = 10_000
private const val MAX_UNZIP_FILE_BYTES = 128L * 1024 * 1024 // 128 MiB
private const val MAX_UNZIP_TOTAL_BYTES = 512L * 1024 * 1024 // 512 MiB
private const val UNZIP_COPY_BUFFER_BYTES = 8L * 1024

fun Storage.readText(
    ref: FlorisRef,
): String {
    return source(ref).buffer().use { it.readString(Charsets.UTF_8) }
}

fun <T> Storage.readJson(
    ref: FlorisRef,
    serializer: KSerializer<T>,
    config: StringFormat = Json,
): T {
    val jsonStr = readText(ref)
    return config.decodeFromString(serializer, jsonStr)
}

inline fun <reified T> Storage.readJson(
    ref: FlorisRef,
    config: StringFormat = Json,
): T {
    val jsonStr = readText(ref)
    return config.decodeFromString(jsonStr)
}

fun Storage.writeText(
    ref: FlorisRef,
    text: String,
) {
    sink(ref).buffer().use { it.writeString(text, Charsets.UTF_8) }
}

fun <T> Storage.writeJson(
    ref: FlorisRef,
    value: T,
    serializer: KSerializer<T>,
    config: StringFormat = Json,
) {
    val jsonStr = config.encodeToString(serializer, value)
    writeText(ref, jsonStr)
}

inline fun <reified T> Storage.writeJson(
    ref: FlorisRef,
    value: T,
    config: StringFormat = Json,
) {
    val jsonStr = config.encodeToString(value)
    writeText(ref, jsonStr)
}

private val WORKSPACES_BASE_REF = FlorisRef.cache("workspaces")

fun Storage.createWorkspace(): FlorisRef {
    val id = Uuid.random().toHexDashString()
    val ref = WORKSPACES_BASE_REF.subRef(id)
    mkdirs(ref)
    return ref
}

fun Storage.deleteAllWorkspaces() {
    deleteContents(WORKSPACES_BASE_REF)
}

private fun resolveZipTarget(normalizedDst: Path, entry: Path): Path {
    val rawRel = entry.toString().removePrefix("/")
    if (rawRel.isEmpty() || rawRel == ".") return normalizedDst
    val entryRel = rawRel.toPath()
    if (entryRel.isAbsolute || entryRel.segments.any { it == ".." }) {
        throw IOException("unsafe zip entry path: '$entry'")
    }
    val target = (normalizedDst / entryRel).normalized()
    val dstSegments = normalizedDst.segments
    val targetSegments = target.segments
    if (target.isAbsolute != normalizedDst.isAbsolute ||
        targetSegments.size < dstSegments.size ||
        targetSegments.subList(0, dstSegments.size) != dstSegments
    ) {
        throw IOException("zip entry escapes target directory: '$entry'")
    }
    return target
}

fun Storage.unzip(srcRef: FlorisRef, dstRef: FlorisRef) {
    val (srcFs, srcPath) = resolve(srcRef)
    val (dstFs, dstPath) = resolve(dstRef)
    val normalizedDst = dstPath.normalized()
    dstFs.createDirectories(normalizedDst)
    val zipFs = srcFs.openZip(srcPath)
    var entryCount = 0
    var totalBytes = 0L
    val copyBuffer = Buffer()
    for (entry in zipFs.listRecursively(".".toPath())) {
        entryCount += 1
        if (entryCount > MAX_UNZIP_ENTRIES) {
            throw IOException("zip archive exceeds maximum entry count ($MAX_UNZIP_ENTRIES)")
        }
        val targetPath = resolveZipTarget(normalizedDst, entry)
        val meta = zipFs.metadata(entry)
        if (meta.isDirectory) {
            dstFs.createDirectories(targetPath)
        } else if (meta.isRegularFile) {
            targetPath.parent?.let { dstFs.createDirectories(it) }
            var entryBytes = 0L
            zipFs.source(entry).use { source ->
                dstFs.sink(targetPath).buffer().use { sink ->
                    while (true) {
                        val read = source.read(copyBuffer, UNZIP_COPY_BUFFER_BYTES)
                        if (read == -1L) break
                        entryBytes += read
                        totalBytes += read
                        if (entryBytes > MAX_UNZIP_FILE_BYTES) {
                            throw IOException("zip entry exceeds maximum file size: '$entry'")
                        }
                        if (totalBytes > MAX_UNZIP_TOTAL_BYTES) {
                            throw IOException("zip archive exceeds maximum extracted size ($MAX_UNZIP_TOTAL_BYTES bytes)")
                        }
                        sink.write(copyBuffer, read)
                    }
                }
            }
        } else {
            throw IOException("invalid entry: '$entry'")
        }
    }
}

fun Storage.zip(srcRef: FlorisRef, dstRef: FlorisRef) {
    val (srcFs, srcPath) = resolve(srcRef)
    val (dstFs, dstPath) = resolve(dstRef)
    ZipOutputStream(dstFs.sink(dstPath).buffer().outputStream()).use { zip ->
        for (path in srcFs.listRecursively(srcPath)) {
            val name = path.relativeTo(srcPath).segments.joinToString("/")
            if (srcFs.metadata(path).isDirectory) {
                zip.putNextEntry(ZipEntry("$name/"))
            } else {
                zip.putNextEntry(ZipEntry(name))
                srcFs.source(path).buffer().use { it.readAll(zip.sink()) }
            }
            zip.closeEntry()
        }
    }
}
