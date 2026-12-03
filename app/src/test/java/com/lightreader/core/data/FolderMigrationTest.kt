package com.lightreader.core.data
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.lightreader.core.data.db.AppDatabase
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class FolderMigrationTest {
    @Test fun `version three upgrades without losing book progress`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "migration-${java.util.UUID.randomUUID()}.db"
        val file = context.getDatabasePath(name)
        file.parentFile!!.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { old ->
            old.execSQL("CREATE TABLE IF NOT EXISTS `books` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `uri` TEXT NOT NULL, `fileName` TEXT NOT NULL, `title` TEXT NOT NULL, `author` TEXT, `format` TEXT NOT NULL, `shelfKind` TEXT NOT NULL DEFAULT 'book', `mimeType` TEXT, `fileSize` INTEGER NOT NULL, `coverPath` TEXT, `addedAt` INTEGER NOT NULL, `lastOpenedAt` INTEGER, `progressPercent` REAL NOT NULL, `lastLocationJson` TEXT)")
            old.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_books_uri` ON `books` (`uri`)")
            old.execSQL("CREATE INDEX IF NOT EXISTS `index_books_lastOpenedAt` ON `books` (`lastOpenedAt`)")
            old.execSQL("CREATE TABLE IF NOT EXISTS `progress` (`bookId` INTEGER NOT NULL, `chapterIndex` INTEGER NOT NULL, `charOffset` INTEGER NOT NULL, `pageIndex` INTEGER NOT NULL, `zoom` REAL NOT NULL, `scrollY` INTEGER NOT NULL, `percentage` REAL NOT NULL, `pageCount` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`bookId`))")
            old.execSQL("CREATE TABLE IF NOT EXISTS `bookmarks` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `bookId` INTEGER NOT NULL, `chapterIndex` INTEGER NOT NULL, `charOffset` INTEGER NOT NULL, `pageIndex` INTEGER NOT NULL, `locationJson` TEXT NOT NULL, `title` TEXT NOT NULL, `snippet` TEXT NOT NULL, `note` TEXT, `createdAt` INTEGER NOT NULL)")
            old.execSQL("CREATE INDEX IF NOT EXISTS `index_bookmarks_bookId` ON `bookmarks` (`bookId`)")
            old.execSQL("CREATE TABLE IF NOT EXISTS `fonts` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `displayName` TEXT NOT NULL, `fileName` TEXT NOT NULL, `path` TEXT NOT NULL, `addedAt` INTEGER NOT NULL, `isDefault` INTEGER NOT NULL, `isBuiltin` INTEGER NOT NULL)")

            old.execSQL("INSERT INTO books (id,uri,fileName,title,format,fileSize,addedAt,progressPercent) VALUES (1,'content://a','a.epub','保留的书','epub',10,1,0.7)")
            old.version = 3
        }
        val db = Room.databaseBuilder(context, AppDatabase::class.java, name).addMigrations(AppDatabase.MIGRATION_3_4).build()
        try {
            val book = db.bookDao().find(1)!!
            assertEquals("保留的书", book.title)
            assertEquals(0.7f, book.progressPercent)
            assertNull(book.folderName)
            assertNull(book.originalUri)
            assertEquals(4, db.openHelper.writableDatabase.version)
        } finally { db.close() }
    }
}
