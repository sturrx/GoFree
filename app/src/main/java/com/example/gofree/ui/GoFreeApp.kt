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

    val audioKeyByText = remember(bundle) {
        buildMap {
            bundle.cards.forEach { card ->
                put(card.spokenText, "card_${card.id}")
                put(card.label, "card_${card.id}")
            }
            putIfAbsent("想喝水", "card_c1")
            putIfAbsent("要上廁所", "card_c2")
            putIfAbsent("身體不舒服", "card_c3")
            putIfAbsent("需要幫忙", "card_c4")
        }
    }

    fun speakCardText(text: String) {
        val rawName = audioKeyByText[text]
        if (rawName != null && fallbackPlayer.playRawByName(rawName)) return
        if (ttsHelper.speak(text)) return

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
                    roadSegments = bundle.roadSegments
                )
            } else {
                SituationCardsScreen(
                    onSpeak = { speakCardText(it) },
                    onPlayRawByName = { rawName -> fallbackPlayer.playRawByName(rawName) },
                    audioKeyByText = audioKeyByText,
                    antiMistouchEnabled = antiMistouchEnabled,
                    longPressMs = 700L
                )
            }
        }
    }
}