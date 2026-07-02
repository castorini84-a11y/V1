package com.example.data.repository

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import com.example.data.database.AppDatabase
import com.example.data.model.ChatEntity
import com.example.data.model.MessageEntity
import com.example.data.parser.TelegramParser
import org.jsoup.Jsoup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveInputStream
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream

sealed class ImportState {
    object Idle : ImportState()
    data class Downloading(val progress: Float) : ImportState()
    data class Extracting(val progress: Float) : ImportState()
    data class Parsing(val chatName: String, val parsedCount: Int, val progress: Float) : ImportState()
    data class Success(val chatName: String) : ImportState()
    data class Error(val message: String) : ImportState()
    data class PasswordRequired(val uri: Uri, val is7z: Boolean) : ImportState()
}

class ArchivePasswordRequiredException(val is7z: Boolean) : Exception("Password required for archive")

class ChatRepository(private val context: Context) {

    private val db = AppDatabase.getDatabase(context)
    private val chatDao = db.chatDao()
    private val messageDao = db.messageDao()

    private val _importState = MutableStateFlow<ImportState>(ImportState.Idle)
    val importState: StateFlow<ImportState> = _importState

    val allChats: Flow<List<ChatEntity>> = chatDao.getAllChatsFlow()

    fun getMessagesForChat(chatId: String): Flow<List<MessageEntity>> =
        messageDao.getMessagesForChatFlow(chatId)

    fun getMediaForChat(chatId: String): Flow<List<MessageEntity>> =
        messageDao.getMediaForChatFlow(chatId)

    suspend fun getChatById(chatId: String): ChatEntity? = withContext(Dispatchers.IO) {
        chatDao.getChatById(chatId)
    }

