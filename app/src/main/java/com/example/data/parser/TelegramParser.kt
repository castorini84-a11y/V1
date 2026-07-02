package com.example.data.parser

import com.example.data.model.MessageEntity
import org.jsoup.Jsoup
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.*
import java.util.regex.Pattern

object TelegramParser {

    private val dateFormats = listOf(
        SimpleDateFormat("dd.MM.yyyy HH:mm:ss X", Locale.US),
        SimpleDateFormat("dd.MM.yyyy HH:mm:ss", Locale.US),
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US),
        SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale.US),
        SimpleDateFormat("dd.MM.yy HH:mm:ss", Locale.US)
    )

    // Parse date safely
    fun parseTelegramDate(dateStr: String): Long {
        val cleanStr = dateStr.trim()
        for (format in dateFormats) {
            try {
                val date = format.parse(cleanStr)
                if (date != null) return date.time
            } catch (e: Exception) {
                // Ignore and try next
            }
        }
        // Fallback matching dd.MM.yyyy HH:mm:ss
        try {
            val p = Pattern.compile("(\\d{2})\\.(\\d{2})\\.(\\d{4})\\s+(\\d{2}):(\\d{2}):(\\d{2})")
            val m = p.matcher(cleanStr)
            if (m.find()) {
                val cal = Calendar.getInstance()
                cal.set(Calendar.DAY_OF_MONTH, m.group(1).toInt())
                cal.set(Calendar.MONTH, m.group(2).toInt() - 1)
                cal.set(Calendar.YEAR, m.group(3).toInt())
                cal.set(Calendar.HOUR_OF_DAY, m.group(4).toInt())
                cal.set(Calendar.MINUTE, m.group(5).toInt())
                cal.set(Calendar.SECOND, m.group(6).toInt())
                return cal.timeInMillis
            }
        } catch (e: Exception) {
            // Ignore
        }
        return System.currentTimeMillis()
    }

    // Extract an attribute value (e.g. title="...")
    private fun extractAttribute(line: String, attr: String): String {
        val marker = "$attr=\""
        val startIdx = line.indexOf(marker)
        if (startIdx == -1) return ""
        val valueStart = startIdx + marker.length
        val endIdx = line.indexOf("\"", valueStart)
        if (endIdx == -1) return ""
        return line.substring(valueStart, endIdx)
    }

    // Extract text between tag start and tag end
    private fun extractTextBetweenTags(line: String, startTagMarker: String, endTag: String): String {
        val startIdx = line.indexOf(startTagMarker)
        if (startIdx == -1) return ""
        val tagCloseIdx = line.indexOf(">", startIdx)
        if (tagCloseIdx == -1) return ""
        val textStart = tagCloseIdx + 1
        val endIdx = line.indexOf(endTag, textStart)
        if (endIdx == -1) {
            // Return rest of the line if closing tag is not found on this line
            return line.substring(textStart)
        }
        return line.substring(textStart, endIdx)
    }

    // Strip HTML tags to get pure text content
    private fun stripHtmlTags(html: String): String {
        return html
            .replace(Regex("<br\\s*/?>"), "\n") // replace <br> with newlines
            .replace(Regex("<[^>]+>"), "")      // strip all other tags
            .replace("&quot;", "\"")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .trim()
    }

    // Parse the Chat Title from HTML header if available using Jsoup
    fun parseChatTitleFromHtml(inputStream: InputStream): String {
        try {
            val doc = org.jsoup.Jsoup.parse(inputStream, "UTF-8", "")
            val titleElement = doc.select(".page_header .text.bold, .page_header .title").firstOrNull()
            if (titleElement != null) {
                return titleElement.text().trim()
            }
            // Fallback to document title
            val title = doc.title()
            if (title.isNotEmpty()) return title
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return "Imported Chat"
    }

    // HIGH-PERFORMANCE DOM-BASED HTML PARSER WITH SUPPORT FOR ALL FEATURES
    suspend fun parseHtmlStream(
        inputStream: InputStream,
        chatId: String,
        mediaPathPrefix: String = "",
        onProgress: (Int) -> Unit,
        onBatchParsed: suspend (List<MessageEntity>) -> Unit
    ) {
        val doc = org.jsoup.Jsoup.parse(inputStream, "UTF-8", "")
        val messageElements = doc.select(".message")
        val batch = mutableListOf<MessageEntity>()
        var totalParsed = 0
        var lastKnownSender = "Telegram User"

        fun resolvePath(prefix: String, path: String): String {
            if (path.isEmpty() || path.startsWith("/") || path.startsWith("http:") || path.startsWith("https:") || path.startsWith("file:")) {
                return path
            }
            return prefix + path
        }

        for (element in messageElements) {
            val msgId = element.attr("id").ifEmpty { null }
            
            // Extract Sender
            val senderElement = element.select(".from_name").firstOrNull()
            val senderName = if (senderElement != null) {
                val cleanName = senderElement.text().trim()
                lastKnownSender = cleanName
                cleanName
            } else {
                lastKnownSender
            }

            // Extract Timestamp
            val dateElement = element.select(".date, .pull_right[title], .details[title]").firstOrNull { it.hasAttr("title") }
            val dateStr = dateElement?.attr("title") ?: ""
            val timestamp = if (dateStr.isNotEmpty()) parseTelegramDate(dateStr) else System.currentTimeMillis()

            // Is Outgoing
            val isOutgoing = element.hasClass("out") || element.className().split(" ").any { it == "out" }

            // Reply To Message ID
            val replyLink = element.select(".reply_to a").firstOrNull { it.hasAttr("href") }
            val href = replyLink?.attr("href") ?: ""
            val replyToId = if (href.startsWith("#message")) href.substringAfter("#") else null

            // Extract Media Attachment
            var mediaType: String? = null
            var mediaPath: String? = null

            val photoEl = element.select(".media_photo, .photo, [class*=photo]").firstOrNull()
            val videoEl = element.select(".media_video, .video, [class*=video]").firstOrNull()
            val voiceEl = element.select(".media_voice, .voice, [class*=voice]").firstOrNull()
            val stickerEl = element.select(".media_sticker, .sticker, [class*=sticker]").firstOrNull()
            val fileEl = element.select(".media_file, .file, [class*=file]").firstOrNull()

            if (photoEl != null) {
                mediaType = "image"
                val path = photoEl.select("a").attr("href").ifEmpty { photoEl.select("img").attr("src") }
                if (path.isNotEmpty()) mediaPath = resolvePath(mediaPathPrefix, path)
            } else if (videoEl != null) {
                mediaType = "video"
                val path = videoEl.select("a").attr("href").ifEmpty { videoEl.select("video").attr("src") }.ifEmpty { videoEl.select("source").attr("src") }
                if (path.isNotEmpty()) mediaPath = resolvePath(mediaPathPrefix, path)
            } else if (voiceEl != null) {
                mediaType = "voice"
                val path = voiceEl.select("a").attr("href").ifEmpty { voiceEl.select("audio").attr("src") }.ifEmpty { voiceEl.select("source").attr("src") }
                if (path.isNotEmpty()) mediaPath = resolvePath(mediaPathPrefix, path)
            } else if (stickerEl != null) {
                mediaType = "sticker"
                val path = stickerEl.select("img").attr("src").ifEmpty { stickerEl.select("a").attr("href") }
                if (path.isNotEmpty()) mediaPath = resolvePath(mediaPathPrefix, path)
            } else if (fileEl != null) {
                mediaType = "file"
                val path = fileEl.select("a").attr("href")
                if (path.isNotEmpty()) mediaPath = resolvePath(mediaPathPrefix, path)
            } else {
                // Fallback: search for links/images with known extensions or paths
                val allLinks = element.select("a[href], img[src], video[src], audio[src]")
                for (link in allLinks) {
                    val path = if (link.hasAttr("href")) link.attr("href") else link.attr("src")
                    if (path.isNotEmpty()) {
                        val lowerPath = path.lowercase()
                        if (lowerPath.contains("images/") || lowerPath.contains("photos/") || lowerPath.endsWith(".jpg") || lowerPath.endsWith(".png") || lowerPath.endsWith(".webp") || lowerPath.endsWith(".gif")) {
                            mediaType = "image"
                            mediaPath = resolvePath(mediaPathPrefix, path)
                            break
                        } else if (lowerPath.contains("video_files/") || lowerPath.contains("videos/") || lowerPath.endsWith(".mp4") || lowerPath.endsWith(".m4v")) {
                            mediaType = "video"
                            mediaPath = resolvePath(mediaPathPrefix, path)
                            break
                        } else if (lowerPath.contains("voice_messages/") || lowerPath.contains("audio/") || lowerPath.endsWith(".ogg") || lowerPath.endsWith(".mp3") || lowerPath.endsWith(".opus") || lowerPath.endsWith(".m4a")) {
                            mediaType = "voice"
                            mediaPath = resolvePath(mediaPathPrefix, path)
                            break
                        } else if (lowerPath.contains("stickers/") || lowerPath.endsWith(".tgs") || lowerPath.endsWith(".webm")) {
                            mediaType = "sticker"
                            mediaPath = resolvePath(mediaPathPrefix, path)
                            break
                        } else if (lowerPath.contains("files/")) {
                            mediaType = "file"
                            mediaPath = resolvePath(mediaPathPrefix, path)
                            break
                        }
                    }
                }
            }

            // Extract Text handling formatting, emojis, spoilers, etc.
            val textElement = element.select(".text").firstOrNull()
            val text = if (textElement != null) {
                val textClone = textElement.clone()
                textClone.select("br").before("\n")
                textClone.text().trim()
            } else {
                ""
            }

            // Create MessageEntity
            val msg = MessageEntity(
                chatId = chatId,
                telegramMessageId = msgId,
                senderName = senderName,
                timestamp = timestamp,
                text = text,
                mediaType = mediaType,
                mediaPath = mediaPath,
                isOutgoing = isOutgoing,
                replyToId = replyToId
            )
            batch.add(msg)
            totalParsed++

            if (batch.size >= 300) {
                onBatchParsed(batch.toList())
                batch.clear()
                onProgress(totalParsed)
            }
        }

        if (batch.isNotEmpty()) {
            onBatchParsed(batch)
            onProgress(totalParsed)
        }
    }

    // STREAMING TXT PARSER FOR TELEGRAM TEXT CHAT LOGS
    suspend fun parseTxtStream(
        inputStream: InputStream,
        chatId: String,
        onProgress: (Int) -> Unit,
        onBatchParsed: suspend (List<MessageEntity>) -> Unit
    ) {
        val reader = inputStream.bufferedReader()
        val batch = mutableListOf<MessageEntity>()
        var totalParsed = 0

        var currentSender = ""
        var lastKnownSender = "Telegram User"
        var currentTimestamp = System.currentTimeMillis()
        val currentTextBuilder = StringBuilder()
        var hasMessage = false

        // Matches: [02.07.26 09:00:00] Sender Name: Text
        // Or: [02.07.2026 09:00:00] Sender Name: Text
        val inlinePattern = Pattern.compile("^\\[(\\d{2}\\.\\d{2}\\.\\d{2,4})\\s+(\\d{2}:\\d{2}:\\d{2})\\]\\s+([^:]+):\\s*(.*)$")
        
        // Matches: Sender Name, [02.07.26 09:00:00]
        val headerPattern = Pattern.compile("^(.+?),\\s*\\[(\\d{2}\\.\\d{2}\\.\\d{2,4})\\s+(\\d{2}:\\d{2}:\\d{2})\\]$")

        val sdf = SimpleDateFormat("dd.MM.yy HH:mm:ss", Locale.US)
        val sdfFull = SimpleDateFormat("dd.MM.yyyy HH:mm:ss", Locale.US)

        fun parseDateTime(datePart: String, timePart: String): Long {
            val dateStr = "$datePart $timePart"
            return try {
                if (datePart.length > 8) sdfFull.parse(dateStr)?.time ?: System.currentTimeMillis()
                else sdf.parse(dateStr)?.time ?: System.currentTimeMillis()
            } catch (e: Exception) {
                System.currentTimeMillis()
            }
        }

        var line = reader.readLine()
        while (line != null) {
            val trimmed = line.trim()
            val mInline = inlinePattern.matcher(line)
            val mHeader = headerPattern.matcher(line)

            if (mInline.find()) {
                // Save previous message
                if (hasMessage) {
                    batch.add(
                        MessageEntity(
                            chatId = chatId,
                            telegramMessageId = null,
                            senderName = if (currentSender.isEmpty()) lastKnownSender else currentSender,
                            timestamp = currentTimestamp,
                            text = currentTextBuilder.toString().trim(),
                            mediaType = null,
                            mediaPath = null,
                            isOutgoing = false
                        )
                    )
                    totalParsed++
                    if (batch.size >= 300) {
                        onBatchParsed(batch.toList())
                        batch.clear()
                        onProgress(totalParsed)
                    }
                }

                currentTimestamp = parseDateTime(mInline.group(1), mInline.group(2))
                val sender = mInline.group(3).trim()
                currentSender = sender
                lastKnownSender = sender
                currentTextBuilder.clear()
                currentTextBuilder.append(mInline.group(4))
                hasMessage = true

            } else if (mHeader.find()) {
                // Save previous message
                if (hasMessage) {
                    batch.add(
                        MessageEntity(
                            chatId = chatId,
                            telegramMessageId = null,
                            senderName = if (currentSender.isEmpty()) lastKnownSender else currentSender,
                            timestamp = currentTimestamp,
                            text = currentTextBuilder.toString().trim(),
                            mediaType = null,
                            mediaPath = null,
                            isOutgoing = false
                        )
                    )
                    totalParsed++
                    if (batch.size >= 300) {
                        onBatchParsed(batch.toList())
                        batch.clear()
                        onProgress(totalParsed)
                    }
                }

                val sender = mHeader.group(1).trim()
                currentSender = sender
                lastKnownSender = sender
                currentTimestamp = parseDateTime(mHeader.group(2), mHeader.group(3))
                currentTextBuilder.clear()
                hasMessage = true

            } else {
                if (hasMessage) {
                    if (currentTextBuilder.isNotEmpty()) currentTextBuilder.append("\n")
                    currentTextBuilder.append(line)
                }
            }
            line = reader.readLine()
        }

        if (hasMessage) {
            batch.add(
                MessageEntity(
                    chatId = chatId,
                    telegramMessageId = null,
                    senderName = if (currentSender.isEmpty()) lastKnownSender else currentSender,
                    timestamp = currentTimestamp,
                    text = currentTextBuilder.toString().trim(),
                    mediaType = null,
                    mediaPath = null,
                    isOutgoing = false
                )
            )
            totalParsed++
        }

        if (batch.isNotEmpty()) {
            onBatchParsed(batch)
            onProgress(totalParsed)
        }
    }
}
