package com.lightreader.core.sync

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import com.lightreader.core.data.BackupBookmark
import com.lightreader.core.data.BookWorkspace
import com.lightreader.core.data.CoverStore
import com.lightreader.core.data.db.AppDatabase
import com.lightreader.core.data.db.BookEntity
import com.lightreader.core.data.db.BookmarkEntity
import com.lightreader.core.data.db.FolderEntity
import com.lightreader.core.data.db.ProgressEntity
import com.lightreader.core.format.DocumentSource
import com.lightreader.core.format.ParserRegistry
import com.lightreader.core.model.BookFormat
import com.lightreader.core.model.CoverProvider
import com.lightreader.core.model.ReadingLocation
import com.lightreader.core.model.ShelfKind
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.DigestOutputStream
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal data class NearbyProgress(val position: ReadingLocation, val updatedAt: Long)

@Serializable
internal data class NearbyBook(
    val hash: String,
    val size: Int,
    val fileName: String,
    val title: String,
    val author: String?,
    val format: String,
    val shelf: String,
    val folder: String?,
    val lastOpenedAt: Long?,
    val progress: NearbyProgress?,
    val bookmarks: List<BackupBookmark>,
)

@Serializable
internal data class NearbyCatalog(val books: List<NearbyBook>, val folders: List<String>)

internal data class NearbyResult(val sent: Int, val received: Int, val progress: Int, val bookmarks: Int, val skipped: Int)

internal enum class SyncPhase { PREPARE, SEND, RECEIVE, SAVE }
internal data class SyncWork(val phase: SyncPhase, val count: Int = 0, val total: Int = 0, val name: String = "")

