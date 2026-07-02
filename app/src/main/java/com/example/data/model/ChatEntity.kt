package com.example.data.model

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "chats")
data class ChatEntity(
    @PrimaryKey val id: String, // relative directory name or source filename
    val name: String,
    val type: String, // "personal", "group", "channel", "unknown"
    val importedAt: Long = System.currentTimeMillis(),
    val lastMessageText: String = "",
    val lastMessageTime: Long = 0,
    val messageCount: Int = 0,
    val isPinned: Boolean = false,
    val isFavorite: Boolean = false,
    val archiveSize: Long = 0,
    val lastReadPosition: Int = 0
)
