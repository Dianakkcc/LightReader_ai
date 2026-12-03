package com.lightreader.core.data.db

import androidx.room.*
import kotlinx.coroutines.flow.Flow

/** 文件夹只组织书架条目，重命名和解散均不移动或删除原书文件。 */
@Dao
abstract class FolderDao {
    @Query("SELECT * FROM folders ORDER BY name COLLATE NOCASE")
    abstract fun observeAll(): Flow<List<FolderEntity>>
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insert(folder: FolderEntity): Long
    @Query("UPDATE books SET folderName = :newName WHERE folderName = :oldName")
    protected abstract suspend fun renameBooks(oldName: String, newName: String?)
    @Query("DELETE FROM folders WHERE name = :name")
    protected abstract suspend fun delete(name: String)
    @Transaction
    open suspend fun rename(oldName: String, newName: String): Boolean {
        if (newName.isBlank() || newName == oldName) return false
        if (insert(FolderEntity(newName)) == -1L) return false
        renameBooks(oldName, newName)
        delete(oldName)
        return true
    }
    @Transaction
    open suspend fun dissolve(name: String) {
        renameBooks(name, null)
        delete(name)
    }
}
