@file:Suppress("INVISIBLE_REFERENCE", "INVISIBLE_MEMBER")
package com.lightreader.core.data

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.preferencesDataStoreFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import java.util.UUID
import androidx.datastore.core.okio.OkioStorage
import androidx.datastore.preferences.core.PreferencesSerializer
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.Path
import okio.Path.Companion.toPath

/** A real DataStore with a lifetime matching one Robolectric sandbox, including on Windows. */
class TestPreferenceStore(context: Context) : AutoCloseable {
    private val job = SupervisorJob()
    private val file = java.io.File(System.getProperty("java.io.tmpdir"), "lr-${UUID.randomUUID()}.preferences_pb")
    private val store = PreferenceDataStoreFactory.create(
        // Android 的原子替换在 Windows File.renameTo 上不可用；测试仍写真实 protobuf 文件。
        storage = OkioStorage(
            fileSystem = object : ForwardingFileSystem(FileSystem.SYSTEM) {
                override fun atomicMove(source: Path, target: Path) {
                    java.nio.file.Files.move(source.toFile().toPath(), target.toFile().toPath(),
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                }
            },
            serializer = PreferencesSerializer,
            producePath = { file.absolutePath.toPath() },
        ),
        scope = CoroutineScope(job + Dispatchers.IO),
    )
    val settings = SettingsStore(context, store)
    override fun close() = runBlocking { job.cancelAndJoin() }
}
