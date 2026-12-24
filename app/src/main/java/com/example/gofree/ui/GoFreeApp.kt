package com.example.gofree.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.gofree.data.GoFreeRepository
import com.example.gofree.speech.TtsHelper

@Composable
fun GoFreeApp() {
    val context = LocalContext.current
    val bundle = remember { GoFreeRepository.load(context) }
    val ttsHelper = remember { TtsHelper(context) }
    var currentTab by remember { mutableIntStateOf(0) } // 0: 地圖, 1: 圖卡

    DisposableEffect(Unit) {
        onDispose { ttsHelper.shutdown() }
    }

    Scaffold(
        topBar = {
            Column {
                TabRow(selectedTabIndex = currentTab) {
                    Tab(
                        selected = currentTab == 0,
                        onClick = { currentTab = 0 },
                        text = { Text("地圖導航") }
                    )
                    Tab(
                        selected = currentTab == 1,
                        onClick = { currentTab = 1 },
                        text = { Text("情境圖卡") }
                    )
                }
            }
        }
    ) { innerPadding ->
        Box(modifier = Modifier.padding(innerPadding).fillMaxSize()) {
            if (currentTab == 0) {
                MapNavScreen(
                    routes = bundle.routes,
                    pois = bundle.pois,
                    onSpeak = { ttsHelper.speak(it) }
                )
            } else {
                FlashCardsScreen(
                    cards = bundle.cards,
                    onSpeak = { ttsHelper.speak(it) }
                )
            }
        }
    }
}