internal class NearbyLibrarySync(
    private val context: Context,
    private val workspace: BookWorkspace,
    private val database: AppDatabase,
    private val registry: ParserRegistry,
    private val covers: CoverStore,
) {
    private val bookDao get() = database.bookDao()
    private val progressDao get() = database.progressDao()
    private val bookmarkDao get() = database.bookmarkDao()
    private val folders get() = database.folderDao()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val mutex = Mutex()

    private data class LocalBook(val entry: NearbyBook, val source: DocumentSource, val id: Long)
    private data class LocalLibrary(val catalog: NearbyCatalog, val entries: Map<String, LocalBook>, val skipped: Int)
    private data class ImportedBook(val entry: NearbyBook, val file: File, val id: Long)
    private data class MergeStats(val added: List<ImportedBook>, val progress: Int, val bookmarks: Int)

    /** Prepare before hosting or connecting. All socket calls and file hashing run off the UI thread. */
    suspend fun run(
        host: Boolean,
        onWork: (SyncWork) -> Unit,
        connect: () -> NearbyChannel,
    ): NearbyResult = withContext(Dispatchers.IO) {
        mutex.withLock {
            val local = readLibrary(onWork)
            coroutineContext.ensureActive()
            exchange(host, connect(), local, onWork)
        }
    }

    private suspend fun readLibrary(onWork: (SyncWork) -> Unit): LocalLibrary {
        val books = bookDao.observeAll().first().sortedBy { it.id }
        var skipped = 0
        val entries = linkedMapOf<String, LocalBook>()
        for ((index, book) in books.withIndex()) {
            coroutineContext.ensureActive()
            onWork(SyncWork(SyncPhase.PREPARE, index, books.size, book.title))
            val source = DocumentSource(book.uri, book.fileName, book.fileSize, book.mimeType)
            val fingerprint = try {
                fingerprint(source)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                skipped++
                continue
            }
            val (hash, size) = fingerprint
            val position = progressDao.find(book.id)?.toNearby()
            val marks = bookmarkDao.observeForBook(book.id).first().mapNotNull { it.toNearbyBookmark() }
            val entry = NearbyBook(hash, size, book.fileName, book.title, book.author, book.format,
                book.shelfKind, book.folderName, book.lastOpenedAt, position, marks)
            val previous = entries[hash]
            entries[hash] = if (previous == null) LocalBook(entry, source, book.id) else previous.copy(
                entry = previous.entry.copy(
                    progress = latest(previous.entry.progress, position),
                    bookmarks = (previous.entry.bookmarks + marks).distinct(),
                ),
            )
        }
        val catalog = NearbyCatalog(entries.values.map { it.entry }, folders.observeAll().first().map { it.name })
        return LocalLibrary(catalog, entries, skipped)
    }

    private suspend fun fingerprint(source: DocumentSource): Pair<String, Int> {
        val digest = MessageDigest.getInstance("SHA-256")
        var size = 0L
        source.openInput(context).use { input ->
            val buffer = ByteArray(128 * 1024)
            while (true) {
                coroutineContext.ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                size += count
                check(size <= Int.MAX_VALUE) { "文件过大" }
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().hex() to size.toInt()
    }

    private suspend fun exchange(
        host: Boolean, channel: NearbyChannel, local: LocalLibrary, onWork: (SyncWork) -> Unit,
    ): NearbyResult {
        val packet = json.encodeToString(NearbyCatalog.serializer(), local.catalog).toByteArray()
        check(packet.size <= MAX_CATALOG) { "书架同步清单超过大小上限。" }
        if (host) channel.send(packet)
        val remote = json.decodeFromString<NearbyCatalog>(channel.receive(MAX_CATALOG).decodeToString())
        validate(remote)
        if (!host) channel.send(packet)

        val have = remote.books.associateBy { it.hash }
        val send = local.entries.values.filter { it.entry.hash !in have }
        val receive = remote.books.filter { it.hash !in local.entries }
        val receivedFiles = mutableMapOf<String, File>()
        val storage = workspace.nearbyBooksDir
        check(storage.isDirectory) { "无法创建书籍目录。" }
        storage.listFiles { file -> file.name.startsWith("incoming-") && file.name.endsWith(".part") }
            ?.forEach { it.delete() }

        try {
            if (host) sendFiles(channel, send, onWork)
            for ((index, entry) in receive.withIndex()) {
                coroutineContext.ensureActive()
                onWork(SyncWork(SyncPhase.RECEIVE, index, receive.size, entry.title))
                check(storage.usableSpace >= entry.size) { "设备存储空间不足。" }
                val file = File.createTempFile("incoming-", ".part", storage)
                receivedFiles[entry.hash] = file
                val digest = MessageDigest.getInstance("SHA-256")
                DigestOutputStream(file.outputStream().buffered(), digest).use { output ->
                    channel.receiveExact(output, entry.size)
                }
                check(digest.digest().hex() == entry.hash) { "文件校验失败，请重新同步。" }
            }
            if (!host) sendFiles(channel, send, onWork)
            onWork(SyncWork(SyncPhase.SAVE))
            val stats = merge(remote, local.entries, receivedFiles, storage)
            channel.send(byteArrayOf(1))
            check(channel.receive(1).contentEquals(byteArrayOf(1))) { "另一台设备未确认保存。" }
            for ((index, book) in stats.added.withIndex()) {
                onWork(SyncWork(SyncPhase.SAVE, index, stats.added.size, book.entry.title))
                generateCover(book.entry, book.file, book.id)
            }
            return NearbyResult(send.size, stats.added.size, stats.progress, stats.bookmarks, local.skipped)
        } finally {
            receivedFiles.values.forEach { it.delete() }
        }
    }

    private suspend fun sendFiles(channel: NearbyChannel, books: List<LocalBook>, onWork: (SyncWork) -> Unit) {
        for ((index, book) in books.withIndex()) {
            coroutineContext.ensureActive()
            onWork(SyncWork(SyncPhase.SEND, index, books.size, book.entry.title))
            book.source.openInput(context).use { channel.send(it, book.entry.size) }
        }
    }

    private fun validate(catalog: NearbyCatalog) {
        val ids = hashSetOf<String>()
        require(catalog.books.all {
            it.hash.matches(HASH) && ids.add(it.hash) && it.size >= 0 && it.fileName.isNotBlank() &&
                BookFormat.fromId(it.format) != BookFormat.UNKNOWN
        }) { "另一台设备发送了无效的书架清单。" }
    }

    private suspend fun merge(
        remote: NearbyCatalog, local: Map<String, LocalBook>, incoming: Map<String, File>, storage: File,
    ): MergeStats {
        val added = mutableListOf<ImportedBook>()
        var advanced = 0
        var marks = 0
        remote.folders.filter(String::isNotBlank).forEach { folders.insert(FolderEntity(it)) }

        for (entry in remote.books) {
            coroutineContext.ensureActive()
            val existing = local[entry.hash]?.let { bookDao.find(it.id) }
            val file = if (existing == null) {
                val temp = checkNotNull(incoming[entry.hash]) { "本机书架在同步期间发生变化，请重试。" }
                val target = File(storage, entry.hash)
                Files.move(temp.toPath(), target.toPath(), REPLACE_EXISTING, ATOMIC_MOVE)
                target
            } else null

            val id = database.withTransaction {
                val bookId = existing?.id ?: addBook(entry, checkNotNull(file))
                val current = progressDao.find(bookId)?.toNearby()
                val selected = latest(current, entry.progress)
                if (selected != null && selected != current) {
                    val pos = selected.position
                    progressDao.upsert(ProgressEntity(bookId, pos.chapterIndex, pos.charOffset, pos.pageIndex,
                        pos.zoom, pos.scrollY, pos.percentage, pos.pageCount, selected.updatedAt))
                    bookDao.updateProgressSummary(bookId, pos.percentage, json.encodeToString(ReadingLocation.serializer(), pos))
                    advanced++
                }
                val lastRead = entry.lastOpenedAt
                if (lastRead != null && lastRead > (existing?.lastOpenedAt ?: 0)) bookDao.markOpened(bookId, lastRead)
                marks += addBookmarks(bookId, entry.bookmarks)
                bookId
            }
            if (file != null) added.add(ImportedBook(entry, file, id))
        }
        return MergeStats(added, advanced, marks)
    }

    private suspend fun addBook(entry: NearbyBook, file: File): Long {
        val uri = Uri.fromFile(file).toString()
        val folder = entry.folder?.takeIf { it.isNotBlank() }
        if (folder != null) folders.insert(FolderEntity(folder))
        val format = BookFormat.fromId(entry.format)
        val id = bookDao.insert(BookEntity(
            uri = uri, folderName = folder, fileName = entry.fileName,
            title = entry.title, author = entry.author, format = format.id,
            shelfKind = ShelfKind.fromId(entry.shelf).id, mimeType = format.mimeTypes.firstOrNull(),
            fileSize = entry.size.toLong(), coverPath = null, addedAt = System.currentTimeMillis(),
            lastOpenedAt = entry.lastOpenedAt, progressPercent = 0f, lastLocationJson = null,
        ))
        return if (id > 0) id else checkNotNull(bookDao.findByUri(uri)).id
    }

    private suspend fun generateCover(entry: NearbyBook, file: File, id: Long) {
        try {
            val format = BookFormat.fromId(entry.format)
            val source = DocumentSource(Uri.fromFile(file).toString(), entry.fileName, entry.size.toLong(),
                format.mimeTypes.firstOrNull())
            val document = registry.open(context, source, format).first
            try {
                if (document is CoverProvider) {
                    covers.write(id, document.loadCover())?.let { bookDao.updateCover(id, it) }
                }
            } finally {
                document.close()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A cover is optional. The verified original is already available to the reader.
        }
    }

    private suspend fun addBookmarks(bookId: Long, incoming: List<BackupBookmark>): Int {
        val stored = bookmarkDao.observeForBook(bookId).first().mapNotNull { it.toNearbyBookmark() }.toHashSet()
        var added = 0
        for (bookmark in incoming) {
            if (!stored.add(bookmark)) continue
            val pos = bookmark.location
            val mark = BookmarkEntity(bookId = bookId, chapterIndex = pos.chapterIndex, charOffset = pos.charOffset,
                pageIndex = pos.pageIndex, locationJson = json.encodeToString(ReadingLocation.serializer(), pos),
                title = bookmark.title, snippet = bookmark.snippet, note = bookmark.note, createdAt = bookmark.createdAt)
            bookmarkDao.insert(mark)
            added++
        }
        return added
    }

    private fun BookmarkEntity.toNearbyBookmark(): BackupBookmark? = runCatching {
        BackupBookmark(json.decodeFromString<ReadingLocation>(locationJson), title, snippet, note, createdAt)
    }.getOrNull()

    private fun latest(a: NearbyProgress?, b: NearbyProgress?): NearbyProgress? {
        if (a == null || b == null) return a ?: b
        if (a.updatedAt != b.updatedAt) return if (a.updatedAt > b.updatedAt) a else b
        return if (json.encodeToString(ReadingLocation.serializer(), a.position) >=
            json.encodeToString(ReadingLocation.serializer(), b.position)) a else b
    }

    private fun ProgressEntity.toNearby() = NearbyProgress(
        ReadingLocation(chapterIndex, charOffset, pageIndex, zoom, scrollY, percentage, pageCount), updatedAt,
    )

    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

    private companion object {
        val HASH = Regex("[a-f0-9]{64}")
        const val MAX_CATALOG = 16 * 1024 * 1024
    }
}