    suspend fun searchMessages(chatId: String, query: String): List<MessageEntity> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()
        messageDao.searchMessagesInChat(chatId, "%$query%")
    }

    suspend fun deleteChat(chatId: String) = withContext(Dispatchers.IO) {
        chatDao.deleteChatById(chatId)
        messageDao.deleteMessagesByChatId(chatId)
    }

    suspend fun clearAll() = withContext(Dispatchers.IO) {
        chatDao.clearAllChats()
    }

    // PREMIUM DATABASE ACTIONS
    suspend fun renameChat(chatId: String, newName: String) = withContext(Dispatchers.IO) {
        chatDao.renameChat(chatId, newName)
    }

    suspend fun setChatPinned(chatId: String, pinned: Boolean) = withContext(Dispatchers.IO) {
        chatDao.setChatPinned(chatId, pinned)
    }

    suspend fun setChatFavorite(chatId: String, favorite: Boolean) = withContext(Dispatchers.IO) {
        chatDao.setChatFavorite(chatId, favorite)
    }

    suspend fun setLastReadPosition(chatId: String, position: Int) = withContext(Dispatchers.IO) {
        chatDao.setLastReadPosition(chatId, position)
    }

    // HELPER: Get name of file from Uri
    private fun getFileName(uri: Uri): String {
        var name = ""
        try {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIndex != -1) {
                        name = cursor.getString(nameIndex)
                    }
                }
            }
        } catch (e: Exception) {
            Log.e("ChatRepository", "Error getting file name", e)
        }
        if (name.isEmpty()) {
            name = uri.lastPathSegment ?: "unknown_file"
        }
        return name
    }

    // DOWNLOAD FROM GOOGLE DRIVE / HTTP / HTTPS
    private fun getGoogleDriveDirectDownloadUrl(url: String): String {
        return when {
            url.contains("drive.google.com/file/d/") -> {
                val id = url.substringAfter("drive.google.com/file/d/").substringBefore("/")
                "https://docs.google.com/uc?export=download&id=$id"
            }
            url.contains("drive.google.com/open?id=") -> {
                val id = url.substringAfter("drive.google.com/open?id=").substringBefore("&")
                "https://docs.google.com/uc?export=download&id=$id"
            }
            else -> url
        }
    }

    suspend fun importChatFromUrl(url: String, password: String? = null) = withContext(Dispatchers.IO) {
        try {
            _importState.value = ImportState.Downloading(0f)
            val tempDir = File(context.cacheDir, "downloads").apply { mkdirs() }
            val tempFile = File(tempDir, "downloaded_chat_${System.currentTimeMillis()}.zip")

            val cleanUrl = getGoogleDriveDirectDownloadUrl(url)
            val client = OkHttpClient.Builder()
                .followRedirects(true)
                .followSslRedirects(true)
                .build()

            val request = Request.Builder()
                .url(cleanUrl)
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/91.0.4472.124 Safari/537.36")
                .build()

            val response = client.newCall(request).execute()
            if (!response.isSuccessful) {
                _importState.value = ImportState.Error("Download failed: HTTP code ${response.code}")
                return@withContext
            }

            val body = response.body
            if (body == null) {
                _importState.value = ImportState.Error("Download failed: empty response body")
                return@withContext
            }

            val totalBytes = body.contentLength()
            var bytesRead = 0L
            val buffer = ByteArray(16384)

            body.byteStream().use { input ->
                FileOutputStream(tempFile).use { output ->
                    var len: Int
                    while (input.read(buffer).also { len = it } != -1) {
                        output.write(buffer, 0, len)
                        bytesRead += len
                        if (totalBytes > 0) {
                            _importState.value = ImportState.Downloading(bytesRead.toFloat() / totalBytes)
                        }
                    }
                }
            }

            // After successful download, import the file
            importChatFile(Uri.fromFile(tempFile), password)

        } catch (e: Exception) {
            Log.e("ChatRepository", "URL import failed", e)
            _importState.value = ImportState.Error("Failed to download or import archive: ${e.localizedMessage}")
        }
    }

    // CORE IMPORT FUNCTION
    suspend fun importChatFile(uri: Uri, password: String? = null) = withContext(Dispatchers.IO) {
        val fileName = getFileName(uri)
        val lowerName = fileName.lowercase()

        try {
            _importState.value = ImportState.Extracting(0f)

            val importId = "chats/chat_${System.currentTimeMillis()}"
            val destDir = File(context.filesDir, importId).apply { parentFile?.mkdirs(); mkdirs() }

            var archiveSizeValue: Long = 0
            try {
                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                    archiveSizeValue = afd.length
                }
            } catch (e: Exception) {
                // Ignore
            }

            if (lowerName.endsWith(".zip") || lowerName.endsWith(".zip64")) {
                // EXTRACT ZIP (Streaming with standard ZipFile)
                extractZip(uri, destDir, password)

                // PARSE EXPORT
                processExtractedDir(destDir, importId, archiveSizeValue)

            } else if (lowerName.endsWith(".7z")) {
                // EXTRACT 7z (Requires seekable file copy first to be safe and robust)
                val tempFile = File(context.cacheDir, "temp_import.7z")
                copyUriToFile(uri, tempFile)
                try {
                    extract7z(tempFile, destDir, password)
                } finally {
                    tempFile.delete()
                }

                // PARSE EXPORT
                processExtractedDir(destDir, importId, archiveSizeValue)

            } else if (lowerName.endsWith(".html") || lowerName.endsWith(".htm")) {
                // STANDALONE HTML FILE
                val destFile = File(destDir, "messages.html")
                copyUriToFile(uri, destFile)

                _importState.value = ImportState.Parsing(fileName, 0, 0f)

                val chatTitle = destFile.inputStream().use { TelegramParser.parseChatTitleFromHtml(it) }
                val chatEntity = ChatEntity(
                    id = importId,
                    name = chatTitle,
                    type = if (chatTitle.contains("Group") || chatTitle.contains("Чат") || chatTitle.contains("Group Chat")) "group" else "personal",
                    archiveSize = archiveSizeValue
                )
                chatDao.insertChat(chatEntity)

                destFile.inputStream().use { stream ->
                    TelegramParser.parseHtmlStream(
                        inputStream = stream,
                        chatId = importId,
                        onProgress = { count ->
                            _importState.value = ImportState.Parsing(chatTitle, count, 0.5f)
                        },
                        onBatchParsed = { batch ->
                            messageDao.insertMessages(batch)
                        }
                    )
                }

                updateChatStats(importId, chatTitle, chatEntity.type, archiveSizeValue)
                _importState.value = ImportState.Success(chatTitle)

            } else if (lowerName.endsWith(".txt")) {
                // STANDALONE TXT FILE
                val destFile = File(destDir, "messages.txt")
                copyUriToFile(uri, destFile)

                val chatTitle = fileName.substringBeforeLast(".").replace("_", " ")

                _importState.value = ImportState.Parsing(chatTitle, 0, 0f)

                val chatEntity = ChatEntity(
                    id = importId,
                    name = chatTitle,
                    type = "personal",
                    archiveSize = archiveSizeValue
                )
                chatDao.insertChat(chatEntity)

                destFile.inputStream().use { stream ->
                    TelegramParser.parseTxtStream(
                        inputStream = stream,
                        chatId = importId,
                        onProgress = { count ->
                            _importState.value = ImportState.Parsing(chatTitle, count, 0.5f)
                        },
                        onBatchParsed = { batch ->
                            messageDao.insertMessages(batch)
                        }
                    )
                }

                updateChatStats(importId, chatTitle, "personal", archiveSizeValue)
                _importState.value = ImportState.Success(chatTitle)

            } else {
                _importState.value = ImportState.Error("Unsupported format. Select a .ZIP, .7Z, .HTML export, or .TXT chat log.")
            }

        } catch (e: ArchivePasswordRequiredException) {
            Log.i("ChatRepository", "Password required for archive", e)
            _importState.value = ImportState.PasswordRequired(uri, e.is7z)
        } catch (e: Exception) {
            Log.e("ChatRepository", "Import failed", e)
            _importState.value = ImportState.Error("Import failed: ${e.localizedMessage ?: "Unknown Error"}")
        }
    }

    private suspend fun processExtractedDir(destDir: File, importId: String, archiveSize: Long) {
        // 1. SEARCH FOR EXPORT FILES
        val htmlFiles = mutableListOf<File>()
        val txtFiles = mutableListOf<File>()
        findFilesRecursively(destDir, htmlFiles, txtFiles)

        if (htmlFiles.isNotEmpty()) {
            // Log full Telegram Export details (detected CSS, JS, and media folders)
            logTelegramExportDetails(destDir, htmlFiles)

            // Sort HTML files naturally (messages.html, messages2.html, messages3.html...)
            htmlFiles.sortWith { f1, f2 ->
                val name1 = f1.nameWithoutExtension.lowercase()
                val name2 = f2.nameWithoutExtension.lowercase()
                
                val num1 = name1.replace(Regex("[^0-9]"), "").toIntOrNull()
                val num2 = name2.replace(Regex("[^0-9]"), "").toIntOrNull()
                
                if (num1 != null && num2 != null) {
                    num1.compareTo(num2)
                } else if (num1 != null) {
                    1 // f2 has no number, so f2 comes first
                } else if (num2 != null) {
                    -1 // f1 has no number, so f1 comes first
                } else {
                    name1.compareTo(name2)
                }
            }

            var mergedChatTitle = ""
            val relativePath = importId

            // Parse the first HTML to set chat info and create ChatEntity
            val firstHtml = htmlFiles.first()
            mergedChatTitle = firstHtml.inputStream().use { TelegramParser.parseChatTitleFromHtml(it) }

            val chatEntity = ChatEntity(
                id = relativePath,
                name = mergedChatTitle,
                type = if (mergedChatTitle.contains("Group") || mergedChatTitle.contains("Чат") || mergedChatTitle.contains("Group Chat")) "group" else "personal",
                archiveSize = archiveSize
            )
            chatDao.insertChat(chatEntity)

            var totalParsed = 0

            // Streaming parse each of the HTML splits and merge them in chronological/natural sequence
            for ((index, htmlFile) in htmlFiles.withIndex()) {
                val stepProgress = (index.toFloat() / htmlFiles.size) * 0.5f + 0.5f
                _importState.value = ImportState.Parsing(mergedChatTitle, totalParsed, stepProgress)

                // Compute relative media path prefix based on HTML location within destDir
                val relativeParent = htmlFile.parentFile?.relativeTo(destDir)?.path ?: ""
                val mediaPathPrefix = if (relativeParent.isEmpty()) "" else "$relativeParent/"

                try {
                    htmlFile.inputStream().use { stream ->
                        TelegramParser.parseHtmlStream(
                            inputStream = stream,
                            chatId = relativePath,
                            mediaPathPrefix = mediaPathPrefix,
                            onProgress = { count ->
                                val stepCount = totalParsed + count
                                _importState.value = ImportState.Parsing(mergedChatTitle, stepCount, stepProgress)
                            },
                            onBatchParsed = { batch ->
                                messageDao.insertMessages(batch)
                            }
                        )
                    }
                    totalParsed = messageDao.getMessageCount(relativePath)
                } catch (e: Exception) {
                    Log.e("ChatRepository", "Skipping damaged HTML file: ${htmlFile.name}", e)
                }
            }

            updateChatStats(relativePath, mergedChatTitle, chatEntity.type, archiveSize)
            _importState.value = ImportState.Success(mergedChatTitle)

        } else if (txtFiles.isNotEmpty()) {
            // Process TXT logs
            var firstChatName = ""
            val relativePath = importId

            val firstTxt = txtFiles.first()
            firstChatName = firstTxt.nameWithoutExtension.replace("_", " ").capitalize()

            val chatEntity = ChatEntity(
                id = relativePath,
                name = firstChatName,
                type = "personal",
                archiveSize = archiveSize
            )
            chatDao.insertChat(chatEntity)

            var totalParsed = 0
            for ((index, txtFile) in txtFiles.withIndex()) {
                val stepProgress = (index.toFloat() / txtFiles.size) * 0.5f + 0.5f
                _importState.value = ImportState.Parsing(firstChatName, totalParsed, stepProgress)

                try {
                    txtFile.inputStream().use { stream ->
                        TelegramParser.parseTxtStream(
                            inputStream = stream,
                            chatId = relativePath,
                            onProgress = { count ->
                                val stepCount = totalParsed + count
                                _importState.value = ImportState.Parsing(firstChatName, stepCount, stepProgress)
                            },
                            onBatchParsed = { batch ->
                                messageDao.insertMessages(batch)
                            }
                        )
                    }
                    totalParsed = messageDao.getMessageCount(relativePath)
                } catch (e: Exception) {
                    Log.e("ChatRepository", "Skipping damaged TXT file: ${txtFile.name}", e)
                }
            }

            updateChatStats(relativePath, firstChatName, "personal", archiveSize)
            _importState.value = ImportState.Success(firstChatName)

        } else {
            // Build a highly detailed rejection report for debug logging if no export is found
            val allHtmlFiles = mutableListOf<File>()
            fun collectAllHtml(dir: File) {
                dir.listFiles()?.forEach { file ->
                    if (file.isDirectory) {
                        collectAllHtml(file)
                    } else if (file.name.endsWith(".html", ignoreCase = true) || file.name.endsWith(".htm", ignoreCase = true)) {
                        allHtmlFiles.add(file)
                    }
                }
            }
            collectAllHtml(destDir)
            
            val rejectReport = StringBuilder()
            rejectReport.append("=== REJECTION REPORT (No valid Telegram exports found) ===\n")
            rejectReport.append("Archive Size: $archiveSize bytes\n")
            if (allHtmlFiles.isEmpty()) {
                rejectReport.append("No HTML/HTM files were discovered in the extracted directory structure.\n")
            } else {
                rejectReport.append("Discovered ${allHtmlFiles.size} HTML/HTM file(s) but all were rejected:\n")
                allHtmlFiles.forEach { file ->
                    rejectReport.append("- File Name: ${file.name}\n")
                    rejectReport.append("  Absolute Path: ${file.absolutePath}\n")
                    try {
                        val doc = Jsoup.parse(file, "UTF-8")
                        val hasHistory = doc.select(".history").isNotEmpty()
                        val hasMessage = doc.select(".message").isNotEmpty()
                        val hasBody = doc.select(".body").isNotEmpty()
                        val hasPullRight = doc.select(".pull_right").isNotEmpty()
                        val hasFromName = doc.select(".from_name").isNotEmpty()
                        val hasText = doc.select(".text").isNotEmpty()
                        val hasMessageId = doc.select("[id^=message]").isNotEmpty()
                        val hasPageHeader = doc.select(".page_header").isNotEmpty()
                        val score = listOf(
                            hasHistory, hasMessage, hasBody, hasPullRight, 
                            hasFromName, hasText, hasMessageId, hasPageHeader
                        ).count { it }
                        rejectReport.append("  Validation Score: $score/8\n")
                        rejectReport.append("  Structure details: history=$hasHistory, message=$hasMessage, body=$hasBody, pull_right=$hasPullRight, from_name=$hasFromName, text=$hasText, messageId=$hasMessageId, page_header=$hasPageHeader\n")
                    } catch (e: Exception) {
                        rejectReport.append("  Failed to parse file: ${e.localizedMessage}\n")
                    }
                }
            }
            rejectReport.append("=========================================================")
            Log.e("ChatRepository", rejectReport.toString())

            _importState.value = ImportState.Error("No Telegram exports (HTML files or TXT chat logs) found inside the archive.")
        }
    }

    // Reset state back to Idle
    fun resetImportState() {
        _importState.value = ImportState.Idle
    }

    // UPDATE STATS (Message Count, last message info, and optional media counting)
    private suspend fun updateChatStats(chatId: String, chatTitle: String, chatType: String, archiveSize: Long) {
        val count = messageDao.getMessageCount(chatId)
        val lastMsg = messageDao.getLastMessage(chatId)
        val existingChat = chatDao.getChatById(chatId)
        
        val chat = ChatEntity(
            id = chatId,
            name = chatTitle,
            type = chatType,
            messageCount = count,
            lastMessageText = lastMsg?.text ?: "",
            lastMessageTime = lastMsg?.timestamp ?: 0,
            archiveSize = archiveSize,
            isPinned = existingChat?.isPinned ?: false,
            isFavorite = existingChat?.isFavorite ?: false,
            lastReadPosition = existingChat?.lastReadPosition ?: 0
        )
        chatDao.insertChat(chat)
    }

    // EXTRACT ZIP (Redesigned Modern Multi-Backend Extraction System supporting Zip, Zip64, Encrypted, and advanced compression methods)
    private suspend fun extractZip(zipUri: Uri, destDir: File, password: String? = null) = withContext(Dispatchers.IO) {
        val tempZipFile = File(context.cacheDir, "temp_import_${System.currentTimeMillis()}.zip")
        try {
            _importState.value = ImportState.Extracting(0f)
            
            // 1. Copy URI to a temporary seekable file with progress updates (scaled 0% to 20%)
            copyUriToFileWithProgress(zipUri, tempZipFile) { progress ->
                _importState.value = ImportState.Extracting(progress * 0.2f)
            }

            // 2. Multi-Backend Extraction Strategy (scaled 20% to 100%)
            var extractedSuccessfully = false
            var lastError: Exception? = null

            // Try Backend 1: Apache Commons Compress (Excellent for LZMA [Method 14], Deflate64, BZIP2, PPMd)
            if (!extractedSuccessfully) {
                try {
                    Log.d("ChatRepository", "Attempting extraction with Apache Commons Compress ZipFile")
                    extractZipWithCommonsCompress(tempZipFile, destDir, password)
                    extractedSuccessfully = true
                    Log.d("ChatRepository", "Extraction succeeded with Apache Commons Compress ZipFile")
                } catch (e: org.apache.commons.compress.PasswordRequiredException) {
                    throw ArchivePasswordRequiredException(is7z = false)
                } catch (e: Exception) {
                    val msg = e.localizedMessage ?: ""
                    if (msg.contains("password", ignoreCase = true) || msg.contains("encrypt", ignoreCase = true)) {
                        throw ArchivePasswordRequiredException(is7z = false)
                    }
                    Log.w("ChatRepository", "Apache Commons Compress ZipFile extraction failed, trying Zip4j...", e)
                    lastError = e
                }
            }

            // Try Backend 2: Zip4j (Excellent for Standard/AES Encrypted, ZIP64, Unicode, Split archives)
            if (!extractedSuccessfully) {
                try {
                    Log.d("ChatRepository", "Attempting extraction with Zip4j")
                    extractZipWithZip4j(tempZipFile, destDir, password)
                    extractedSuccessfully = true
                    Log.d("ChatRepository", "Extraction succeeded with Zip4j")
                } catch (e: Exception) {
                    val msg = e.localizedMessage ?: ""
                    if (msg.contains("password", ignoreCase = true) || msg.contains("encrypt", ignoreCase = true) || e is net.lingala.zip4j.exception.ZipException && msg.contains("wrong password", ignoreCase = true)) {
                        throw ArchivePasswordRequiredException(is7z = false)
                    }
                    Log.w("ChatRepository", "Zip4j extraction failed, trying standard Java ZipFile...", e)
                    lastError = e
                }
            }

            // Try Backend 3: Standard Java ZipFile (Fallback)
            if (!extractedSuccessfully) {
                try {
                    Log.d("ChatRepository", "Attempting extraction with java.util.zip.ZipFile")
                    extractZipWithStandardJava(tempZipFile, destDir)
                    extractedSuccessfully = true
                    Log.d("ChatRepository", "Extraction succeeded with java.util.zip.ZipFile")
                } catch (e: Exception) {
                    Log.e("ChatRepository", "All ZIP extraction backends failed.", e)
                    lastError = e
                }
            }

            if (!extractedSuccessfully) {
                throw lastError ?: Exception("Unable to extract ZIP archive using any of the available extraction engines.")
            }

        } finally {
            if (tempZipFile.exists()) {
                tempZipFile.delete()
            }
        }
    }

    private fun extractZipWithCommonsCompress(zipFileObj: File, destDir: File, password: String?) {
        org.apache.commons.compress.archivers.zip.ZipFile(zipFileObj, "UTF-8").use { zipFile ->
            val entryList = mutableListOf<ZipArchiveEntry>()
            val enumeration = zipFile.entries
            while (enumeration.hasMoreElements()) {
                entryList.add(enumeration.nextElement())
            }
            
            val totalEntries = entryList.size
            var extractedCount = 0
            val buffer = ByteArray(65536)

            for (entry in entryList) {
                val targetFile = File(destDir, entry.name)
                Log.d("ChatRepository", "Extracted ZIP (Commons Compress): ${entry.name}")
                
                // Path Traversal Protection
                val canonicalPath = targetFile.canonicalPath
                if (!canonicalPath.startsWith(destDir.canonicalPath)) {
                    throw SecurityException("Malicious path escape detected: ${entry.name}")
                }

                if (entry.isDirectory) {
                    targetFile.mkdirs()
                } else {
                    targetFile.parentFile?.mkdirs()
                    try {
                        zipFile.getInputStream(entry).use { inStream ->
                            BufferedOutputStream(FileOutputStream(targetFile)).use { outStream ->
                                var len: Int
                                while (inStream.read(buffer).also { len = it } != -1) {
                                    outStream.write(buffer, 0, len)
                                }
                            }
                        }
                    } catch (e: Exception) {
                        Log.e("ChatRepository", "Skipping corrupted entry in Commons Compress ZipFile: ${entry.name}", e)
                        val msg = e.localizedMessage ?: ""
                        if (msg.contains("password", ignoreCase = true) || msg.contains("encrypt", ignoreCase = true)) {
                            throw e
                        }
                    }
                }

                extractedCount++
                val progress = 0.2f + (extractedCount.toFloat() / totalEntries) * 0.8f
                _importState.value = ImportState.Extracting(progress.coerceIn(0f, 1f))
            }
        }
    }

    private fun extractZipWithZip4j(zipFileObj: File, destDir: File, password: String?) {
        val zipFile = net.lingala.zip4j.ZipFile(zipFileObj)
        if (zipFile.isEncrypted) {
            if (password.isNullOrEmpty()) {
                throw ArchivePasswordRequiredException(is7z = false)
            }
            zipFile.setPassword(password.toCharArray())
        }

        val fileHeaders = zipFile.fileHeaders
        val totalFiles = fileHeaders.size
        var extractedCount = 0

        for (header in fileHeaders) {
            val targetFile = File(destDir, header.fileName)
            Log.d("ChatRepository", "Extracted ZIP (Zip4j): ${header.fileName}")
            
            // Path Traversal Protection
            val canonicalPath = targetFile.canonicalPath
            if (!canonicalPath.startsWith(destDir.canonicalPath)) {
                throw SecurityException("Malicious path escape detected: ${header.fileName}")
            }

            if (header.isDirectory) {
                targetFile.mkdirs()
            } else {
                targetFile.parentFile?.mkdirs()
                try {
                    zipFile.extractFile(header, destDir.absolutePath)
                } catch (e: Exception) {
                    Log.e("ChatRepository", "Skipping corrupted file in Zip4j: ${header.fileName}", e)
                    val msg = e.localizedMessage ?: ""
                    if (msg.contains("password", ignoreCase = true) || msg.contains("wrong password", ignoreCase = true)) {
                        throw e
                    }
                }
            }

            extractedCount++
            val progress = 0.2f + (extractedCount.toFloat() / totalFiles) * 0.8f
            _importState.value = ImportState.Extracting(progress.coerceIn(0f, 1f))
        }
    }

    private fun extractZipWithStandardJava(zipFileObj: File, destDir: File) {
        java.util.zip.ZipFile(zipFileObj).use { zipFile ->
            val entries = zipFile.entries()
            val entryList = mutableListOf<java.util.zip.ZipEntry>()
            while (entries.hasMoreElements()) {
                entryList.add(entries.nextElement())
            }
            
            val totalEntries = entryList.size
            var extractedCount = 0
            val buffer = ByteArray(65536)

            for (entry in entryList) {
                val targetFile = File(destDir, entry.name)
                Log.d("ChatRepository", "Extracted ZIP (Standard Java): ${entry.name}")
                
                // Path Traversal Protection
                val canonicalPath = targetFile.canonicalPath
                if (!canonicalPath.startsWith(destDir.canonicalPath)) {
                    throw SecurityException("Malicious path escape detected: ${entry.name}")
                }

                if (entry.isDirectory) {
                    targetFile.mkdirs()
                } else {
                    targetFile.parentFile?.mkdirs()
                    try {
                        zipFile.getInputStream(entry).use { inStream ->
                            BufferedOutputStream(FileOutputStream(targetFile)).use { outStream ->
                                var len: Int
                                while (inStream.read(buffer).also { len = it } != -1) {
                                    outStream.write(buffer, 0, len)
                                }
                            }
                        }
                    } catch (e: Exception) {
                        Log.e("ChatRepository", "Skipping corrupted entry in Java ZipFile: ${entry.name}", e)
                    }
                }

                extractedCount++
                val progress = 0.2f + (extractedCount.toFloat() / totalEntries) * 0.8f
                _importState.value = ImportState.Extracting(progress.coerceIn(0f, 1f))
            }
        }
    }

    // EXTRACT 7Z (Apache Commons Compress 7Z Seekable File engine with password & progress updates)
    private suspend fun extract7z(sevenZFileObj: File, destDir: File, password: String? = null) = withContext(Dispatchers.IO) {
        val passwordBytes = password?.toByteArray(Charsets.UTF_8)
        
        val builder = SevenZFile.Builder().setFile(sevenZFileObj)
        if (passwordBytes != null) {
            builder.setPassword(passwordBytes)
        }
        
        try {
            builder.get().use { archive ->
                val totalSize = sevenZFileObj.length()
                var bytesExtracted: Long = 0
                val buffer = ByteArray(65536)

                var entry = archive.nextEntry
                while (entry != null) {
                    val targetFile = File(destDir, entry.name)
                    Log.d("ChatRepository", "Extracted 7Z: ${entry.name}")
                    val canonicalPath = targetFile.canonicalPath
                    if (!canonicalPath.startsWith(destDir.canonicalPath)) {
                        throw SecurityException("Malicious path escape detected: ${entry.name}")
                    }

                    if (entry.isDirectory) {
                        targetFile.mkdirs()
                    } else {
                        targetFile.parentFile?.mkdirs()
                        try {
                            BufferedOutputStream(FileOutputStream(targetFile)).use { outStream ->
                                var len: Int
                                while (archive.read(buffer).also { len = it } != -1) {
                                    outStream.write(buffer, 0, len)
                                    bytesExtracted += len
                                    if (totalSize > 0) {
                                        val progress = 0.2f + (bytesExtracted.toFloat() / totalSize) * 0.8f
                                        _importState.value = ImportState.Extracting(progress.coerceIn(0f, 1f))
                                    }
                                }
                            }
                        } catch (e: Exception) {
                            Log.e("ChatRepository", "Skipping corrupted file inside 7z: ${entry.name}", e)
                            val msg = e.localizedMessage ?: ""
                            if (msg.contains("password", ignoreCase = true) || msg.contains("encrypt", ignoreCase = true)) {
                                throw e
                            }
                        }
                    }
                    entry = archive.nextEntry
                }
            }
        } catch (e: Exception) {
            val msg = e.localizedMessage ?: ""
            if (msg.contains("password", ignoreCase = true) || msg.contains("encrypt", ignoreCase = true) || e is org.apache.commons.compress.PasswordRequiredException) {
                throw ArchivePasswordRequiredException(is7z = true)
            }
            throw e
        }
    }

    // Helper: log all Telegram export assets (CSS, JS, media folders)
    private fun logTelegramExportDetails(destDir: File, acceptedHtmlFiles: List<File>) {
        Log.i("ChatRepository", "=== TELEGRAM EXPORT ANALYSIS ===")
        Log.i("ChatRepository", "Detected Telegram Export Root: ${destDir.absolutePath}")
        
        val cssPaths = mutableSetOf<String>()
        val jsPaths = mutableSetOf<String>()
        val mediaFolders = mutableSetOf<String>()

        for (htmlFile in acceptedHtmlFiles) {
            try {
                val doc = Jsoup.parse(htmlFile, "UTF-8")
                
                // Detect CSS
                doc.select("link[rel=stylesheet]").forEach { link ->
                    val href = link.attr("href")
                    if (href.isNotEmpty()) cssPaths.add(href)
                }
                
                // Detect JS
                doc.select("script[src]").forEach { script ->
                    val src = script.attr("src")
                    if (src.isNotEmpty()) jsPaths.add(src)
                }

                // Detect media paths from standard attributes or elements
                val mediaElements = doc.select("a[href], img[src], video[src], audio[src]")
                for (el in mediaElements) {
                    val path = if (el.hasAttr("href")) el.attr("href") else el.attr("src")
                    if (path.isNotEmpty() && !path.startsWith("http") && !path.startsWith("file") && !path.startsWith("#")) {
                        val parentFolder = File(path).parent ?: ""
                        if (parentFolder.isNotEmpty()) {
                            mediaFolders.add(parentFolder)
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e("ChatRepository", "Failed to analyze HTML metadata for ${htmlFile.name}", e)
            }
        }

        Log.i("ChatRepository", "Detected CSS files: $cssPaths")
        Log.i("ChatRepository", "Detected JS files: $jsPaths")
        Log.i("ChatRepository", "Detected media folders: $mediaFolders")
        Log.i("ChatRepository", "================================")
    }

    // Helper: detect if a file is a valid Telegram HTML export using Jsoup DOM tree matching
    private fun isTelegramHtmlFile(file: File): Boolean {
        if (!file.name.endsWith(".html", ignoreCase = true) && !file.name.endsWith(".htm", ignoreCase = true)) {
            Log.d("ChatRepository", "Rejected ${file.name}: Not an HTML file")
            return false
        }
        val name = file.name.lowercase()
        if (name == "about.html" || name == "style.css" || name == "script.js") {
            Log.d("ChatRepository", "Rejected ${file.name}: Known non-chat Telegram file ($name)")
            return false
        }
        
        try {
            val doc = Jsoup.parse(file, "UTF-8")
            
            // Check characteristic selectors
            val hasHistory = doc.select(".history").isNotEmpty()
            val hasMessage = doc.select(".message").isNotEmpty()
            val hasBody = doc.select(".body").isNotEmpty()
            val hasPullRight = doc.select(".pull_right").isNotEmpty()
            val hasFromName = doc.select(".from_name").isNotEmpty()
            val hasText = doc.select(".text").isNotEmpty()
            val hasMessageId = doc.select("[id^=message]").isNotEmpty()
            val hasPageHeader = doc.select(".page_header").isNotEmpty()
            val hasMediaWrap = doc.select(".media_wrap").isNotEmpty()
            val hasReplyTo = doc.select(".reply_to").isNotEmpty()

            val score = listOf(
                hasHistory, hasMessage, hasBody, hasPullRight, 
                hasFromName, hasText, hasMessageId, hasPageHeader, 
                hasMediaWrap, hasReplyTo
            ).count { it }

            if (score >= 2) {
                Log.d("ChatRepository", "Accepted ${file.name} as Telegram export (matches score: $score/10)")
                return true
            } else {
                Log.d(
                    "ChatRepository", 
                    "Rejected ${file.name}: HTML structure score too low ($score/10). " +
                    "Details: history=$hasHistory, message=$hasMessage, body=$hasBody, " +
                    "pull_right=$hasPullRight, from_name=$hasFromName, text=$hasText, " +
                    "messageId=$hasMessageId, page_header=$hasPageHeader, " +
                    "media_wrap=$hasMediaWrap, reply_to=$hasReplyTo"
                )
                return false
            }
        } catch (e: Exception) {
            Log.e("ChatRepository", "Error parsing ${file.name} during Telegram validation", e)
            return false
        }
    }

    // Helper: find all messages.html and .txt files recursively
    private fun findFilesRecursively(dir: File, htmlFiles: MutableList<File>, txtFiles: MutableList<File>) {
        val files = dir.listFiles() ?: return
        for (file in files) {
            if (file.isDirectory) {
                findFilesRecursively(file, htmlFiles, txtFiles)
            } else {
                val isHtml = file.name.endsWith(".html", ignoreCase = true) || file.name.endsWith(".htm", ignoreCase = true)
                if (isHtml) {
                    Log.d("ChatRepository", "Discovered HTML file: ${file.absolutePath}")
                }
                if (isTelegramHtmlFile(file)) {
                    htmlFiles.add(file)
                } else {
                    val name = file.name.lowercase()
                    if (name.endsWith(".txt") && !name.contains("readme") && !name.startsWith(".")) {
                        txtFiles.add(file)
                    }
                }
            }
        }
    }

    // Helper: copy URI stream into standard File
    private fun copyUriToFile(uri: Uri, destFile: File) {
        val inputStream = context.contentResolver.openInputStream(uri) ?: return
        FileOutputStream(destFile).use { outStream ->
            inputStream.use { inStream ->
                inStream.copyTo(outStream)
            }
        }
    }

    // Helper: copy URI stream to file with fine-grained progress updates
    private fun copyUriToFileWithProgress(uri: Uri, destFile: File, onProgress: (Float) -> Unit) {
        val resolver = context.contentResolver
        var totalBytes: Long = -1
        try {
            resolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                totalBytes = afd.length
            }
        } catch (e: Exception) {
            // Ignore
        }

        val inputStream = resolver.openInputStream(uri) ?: throw IllegalArgumentException("Cannot open stream")
        FileOutputStream(destFile).use { outStream ->
            inputStream.use { inStream ->
                val buffer = ByteArray(65536)
                var bytesRead = 0L
                var len: Int
                while (inStream.read(buffer).also { len = it } != -1) {
                    outStream.write(buffer, 0, len)
                    bytesRead += len
                    if (totalBytes > 0) {
                        onProgress((bytesRead.toFloat() / totalBytes).coerceIn(0f, 1f))
                    }
                }
            }
        }
    }
}
