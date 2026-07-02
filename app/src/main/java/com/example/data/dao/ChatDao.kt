package com.example.data.dao

import androidx.room.*
import com.example.data.model.ChatEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface ChatDao {
    @Query("SELECT * FROM chats ORDER BY isPinned DESC, lastMessageTime DESC, importedAt DESC")
    fun getAllChatsFlow(): Flow<List<ChatEntity>>

    @Query("SELECT * FROM chats WHERE id = :chatId LIMIT 1")
    suspend fun getChatById(chatId: String): ChatEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertChat(chat: ChatEntity)

    @Update
    suspend fun updateChat(chat: ChatEntity)

    @Query("UPDATE chats SET name = :newName WHERE id = :chatId")
    suspend fun renameChat(chatId: String, newName: String)

    @Query("UPDATE chats SET isPinned = :pinned WHERE id = :chatId")
    suspend fun setChatPinned(chatId: String, pinned: Boolean)

    @Query("UPDATE chats SET isFavorite = :favorite WHERE id = :chatId")
    suspend fun setChatFavorite(chatId: String, favorite: Boolean)

    @Query("UPDATE chats SET lastReadPosition = :position WHERE id = :chatId")
    suspend fun setLastReadPosition(chatId: String, position: Int)

    @Query("DELETE FROM chats WHERE id = :chatId")
    suspend fun deleteChatById(chatId: String)

    @Query("DELETE FROM chats")
    suspend fun clearAllChats()
}
