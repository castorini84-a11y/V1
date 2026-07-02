package com.example.data.model

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "messages",
    indices = [
        Index(value = ["chatId"]),
        Index(value = ["timestamp"])
    ]
)
data class MessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val chatId: String,
    val telegramMessageId: String?,
    val senderName: String,
    val timestamp: Long,
    val text: String,
    val mediaType: String?, // "image", "video", "voice", "file", "sticker"
    val mediaPath: String?, // Relative or absolute path in local storage
    val isOutgoing: Boolean,
    val replyToId: String? = null
)
