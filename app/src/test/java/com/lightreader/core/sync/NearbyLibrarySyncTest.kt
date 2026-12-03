package com.lightreader.core.sync

import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.lightreader.core.data.BookWorkspace
import com.lightreader.core.data.CoverStore
import com.lightreader.core.data.db.AppDatabase
import com.lightreader.core.data.db.BookEntity
import com.lightreader.core.data.db.BookmarkEntity
import com.lightreader.core.data.db.FolderEntity
import com.lightreader.core.data.db.ProgressEntity
import com.lightreader.core.format.ParserFactory
import com.lightreader.core.model.ReadingLocation
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import javax.crypto.AEADBadTagException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NearbyLibrarySyncTest {
    @Test
    fun mergesBothShelvesAndOnlyTransfersMissingFiles() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val a = Device(context, "a")
        val b = Device(context, "b")
        try {
            val shared = "相同文件\n".repeat(20)
            val onlyA = "甲设备的内容\n".repeat(18_000)
            val onlyB = "乙设备的内容\n".repeat(16_000)
            val first = a.book("shared.txt", shared, updatedAt = 100, offset = 800)
            val second = b.book("另一个文件名.txt", shared, updatedAt = 200, offset = 20)
            a.book("同名.txt", onlyA, folder = "小说", updatedAt = 90, offset = 12)
            b.book("同名.txt", onlyB, folder = "资料")
            a.database.folderDao().insert(FolderEntity("空文件夹"))
            a.bookmark(first, 1, pretty = true)
            b.bookmark(second, 2, pretty = false)
            a.bookmark(first, 2, pretty = true)

            val (onA, onB) = exchange(a, b)
            assertEquals(NearbyResult(1, 1, 1, 0, 0), onA)
            assertEquals(NearbyResult(1, 1, 1, 1, 0), onB)
            for (device in listOf(a, b)) {
                val rows = device.database.bookDao().observeAll().first()
                assertEquals(3, rows.size)
                assertEquals(setOf(onlyA, onlyB), rows.filter { it.fileName == "同名.txt" }.map {
                    File(checkNotNull(Uri.parse(it.uri).path)).readText()
                }.toSet())
                assertEquals(setOf("空文件夹", "小说", "资料"),
                    device.database.folderDao().observeAll().first().map { it.name }.toSet())
                assertEquals("小说", rows.single { it.fileName == "同名.txt" && it.folderName == "小说" }.folderName)
            }
            // Most recent position wins, including going backwards.
            assertEquals(20, a.database.progressDao().find(first)?.charOffset)
            assertEquals(200L, a.database.progressDao().find(first)?.updatedAt)
            assertEquals(2, a.database.bookmarkDao().observeForBook(first).first().size)
            assertEquals(2, b.database.bookmarkDao().observeForBook(second).first().size)

            val (againA, againB) = exchange(a, b)
            val empty = NearbyResult(0, 0, 0, 0, 0)
            assertEquals(empty, againA)
            assertEquals(empty, againB)
        } finally {
            a.database.close()
            b.database.close()
        }
    }

    @Test
    fun verifiesPairingCodeBeforeSendingLibraryData() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val a = Device(context, "host")
        val b = Device(context, "peer")
        try {
            a.book("only-host.txt", "只有主机持有")
            val failure = runCatching { exchange(a, b, wrongCode = true) }.exceptionOrNull()
            assertTrue("Authentication must reject a wrong connection code",
                generateSequence(failure) { it.cause }.any {
                    it is AEADBadTagException || it.suppressed.any { cause -> cause is AEADBadTagException }
                })
            assertEquals(0, b.database.bookDao().count())
            val retry = exchange(a, b)
            assertEquals(1, retry.second.received)
        } finally {
            a.database.close()
            b.database.close()
        }
    }

    @Test
    fun interruptedFileIsNotAddedAndTheNextSessionCanRetry() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val receiver = Device(context, "receiver")
        val sender = Device(context, "sender")
        try {
            val text = "跨块传输的正文\n".repeat(14_000)
            sender.book("中断.txt", text)
            val payload = text.toByteArray()
            val hash = MessageDigest.getInstance("SHA-256").digest(payload).joinToString("") { "%02x".format(it) }
            val entry = NearbyBook(hash, payload.size, "中断.txt", "中断", null, "txt", "book",
                null, null, null, emptyList())
            val catalog = kotlinx.serialization.json.Json.encodeToString(
                NearbyCatalog.serializer(), NearbyCatalog(listOf(entry), emptyList()),
            ).toByteArray()
            val loop = InetAddress.getLoopbackAddress()
            val result = runCatching {
                coroutineScope {
                    ServerSocket(0, 5, loop).use { server ->
                        server.soTimeout = 10_000
                        val code = NearbyChannel.newCode()
                        val receiving = async(Dispatchers.IO) {
                            server.accept().use { socket ->
                                socket.soTimeout = 10_000
                                receiver.sync.run(true, {}) { channel(socket, code, true) }
                            }
                        }
                        async(Dispatchers.IO) {
                            Socket(loop, server.localPort).use { socket ->
                                socket.soTimeout = 10_000
                                val peer = channel(socket, code, false)
                                peer.receive(1_000)
                                peer.send(catalog)
                                // Stop after the first encrypted block of the announced file.
                                runCatching { peer.send(payload.inputStream(0, 70_000), payload.size) }
                            }
                        }.await()
                        receiving.await()
                    }
                }
            }
            assertTrue(result.isFailure)
            assertEquals(0, receiver.database.bookDao().count())
            assertTrue(receiver.syncFiles().isEmpty())
            assertEquals(1, exchange(receiver, sender).first.received)
        } finally {
            receiver.database.close()
            sender.database.close()
        }
    }

    @Test
    fun acceptsPrivateAddressesAndRejectsOtherDestinations() {
        assertEquals(42950, NearbyTransport.parseEndpoint("192.168.43.1:42950").port)
        assertEquals("10.0.0.1", NearbyTransport.parseEndpoint("10.0.0.1:4321").address.hostAddress)
        for (text in listOf("localhost:5000", "8.8.8.8:5000", "127.0.0.1:5000",
            "192.168.256.1:5000", "192.168.1.1:0", "192.168.1.1:70000")) {
            assertFalse(text, runCatching { NearbyTransport.parseEndpoint(text) }.isSuccess)
        }
    }

    private suspend fun exchange(a: Device, b: Device, wrongCode: Boolean = false) = coroutineScope {
        val loop = InetAddress.getLoopbackAddress()
        ServerSocket(0, 5, loop).use { server ->
            server.soTimeout = 10_000
            val code = NearbyChannel.newCode()
            val host = async(Dispatchers.IO) {
                server.accept().use { socket ->
                    socket.soTimeout = 10_000
                    a.sync.run(true, {}) { channel(socket, code, true) }
                }
            }
            val guest = async(Dispatchers.IO) {
                Socket(loop, server.localPort).use { socket ->
                    socket.soTimeout = 10_000
                    b.sync.run(false, {}) {
                        val guestCode = if (wrongCode) "2222222222222222".takeUnless { it == code }
                            ?: "3333333333333333" else code
                        channel(socket, guestCode, false)
                    }
                }
            }
            host.await() to guest.await()
        }
    }

    private fun channel(socket: Socket, code: String, host: Boolean) =
        NearbyChannel(socket.getInputStream(), socket.getOutputStream(), code, host)

    private class Device(base: Context, label: String) {
        private val root = kotlin.io.path.createTempDirectory("lightreader-nearby-$label-").toFile()
        private val context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = root
        }
        val database = Room.inMemoryDatabaseBuilder(base, AppDatabase::class.java).allowMainThreadQueries().build()
        private val workspace = BookWorkspace(context)
        val sync = NearbyLibrarySync(context, workspace, database, ParserFactory.createRegistry(), CoverStore(workspace))

        fun syncFiles(): List<File> = workspace.nearbyBooksDir.listFiles().orEmpty().toList()

        suspend fun book(
            name: String, message: String, folder: String? = null, updatedAt: Long? = null, offset: Int = 0,
        ): Long {
            val file = File.createTempFile("input-", ".txt", root)
            file.writeText(message)
            if (folder != null) database.folderDao().insert(FolderEntity(folder))
            val id = database.bookDao().insert(BookEntity(uri = Uri.fromFile(file).toString(), fileName = name,
                title = name, author = null, format = "txt", folderName = folder, mimeType = "text/plain",
                fileSize = file.length(), coverPath = null, addedAt = 0, lastOpenedAt = updatedAt,
                progressPercent = 0f, lastLocationJson = null))
            if (updatedAt != null) database.progressDao().upsert(ProgressEntity(id, 0, offset, 0, 1f, 0, 0.2f, 0, updatedAt))
            return id
        }

        suspend fun bookmark(id: Long, marker: Int, pretty: Boolean) {
            val pos = ReadingLocation(charOffset = marker)
            val codec = kotlinx.serialization.json.Json { prettyPrint = pretty }
            database.bookmarkDao().insert(BookmarkEntity(bookId = id, chapterIndex = 0, charOffset = marker,
                pageIndex = 0, locationJson = codec.encodeToString(ReadingLocation.serializer(), pos),
                title = "测试书签", snippet = "", note = "笔记", createdAt = marker.toLong()))
        }
    }
}
