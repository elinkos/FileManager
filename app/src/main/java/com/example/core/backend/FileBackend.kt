package com.example.core.backend

import com.example.core.model.*
import java.io.InputStream
import java.io.OutputStream

interface FileBackend {
    val type: BackendType
    suspend fun listChildren(parent: FileRef, showHidden: Boolean): Result<List<FileNode>>
    suspend fun capabilities(target: FileRef): Set<BackendFlag>
    suspend fun createDirectory(parent: FileRef, name: String): Result<FileRef>
    suspend fun rename(target: FileRef, newName: String): Result<FileRef>
    suspend fun openInputStream(target: FileRef): Result<InputStream>
    suspend fun openOutputStream(parent: FileRef, name: String, mimeType: String): Result<Pair<FileRef, OutputStream>>
    suspend fun deletePermanent(target: FileRef): Result<Unit>
    suspend fun getAvailableSpace(target: FileRef): Long
    suspend fun computeFolderSize(folder: FileRef, showHidden: Boolean): Long
}
