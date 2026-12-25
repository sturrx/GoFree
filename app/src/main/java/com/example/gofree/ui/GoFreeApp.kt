package com.example.gofree.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.gofree.data.GoFreeRepository
import com.example.gofree.speech.AudioFallbackPlayer
import com.example.gofree.speech.TtsHelper
import kotlinx.coroutines.launch

@Composable
fun GoFreeApp() {
    val context = LocalContext.current
    val bundle = remember { GoFreeRepository.load(context) }
    val ttsHelper = remember { TtsHelper(context) }
    val fallbackPlayer = remember { AudioFallbackPlayer(context) }
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    var currentTab by remember { mutableIntStateOf(0) } // 0: 地圖, 1: 圖卡
    var antiMistouchEnabled by remember { mutableStateOf(false) } // false: 直接點選 / true: 長按確認

    // spokenText -> res/raw 的檔案名稱（不含副檔名）
    val audioKeyByText = remember(bundle) {
        buildMap {
            bundle.cards.forEach { card ->
                put(card.spokenText, "card_${card.id}")
            }
            bundle.pois.forEach { poi ->
                put("${poi.title}。${poi.note}", poi.id)
            }
        }
    }

    fun speakWithFallback(text: String) {
        if (ttsHelper.speak(text)) return

        val rawName = audioKeyByText[text]
        if (rawName != null && fallbackPlayer.playRawByName(rawName)) return

        scope.launch {
            snackbarHostState.showSnackbar("語音引擎未安裝，且找不到對應音檔：$text")
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            fallbackPlayer.release()
            ttsHelper.shutdown()
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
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
                if (currentTab == 1) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilterChip(
                            selected = antiMistouchEnabled,
                            onClick = { antiMistouchEnabled = !antiMistouchEnabled },
                            label = {
                                Text(
                                    if (antiMistouchEnabled) "防誤觸：開啟（長按 0.7 秒）"
                                    else "防誤觸：關閉（直接點選）"
                                )
                            }
                        )
                    }
                }
            }
        }
    ) { innerPadding ->
        Box(modifier = Modifier.padding(innerPadding).fillMaxSize()) {
            if (currentTab == 0) {
                MapNavScreen(
                    routes = bundle.routes,
                    pois = bundle.pois,
                    onSpeak = { speakWithFallback(it) }
                )
            } else {
                FlashCardsScreen(
                    cards = bundle.cards,
                    onSpeak = { speakWithFallback(it) },
                    antiMistouchEnabled = antiMistouchEnabled,
                    longPressMs = 700L
                )
            }
        }
    }
}