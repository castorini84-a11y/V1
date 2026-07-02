package com.example.ui.screens

import androidx.compose.animation.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewModelScope
import coil.compose.AsyncImage
import com.example.data.model.ChatEntity
import com.example.data.model.MessageEntity
import com.example.ui.theme.TelegramDarkBubbleIn
import com.example.ui.theme.TelegramDarkBubbleOut
import com.example.ui.utils.*
import com.example.ui.viewmodel.ChatViewModel
import com.example.ui.viewmodel.Screen
import kotlinx.coroutines.launch
import java.io.File
import java.util.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatDetailScreen(
    viewModel: ChatViewModel,
    chatId: String,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val activeChat by viewModel.activeChat.collectAsState()
    val messages by viewModel.activeMessages.collectAsState()
    
    val searchQuery by viewModel.searchQuery.collectAsState()
    val searchResults by viewModel.searchResults.collectAsState()

    var isSearchActive by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()

    // Fullscreen media state
    var activeFullscreenFile by remember { mutableStateOf<File?>(null) }

    // Search navigation index
    var currentSearchIndex by remember { mutableStateOf(0) }

    // Reset search index when search results change
    LaunchedEffect(searchResults) {
        currentSearchIndex = if (searchResults.isNotEmpty()) 0 else 0
    }

    // Scroll to bottom when messages initially load
    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.scrollToItem(messages.size - 1)
        }
    }

    // Helper: Scroll to search result
    suspend fun scrollToSearchResult(index: Int) {
        if (searchResults.isNotEmpty() && index in searchResults.indices) {
            val targetMsg = searchResults[index]
            val mainIndex = messages.indexOfFirst { it.id == targetMsg.id }
            if (mainIndex != -1) {
                listState.animateScrollToItem(mainIndex)
                // Also track position
                viewModel.updateLastReadPosition(chatId, mainIndex)
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    if (isSearchActive) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(end = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextField(
                                value = searchQuery,
                                onValueChange = { viewModel.updateSearchQuery(it) },
                                placeholder = { Text("Search messages...", fontSize = 15.sp) },
                                singleLine = true,
                                colors = TextFieldDefaults.colors(
                                    focusedContainerColor = Color.Transparent,
                                    unfocusedContainerColor = Color.Transparent,
                                    disabledContainerColor = Color.Transparent,
                                    focusedIndicatorColor = Color.Transparent,
                                    unfocusedIndicatorColor = Color.Transparent
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("search_field")
                            )

                            if (searchResults.isNotEmpty()) {
                                Text(
                                    text = "${currentSearchIndex + 1}/${searchResults.size}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(horizontal = 4.dp)
                                )

                                IconButton(
                                    onClick = {
                                        if (currentSearchIndex > 0) {
                                            currentSearchIndex--
                                            coroutineScope.launch { scrollToSearchResult(currentSearchIndex) }
                                        }
                                    },
                                    enabled = currentSearchIndex > 0
                                ) {
                                    Icon(Icons.Default.KeyboardArrowUp, contentDescription = "Previous result")
                                }

                                IconButton(
                                    onClick = {
                                        if (currentSearchIndex < searchResults.size - 1) {
                                            currentSearchIndex++
                                            coroutineScope.launch { scrollToSearchResult(currentSearchIndex) }
                                        }
                                    },
                                    enabled = currentSearchIndex < searchResults.size - 1
                                ) {
                                    Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Next result")
                                }
                            } else if (searchQuery.isNotEmpty()) {
                                Text(
                                    text = "0/0",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.padding(horizontal = 8.dp)
                                )
                            }
                        }
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            val activeChatName = activeChat?.name ?: "Chat"
                            val avatarColor = remember(activeChatName) { getAvatarColorForName(activeChatName) }
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(CircleShape)
                                    .background(avatarColor),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = activeChatName.take(1).uppercase(),
                                    color = Color.White,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 16.sp
                                )
                            }
                            Spacer(modifier = Modifier.width(10.dp))
                            Column {
                                Text(
                                    text = activeChatName,
                                    fontWeight = FontWeight.ExtraBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.titleMedium
                                )
                                Text(
                                    text = "${messages.size} messages indexed",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                                )
                            }
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = {
                        if (isSearchActive) {
                            isSearchActive = false
                            viewModel.updateSearchQuery("")
                        } else {
                            viewModel.navigateBack()
                        }
                    }) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    if (isSearchActive) {
                        IconButton(onClick = {
                            isSearchActive = false
                            viewModel.updateSearchQuery("")
                        }) {
                            Icon(Icons.Default.Close, contentDescription = "Close search")
                        }
                    } else {
                        IconButton(onClick = { isSearchActive = true }) {
                            Icon(Icons.Default.Search, contentDescription = "Search chat")
                        }
                        IconButton(onClick = { viewModel.navigateTo(Screen.MediaGallery(chatId)) }) {
                            Icon(Icons.Default.PermMedia, contentDescription = "Shared media")
                        }
                        IconButton(
                            onClick = { viewModel.navigateTo(Screen.AiAnalyst(chatId)) },
                            modifier = Modifier.testTag("gemini_analyst_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.AutoAwesome,
                                contentDescription = "Gemini AI Analyst",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        },
        modifier = modifier
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background.copy(alpha = 0.95f))
            ) {
                if (messages.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .weight(1f),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator()
                            Spacer(modifier = Modifier.height(16.dp))
                            Text(
                                text = "Indexing messages...",
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        item {
                            Spacer(modifier = Modifier.height(8.dp))
                        }

                        items(messages) { msg ->
                            val isHighlighted = isSearchActive && searchQuery.isNotBlank() &&
                                    (msg.text.contains(searchQuery, ignoreCase = true) || 
                                     msg.senderName.contains(searchQuery, ignoreCase = true))

                            MessageBubble(
                                msg = msg,
                                chatId = chatId,
                                contextDir = context.filesDir,
                                searchQuery = if (isSearchActive) searchQuery else "",
                                isHighlighted = isHighlighted,
                                onImageClick = { file -> activeFullscreenFile = file },
                                onReplyClick = { replyId ->
                                    val targetIndex = messages.indexOfFirst { it.telegramMessageId == replyId }
                                    if (targetIndex != -1) {
                                        coroutineScope.launch {
                                            listState.animateScrollToItem(targetIndex)
                                        }
                                    }
                                },
                                messages = messages
                            )
                        }

                        item {
                            Spacer(modifier = Modifier.height(8.dp))
                        }
                    }
                }
            }

            // FULLSCREEN IMAGE VIEWER
            if (activeFullscreenFile != null) {
                FullscreenMediaViewer(
                    mediaFile = activeFullscreenFile!!,
                    onClose = { activeFullscreenFile = null }
                )
            }
        }
    }
}

