package com.example.ui.viewmodel

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.model.ChatEntity
import com.example.data.model.MessageEntity
import com.example.data.repository.ChatRepository
import com.example.data.repository.ImportState
import com.example.data.gemini.GeminiClient
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

sealed class Screen {
    object ChatList : Screen()
    data class ChatDetail(val chatId: String) : Screen()
    data class MediaGallery(val chatId: String) : Screen()
    data class AiAnalyst(val chatId: String) : Screen()
}

sealed class AiAnalysisState {
    object Idle : AiAnalysisState()
    object Loading : AiAnalysisState()
    data class Success(val markdownText: String) : AiAnalysisState()
    data class Error(val errorMessage: String) : AiAnalysisState()
}

enum class ChatSortType {
    BY_DATE, BY_NAME, BY_MESSAGE_COUNT, BY_SIZE
}

class ChatViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = ChatRepository(application)

    // Current Screen Navigation State
    private val _currentScreen = MutableStateFlow<Screen>(Screen.ChatList)
    val currentScreen: StateFlow<Screen> = _currentScreen

    // Raw Chats flow from Database
    val chats: StateFlow<List<ChatEntity>> = repository.allChats
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    // Chat List Search, Filter, and Sort State
    private val _chatListSearchQuery = MutableStateFlow("")
    val chatListSearchQuery: StateFlow<String> = _chatListSearchQuery

    private val _chatListFilterFavorites = MutableStateFlow(false)
    val chatListFilterFavorites: StateFlow<Boolean> = _chatListFilterFavorites

    private val _chatListSortBy = MutableStateFlow(ChatSortType.BY_DATE)
    val chatListSortBy: StateFlow<ChatSortType> = _chatListSortBy

    // Filtered & Sorted Chats
    val filteredChats: StateFlow<List<ChatEntity>> = combine(
        chats,
        _chatListSearchQuery,
        _chatListFilterFavorites,
        _chatListSortBy
    ) { chatList, query, favoritesOnly, sortType ->
        var result = chatList

        if (favoritesOnly) {
            result = result.filter { it.isFavorite }
        }

        if (query.isNotBlank()) {
            val q = query.lowercase()
            result = result.filter { it.name.lowercase().contains(q) }
        }

        result.sortedWith { c1, c2 ->
            // Pinned chats always stay first
            if (c1.isPinned != c2.isPinned) {
                if (c1.isPinned) -1 else 1
            } else {
                when (sortType) {
                    ChatSortType.BY_DATE -> c2.lastMessageTime.compareTo(c1.lastMessageTime)
                    ChatSortType.BY_NAME -> c1.name.lowercase().compareTo(c2.name.lowercase())
                    ChatSortType.BY_MESSAGE_COUNT -> c2.messageCount.compareTo(c1.messageCount)
                    ChatSortType.BY_SIZE -> c2.archiveSize.compareTo(c1.archiveSize)
                }
            }
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    // Import State
    val importState: StateFlow<ImportState> = repository.importState

    // Active Chat & its Messages
    private val _activeChatId = MutableStateFlow<String?>(null)
    val activeChatId: StateFlow<String?> = _activeChatId

    private val _activeChat = MutableStateFlow<ChatEntity?>(null)
    val activeChat: StateFlow<ChatEntity?> = _activeChat

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val activeMessages: StateFlow<List<MessageEntity>> = _activeChatId
        .flatMapLatest { id ->
            if (id != null) repository.getMessagesForChat(id)
            else flowOf(emptyList())
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val activeMedia: StateFlow<List<MessageEntity>> = _activeChatId
        .flatMapLatest { id ->
            if (id != null) repository.getMediaForChat(id)
            else flowOf(emptyList())
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    // Chat Search Query & Results (Interactive search in a conversation)
    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery

    private val _searchResults = MutableStateFlow<List<MessageEntity>>(emptyList())
    val searchResults: StateFlow<List<MessageEntity>> = _searchResults

    private var searchJob: Job? = null

    // Gemini AI Analyst State
    private val _aiState = MutableStateFlow<AiAnalysisState>(AiAnalysisState.Idle)
    val aiState: StateFlow<AiAnalysisState> = _aiState

    private val _customQuestionText = MutableStateFlow("")
    val customQuestionText: StateFlow<String> = _customQuestionText

    init {
        // Debounced search logic to optimize performance and prevent stuttering!
        viewModelScope.launch {
            @OptIn(FlowPreview::class)
            _searchQuery
                .debounce(250)
                .distinctUntilChanged()
                .collect { query ->
                    val chatId = _activeChatId.value
                    if (chatId != null && query.isNotBlank()) {
                        searchMessages(chatId, query)
                    } else {
                        _searchResults.value = emptyList()
                    }
                }
        }
    }

    // NAVIGATION
    fun navigateTo(screen: Screen) {
        _currentScreen.value = screen
        if (screen is Screen.ChatDetail) {
            setActiveChat(screen.chatId)
        } else if (screen is Screen.AiAnalyst) {
            clearAiState()
        }
    }

    fun navigateBack() {
        val current = _currentScreen.value
        _currentScreen.value = when (current) {
            is Screen.ChatList -> Screen.ChatList
            is Screen.ChatDetail -> Screen.ChatList
            is Screen.MediaGallery -> Screen.ChatDetail(current.chatId)
            is Screen.AiAnalyst -> Screen.ChatDetail(current.chatId)
        }
    }

    // ACTIVE CHAT
    private fun setActiveChat(chatId: String) {
        _activeChatId.value = chatId
        viewModelScope.launch {
            _activeChat.value = repository.getChatById(chatId)
        }
        _searchQuery.value = ""
        _searchResults.value = emptyList()
    }

    // SEARCH IN CHAT
    fun updateSearchQuery(query: String) {
        _searchQuery.value = query
    }

    private fun searchMessages(chatId: String, query: String) {
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            val results = repository.searchMessages(chatId, query)
            _searchResults.value = results
        }
    }

    // DISMISS IMPORT DIALOG/STATE
    fun resetImportState() {
        repository.resetImportState()
    }

    // IMPORT TRIGGERS
    fun importFile(uri: Uri, password: String? = null) {
        viewModelScope.launch {
            repository.importChatFile(uri, password)
        }
    }

    fun importFromUrl(url: String, password: String? = null) {
        viewModelScope.launch {
            repository.importChatFromUrl(url, password)
        }
    }

    // CHAT ACTIONS: PIN, FAVORITE, RENAME, READING POSITION
    fun togglePinChat(chatId: String, isPinned: Boolean) {
        viewModelScope.launch {
            repository.setChatPinned(chatId, isPinned)
            if (_activeChatId.value == chatId) {
                _activeChat.value = repository.getChatById(chatId)
            }
        }
    }

    fun toggleFavoriteChat(chatId: String, isFavorite: Boolean) {
        viewModelScope.launch {
            repository.setChatFavorite(chatId, isFavorite)
            if (_activeChatId.value == chatId) {
                _activeChat.value = repository.getChatById(chatId)
            }
        }
    }

    fun renameChat(chatId: String, newName: String) {
        viewModelScope.launch {
            repository.renameChat(chatId, newName)
            if (_activeChatId.value == chatId) {
                _activeChat.value = repository.getChatById(chatId)
            }
        }
    }

    fun updateLastReadPosition(chatId: String, position: Int) {
        viewModelScope.launch {
            repository.setLastReadPosition(chatId, position)
            if (_activeChatId.value == chatId) {
                _activeChat.value = repository.getChatById(chatId)
            }
        }
    }

    // CHAT LIST FILTER TRIGGERS
    fun updateChatListSearchQuery(query: String) {
        _chatListSearchQuery.value = query
    }

    fun toggleFilterFavorites() {
        _chatListFilterFavorites.value = !_chatListFilterFavorites.value
    }

    fun setSortType(sortType: ChatSortType) {
        _chatListSortBy.value = sortType
    }

    // DELETE CHAT
    fun deleteChat(chatId: String) {
        viewModelScope.launch {
            repository.deleteChat(chatId)
            if (_activeChatId.value == chatId) {
                _activeChatId.value = null
                _activeChat.value = null
                _currentScreen.value = Screen.ChatList
            }
        }
    }

    // GEMINI AI ANALYST ACTIONS
    fun clearAiState() {
        _aiState.value = AiAnalysisState.Idle
        _customQuestionText.value = ""
    }

    fun updateCustomQuestion(text: String) {
        _customQuestionText.value = text
    }

    fun runAiAnalysis(analysisType: String) {
        val chatId = _activeChatId.value ?: return
        val chatName = _activeChat.value?.name ?: "Chat"
        
        _aiState.value = AiAnalysisState.Loading

        viewModelScope.launch {
            val messages = activeMessages.value
            if (messages.isEmpty()) {
                _aiState.value = AiAnalysisState.Error("There are no messages in this chat to analyze.")
                return@launch
            }

            val result = if (analysisType == "custom") {
                val q = _customQuestionText.value
                if (q.isBlank()) {
                    _aiState.value = AiAnalysisState.Error("Please enter a question.")
                    return@launch
                }
                _customQuestionText.value = "" // clear input on success/submit
                GeminiClient.analyzeChat(chatName, messages, "custom", customPrompt = q)
            } else {
                GeminiClient.analyzeChat(chatName, messages, analysisType)
            }

            if (result.startsWith("Error:") || result.startsWith("Gemini API Error:")) {
                _aiState.value = AiAnalysisState.Error(result)
            } else {
                _aiState.value = AiAnalysisState.Success(result)
            }
        }
    }
}
