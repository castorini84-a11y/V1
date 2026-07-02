package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.ui.screens.AiAnalystScreen
import com.example.ui.screens.ChatDetailScreen
import com.example.ui.screens.ChatListScreen
import com.example.ui.screens.MediaGalleryScreen
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.viewmodel.ChatViewModel
import com.example.ui.viewmodel.Screen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MyApplicationTheme {
                val viewModel: ChatViewModel = viewModel()
                val currentScreen by viewModel.currentScreen.collectAsState()

                // System Back button handler for beautiful intra-app screen transitions!
                BackHandler(enabled = currentScreen != Screen.ChatList) {
                    viewModel.navigateBack()
                }

                Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
                    when (val screen = currentScreen) {
                        is Screen.ChatList -> {
                            ChatListScreen(
                                viewModel = viewModel,
                                modifier = Modifier.padding(innerPadding)
                            )
                        }
                        is Screen.ChatDetail -> {
                            ChatDetailScreen(
                                viewModel = viewModel,
                                chatId = screen.chatId,
                                modifier = Modifier.padding(innerPadding)
                            )
                        }
                        is Screen.MediaGallery -> {
                            MediaGalleryScreen(
                                viewModel = viewModel,
                                chatId = screen.chatId,
                                modifier = Modifier.padding(innerPadding)
                            )
                        }
                        is Screen.AiAnalyst -> {
                            AiAnalystScreen(
                                viewModel = viewModel,
                                modifier = Modifier.padding(innerPadding)
                            )
                        }
                    }
                }
            }
        }
    }
}