@Composable
fun MessageBubble(
    msg: MessageEntity,
    chatId: String,
    contextDir: File,
    searchQuery: String,
    isHighlighted: Boolean,
    onImageClick: (File) -> Unit,
    onReplyClick: (String) -> Unit,
    messages: List<MessageEntity>
) {
    val isOutgoing = msg.isOutgoing
    val alignment = if (isOutgoing) Alignment.CenterEnd else Alignment.CenterStart
    val bubbleColor = if (isOutgoing) TelegramDarkBubbleOut else TelegramDarkBubbleIn
    val bubbleShape = if (isOutgoing) {
        RoundedCornerShape(16.dp, 16.dp, 4.dp, 16.dp)
    } else {
        RoundedCornerShape(16.dp, 16.dp, 16.dp, 4.dp)
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 1.dp),
        contentAlignment = alignment
    ) {
        Row(
            verticalAlignment = Alignment.Bottom,
            modifier = Modifier.fillMaxWidth(0.85f),
            horizontalArrangement = if (isOutgoing) Arrangement.End else Arrangement.Start
        ) {
            if (!isOutgoing) {
                val avatarColor = remember(msg.senderName) { getAvatarColorForName(msg.senderName) }
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(avatarColor),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = msg.senderName.take(1).uppercase(),
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
            }

            Card(
                shape = bubbleShape,
                colors = CardDefaults.cardColors(
                    containerColor = if (isHighlighted) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        bubbleColor
                    }
                ),
                modifier = Modifier
                    .widthIn(max = 290.dp)
                    .border(
                        width = if (isHighlighted) 2.dp else 0.dp,
                        color = if (isHighlighted) MaterialTheme.colorScheme.primary else Color.Transparent,
                        shape = bubbleShape
                    )
            ) {
                Column(
                    modifier = Modifier.padding(10.dp)
                ) {
                    // Sender Name (only for incoming)
                    if (!isOutgoing) {
                        val highlightedSender = remember(msg.senderName, searchQuery) {
                            highlightText(msg.senderName, searchQuery, Color(0xFFFFEB3B))
                        }
                        Text(
                            text = highlightedSender,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Bold,
                            color = if (isHighlighted) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.height(3.dp))
                    }

                    // Reply target preview header (Telegram Desktop look and click-to-scroll navigation)
                    if (msg.replyToId != null) {
                        val repliedMsg = remember(msg.replyToId, messages) {
                            messages.find { it.telegramMessageId == msg.replyToId }
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(4.dp))
                                .background(Color.White.copy(alpha = 0.05f))
                                .clickable { onReplyClick(msg.replyToId) }
                                .height(IntrinsicSize.Min),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            // Left vertical colored indicator bar
                            Box(
                                modifier = Modifier
                                    .width(3.dp)
                                    .fillMaxHeight()
                                    .background(if (isOutgoing) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary)
                            )
                            
                            Spacer(modifier = Modifier.width(6.dp))
                            
                            Icon(
                                imageVector = Icons.Default.Reply,
                                contentDescription = null,
                                tint = (if (isOutgoing) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary).copy(alpha = 0.8f),
                                modifier = Modifier.size(12.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Column(
                                modifier = Modifier.padding(vertical = 4.dp).weight(1f)
                            ) {
                                Text(
                                    text = repliedMsg?.senderName ?: "Original Message",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.Bold,
                                    color = if (isOutgoing) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    fontSize = 11.sp
                                )
                                Text(
                                    text = repliedMsg?.text?.ifEmpty { "[Media]" } ?: "Click to view original message",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color.White.copy(alpha = 0.7f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    fontSize = 10.sp
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                    }

                    // Render Media Content
                    if (msg.mediaType != null && msg.mediaPath != null) {
                        MediaAttachmentView(
                            mediaType = msg.mediaType,
                            mediaPath = msg.mediaPath,
                            chatId = chatId,
                            contextDir = contextDir,
                            onImageClick = onImageClick
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                    }

                    // Message Text with Highlight Support
                    if (msg.text.isNotEmpty()) {
                        val highlightedText = remember(msg.text, searchQuery) {
                            highlightText(msg.text, searchQuery, Color(0xFFFFEB3B))
                        }
                        Text(
                            text = highlightedText,
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (isHighlighted) MaterialTheme.colorScheme.onPrimaryContainer else Color.White,
                            lineHeight = 18.sp
                        )
                    }

                    Spacer(modifier = Modifier.height(4.dp))

                    // Date / Time
                    Row(
                        modifier = Modifier.align(Alignment.End),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = formatFullTime(msg.timestamp),
                            style = MaterialTheme.typography.bodySmall,
                            color = (if (isHighlighted) MaterialTheme.colorScheme.onPrimaryContainer else Color.White).copy(alpha = 0.6f),
                            fontSize = 10.sp
                        )
                        if (isOutgoing) {
                            Spacer(modifier = Modifier.width(3.dp))
                            Icon(
                                imageVector = Icons.Default.DoneAll,
                                contentDescription = "Read",
                                tint = if (isHighlighted) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(12.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun MediaAttachmentView(
    mediaType: String,
    mediaPath: String,
    chatId: String,
    contextDir: File,
    onImageClick: (File) -> Unit
) {
    val resolvedFile = remember(chatId, mediaPath) {
        File(contextDir, "$chatId/$mediaPath")
    }

    when (mediaType) {
        "image" -> {
            if (resolvedFile.exists()) {
                AsyncImage(
                    model = resolvedFile,
                    contentDescription = "Image attachment",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(180.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .border(1.dp, Color.White.copy(alpha = 0.1f), RoundedCornerShape(8.dp))
                        .clickable { onImageClick(resolvedFile) }
                )
            } else {
                MediaPlaceholderCard(
                    icon = Icons.Default.Image,
                    label = "Photo attachment",
                    path = mediaPath
                )
            }
        }
        "video" -> {
            MediaPlaceholderCard(
                icon = Icons.Default.PlayCircle,
                label = "Video attachment",
                path = mediaPath,
                actionLabel = "Play"
            )
        }
        "voice" -> {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.White.copy(alpha = 0.08f), RoundedCornerShape(8.dp))
                    .padding(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.VolumeUp,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(24.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Column {
                    Text(
                        text = "Voice message",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                    Text(
                        text = mediaPath.substringAfterLast("/"),
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.6f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
        "sticker" -> {
            if (resolvedFile.exists()) {
                AsyncImage(
                    model = resolvedFile,
                    contentDescription = "Sticker",
                    modifier = Modifier
                        .size(100.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .clickable { onImageClick(resolvedFile) }
                )
            } else {
                Row(
                    modifier = Modifier.padding(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.TagFaces, contentDescription = null, tint = Color.White)
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Sticker (${mediaPath.substringAfterLast("/")})", color = Color.White.copy(alpha = 0.8f), fontSize = 12.sp)
                }
            }
        }
        else -> { // file
            MediaPlaceholderCard(
                icon = Icons.Default.AttachFile,
                label = "Document file",
                path = mediaPath,
                actionLabel = "Open"
            )
        }
    }
}

@Composable
fun FullscreenMediaViewer(
    mediaFile: File,
    onClose: () -> Unit
) {
    var scale by remember { mutableStateOf(1f) }
    var offset by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    var offsetY by remember { mutableStateOf(0f) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = (0.95f - (Math.abs(offsetY) / 1000f)).coerceIn(0.7f, 0.95f)))
            .pointerInput(Unit) {
                detectTransformGestures { _, pan, zoom, _ ->
                    scale = (scale * zoom).coerceIn(1f, 5f)
                    if (scale > 1f) {
                        offset += pan
                    } else {
                        offset = androidx.compose.ui.geometry.Offset.Zero
                    }
                }
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onDoubleTap = {
                        scale = if (scale > 1f) 1f else 3f
                        offset = androidx.compose.ui.geometry.Offset.Zero
                    },
                    onTap = { onClose() }
                )
            }
            .pointerInput(Unit) {
                detectDragGestures(
                    onDrag = { change, dragAmount ->
                        change.consume()
                        if (scale == 1f) {
                            offsetY += dragAmount.y
                            if (Math.abs(offsetY) > 220f) {
                                onClose()
                            }
                        }
                    },
                    onDragEnd = {
                        offsetY = 0f
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        AsyncImage(
            model = mediaFile,
            contentDescription = "Fullscreen image",
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer(
                    scaleX = scale,
                    scaleY = scale,
                    translationX = offset.x,
                    translationY = offset.y + offsetY
                ),
            contentScale = ContentScale.Fit
        )

        // Title and Back button bar
        Row(
            modifier = Modifier
                .align(Alignment.TopStart)
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onClose,
                modifier = Modifier.background(Color.Black.copy(alpha = 0.5f), CircleShape)
            ) {
                Icon(Icons.Default.Close, contentDescription = "Close", tint = Color.White)
            }
        }
    }
}

@Composable
fun MediaPlaceholderCard(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    path: String,
    actionLabel: String? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color.White.copy(alpha = 0.08f), RoundedCornerShape(8.dp))
            .padding(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .background(Color.White.copy(alpha = 0.15f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(20.dp)
            )
        }

        Spacer(modifier = Modifier.width(10.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Bold,
                color = Color.White
            )
            Text(
                text = path.substringAfterLast("/"),
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = 0.6f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        if (actionLabel != null) {
            Text(
                text = actionLabel,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = 4.dp)
            )
        }
    }
}

// Highlight query matches using AnnotatedString
fun highlightText(text: String, query: String, highlightColor: Color): AnnotatedString {
    return buildAnnotatedString {
        if (query.isBlank()) {
            append(text)
            return@buildAnnotatedString
        }

        val lowercaseText = text.lowercase()
        val lowercaseQuery = query.lowercase()
        var startIdx = 0

        while (true) {
            val idx = lowercaseText.indexOf(lowercaseQuery, startIdx)
            if (idx == -1) {
                append(text.substring(startIdx))
                break
            }

            append(text.substring(startIdx, idx))
            withStyle(
                SpanStyle(
                    background = highlightColor,
                    fontWeight = FontWeight.Bold,
                    color = Color.Black
                )
            ) {
                append(text.substring(idx, idx + query.length))
            }
            startIdx = idx + query.length
        }
    }
}
