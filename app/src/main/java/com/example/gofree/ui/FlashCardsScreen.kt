package com.example.gofree.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.gofree.model.FlashCardItem
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun FlashCardsScreen(
    cards: List<FlashCardItem>,
    onSpeak: (String) -> Unit,
    antiMistouchEnabled: Boolean = false,
    longPressMs: Long = 700L,
    modifier: Modifier = Modifier
) {
    var selectedCard by remember { mutableStateOf<FlashCardItem?>(null) }

    Column(modifier = modifier.fillMaxSize().padding(16.dp)) {
        Text(
            text = if (antiMistouchEnabled) {
                "情境式圖卡庫（長按 0.7 秒放大並播放語音）"
            } else {
                "情境式圖卡庫（點選放大並播放語音）"
            },
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold
        )
        Spacer(modifier = Modifier.height(12.dp))

        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            items(cards, key = { it.id }) { card ->
                FlashCardTile(
                    card = card,
                    antiMistouchEnabled = antiMistouchEnabled,
                    longPressMs = longPressMs,
                    onConfirmed = {
                        selectedCard = card
                        onSpeak(card.spokenText)
                    }
                )
            }
        }
    }

    selectedCard?.let { card ->
        AlertDialog(
            onDismissRequest = { selectedCard = null },
            title = { Text(card.category) },
            text = {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(card.label, fontSize = 28.sp, fontWeight = FontWeight.Bold)
                    Spacer(modifier = Modifier.height(8.dp))
                    Text("「${card.spokenText}」", fontSize = 16.sp)
                }
            },
            confirmButton = {
                Button(onClick = { onSpeak(card.spokenText) }) {
                    Text("再唸一次")
                }
            },
            dismissButton = {
                TextButton(onClick = { selectedCard = null }) {
                    Text("關閉")
                }
            }
        )
    }
}

@Composable
private fun FlashCardTile(
    card: FlashCardItem,
    antiMistouchEnabled: Boolean,
    longPressMs: Long,
    onConfirmed: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var progress by remember { mutableFloatStateOf(0f) }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .height(130.dp)
            .pointerInput(card.id, antiMistouchEnabled, longPressMs) {
                if (!antiMistouchEnabled) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val up = waitForUpOrCancellation()
                        if (up != null && !down.isConsumed) {
                            onConfirmed()
                        }
                    }
                } else {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        val startTime = System.currentTimeMillis()
                        var triggered = false

                        val tickerJob: Job = scope.launch {
                            while (!triggered) {
                                val elapsed = System.currentTimeMillis() - startTime
                                val nextProgress = (elapsed.toFloat() / longPressMs).coerceIn(0f, 1f)
                                progress = nextProgress
                                if (nextProgress >= 1f) {
                                    triggered = true
                                    onConfirmed()
                                    break
                                }
                                delay(16L)
                            }
                        }

                        waitForUpOrCancellation()
                        tickerJob.cancel()
                        progress = 0f
                    }
                }
            }
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(12.dp),
            verticalArrangement = Arrangement.SpaceBetween,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(modifier = Modifier.height(4.dp))
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(text = card.category, fontSize = 12.sp)
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = card.label,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            if (antiMistouchEnabled && progress > 0f) {
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxWidth()
                )
            } else {
                Text(
                    text = if (antiMistouchEnabled) "長按確認" else "點選播放",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}