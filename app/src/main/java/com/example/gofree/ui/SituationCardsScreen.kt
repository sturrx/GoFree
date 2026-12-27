package com.example.gofree.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.speech.tts.TextToSpeech
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import coil.compose.AsyncImage
import java.io.File
import java.util.Locale
import java.util.UUID

data class SituationCardItem(
    val id: String,
    val title: String,
    val category: String? = null,
    val imageUri: String? = null,
    val audioFilePath: String? = null
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun SituationCardsScreen(
    modifier: Modifier = Modifier,
    onSpeak: ((String) -> Unit)? = null,
    onPlayRawByName: ((String) -> Boolean)? = null,
    audioKeyByText: Map<String, String> = emptyMap(),
    antiMistouchEnabled: Boolean = false,
    longPressMs: Long = 700L
) {
    val context = LocalContext.current

    var cards by remember {
        mutableStateOf(
            listOf(
                SituationCardItem("c1", "想喝水", "生活"),
                SituationCardItem("c2", "要上廁所", "生活"),
                SituationCardItem("c3", "身體不舒服", "健康"),
                SituationCardItem("c4", "需要幫忙", "情緒")
            )
        )
    }

    var activeCard by remember { mutableStateOf<SituationCardItem?>(null) }
    var editingCard by remember { mutableStateOf<SituationCardItem?>(null) }
    var showAddDialog by remember { mutableStateOf(false) }

    // 画面側の最終フォールバックTTS（onSpeakが未指定 or 失敗時用）
    var ttsReady by remember { mutableStateOf(false) }
    val tts = remember {
        var engine: TextToSpeech? = null
        engine = TextToSpeech(context) { status ->
            if (status == TextToSpeech.SUCCESS) {
                engine?.language = Locale.TAIWAN
                ttsReady = true
            }
        }
        engine
    }

    var mediaPlayer by remember { mutableStateOf<MediaPlayer?>(null) }

    fun playCardVoice(card: SituationCardItem) {
        mediaPlayer?.release()
        mediaPlayer = null

        // 1. ユーザー録音があれば最優先で再生
        val path = card.audioFilePath
        if (!path.isNullOrBlank() && File(path).exists()) {
            try {
                mediaPlayer = MediaPlayer().apply {
                    setDataSource(path)
                    prepare()
                    start()
                    setOnCompletionListener {
                        it.release()
                        mediaPlayer = null
                    }
                }
                return
            } catch (_: Exception) {
                // 録音再生失敗時は次へフォールバック
            }
        }

        // 2. GoFreeApp側のTTS優先再生（TtsHelper経由）
        if (onSpeak != null) {
            onSpeak(card.title)
            return
        }

        // 3. rawリソースフォールバック
        val rawName = audioKeyByText[card.title]
        if (rawName != null && onPlayRawByName?.invoke(rawName) == true) {
            return
        }

        // 4. 画面側TTSフォールバック
        if (ttsReady) {
            tts.speak(card.title, TextToSpeech.QUEUE_FLUSH, null, card.id)
        }
    }

    fun triggerCard(card: SituationCardItem) {
        activeCard = card
        playCardVoice(card)
    }

    DisposableEffect(Unit) {
        onDispose {
            mediaPlayer?.release()
            tts.stop()
            tts.shutdown()
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(12.dp)
    ) {
        Text(
            text = if (antiMistouchEnabled) {
                "情境圖卡（長按 ${longPressMs}ms 觸發）"
            } else {
                "情境圖卡"
            },
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold
        )
        Spacer(modifier = Modifier.height(8.dp))

        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            items(cards, key = { it.id }) { card ->
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(160.dp)
                        .combinedClickable(
                            onClick = {
                                if (!antiMistouchEnabled) {
                                    triggerCard(card)
                                }
                            },
                            onLongClick = {
                                if (antiMistouchEnabled) {
                                    triggerCard(card)
                                }
                            }
                        ),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Top
                    ) {
                        if (!card.imageUri.isNullOrBlank()) {
                            AsyncImage(
                                model = Uri.parse(card.imageUri),
                                contentDescription = card.title,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(80.dp)
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(80.dp)
                                    .background(
                                        MaterialTheme.colorScheme.surfaceVariant,
                                        RoundedCornerShape(12.dp)
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = card.title.take(2),
                                    fontSize = 24.sp,
                                    fontWeight = FontWeight.Bold,
                                    lineHeight = 28.sp
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = card.title,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            lineHeight = 20.sp,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (!card.category.isNullOrBlank()) {
                            Spacer(modifier = Modifier.height(1.dp))
                            Text(
                                text = card.category,
                                fontSize = 11.sp,
                                lineHeight = 14.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            // リスト末尾の「＋」追加カード（防誤觸ON時は長押し、OFF時はタップで開く）
            item(key = "add_card") {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(160.dp)
                        .combinedClickable(
                            onClick = {
                                if (!antiMistouchEnabled) {
                                    showAddDialog = true
                                }
                            },
                            onLongClick = {
                                if (antiMistouchEnabled) {
                                    showAddDialog = true
                                }
                            }
                        ),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer
                    )
                ) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("＋", fontSize = 36.sp, fontWeight = FontWeight.Bold)
                            Text("新增圖卡", fontSize = 14.sp)
                        }
                    }
                }
            }
        }
    }

    // 拡大表示モーダル
    activeCard?.let { card ->
        ModalBottomSheet(onDismissRequest = { activeCard = null }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(modifier = Modifier.fillMaxWidth()) {
                    Surface(
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .size(48.dp)
                            .clip(CircleShape)
                            .clickable { activeCard = null },
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceVariant
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = "✕",
                                fontSize = 22.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                if (!card.imageUri.isNullOrBlank()) {
                    AsyncImage(
                        model = Uri.parse(card.imageUri),
                        contentDescription = card.title,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(220.dp)
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                }
                Text(card.title, fontSize = 28.sp, fontWeight = FontWeight.Bold)
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = if (card.audioFilePath != null) "語音：已錄製" else "語音：文字朗讀",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(18.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally)
                ) {
                    Button(onClick = { playCardVoice(card) }) {
                        Text("再播一次")
                    }
                    OutlinedButton(
                        onClick = {
                            editingCard = card
                            activeCard = null
                        }
                    ) {
                        Text("編輯")
                    }
                    OutlinedButton(
                        onClick = {
                            mediaPlayer?.release()
                            mediaPlayer = null
                            card.audioFilePath?.let { path ->
                                val f = File(path)
                                if (f.exists() && f.parentFile == context.filesDir) {
                                    f.delete()
                                }
                            }
                            cards = cards.filterNot { it.id == card.id }
                            activeCard = null
                        },
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.error
                        )
                    ) {
                        Text("刪除")
                    }
                }
                Spacer(modifier = Modifier.height(24.dp))
            }
        }
    }

    // 「＋」から開く追加ダイアログ／「編輯」から開く編集ダイアログ
    if (showAddDialog || editingCard != null) {
        val target = editingCard
        AddSituationCardDialog(
            context = context,
            initialCard = target,
            onDismiss = {
                showAddDialog = false
                editingCard = null
            },
            onSave = { savedCard ->
                cards = if (target == null) {
                    cards + savedCard
                } else {
                    cards.map { if (it.id == savedCard.id) savedCard else it }
                }
                showAddDialog = false
                editingCard = null
            }
        )
    }
}

@Composable
private fun AddSituationCardDialog(
    context: Context,
    initialCard: SituationCardItem? = null,
    onDismiss: () -> Unit,
    onSave: (SituationCardItem) -> Unit
) {
    var title by remember(initialCard) { mutableStateOf(initialCard?.title ?: "") }
    var category by remember(initialCard) { mutableStateOf(initialCard?.category ?: "") }
    var imageUri by remember(initialCard) {
        mutableStateOf(initialCard?.imageUri?.let { Uri.parse(it) })
    }
    var audioPath by remember(initialCard) { mutableStateOf(initialCard?.audioFilePath) }
    var isRecording by remember { mutableStateOf(false) }
    var recorder by remember { mutableStateOf<MediaRecorder?>(null) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        imageUri = uri
    }

    fun startRecording() {
        val outFile = File(context.filesDir, "card_audio_${UUID.randomUUID()}.m4a")
        val mr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(context)
        } else {
            @Suppress("DEPRECATION")
            MediaRecorder()
        }
        try {
            mr.setAudioSource(MediaRecorder.AudioSource.MIC)
            mr.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            mr.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            mr.setOutputFile(outFile.absolutePath)
            mr.prepare()
            mr.start()
            recorder = mr
            audioPath = outFile.absolutePath
            isRecording = true
            errorMsg = null
        } catch (_: Exception) {
            mr.release()
            errorMsg = "無法開始錄音"
        }
    }

    fun stopRecording() {
        try {
            recorder?.stop()
        } catch (_: Exception) {
        } finally {
            recorder?.release()
            recorder = null
            isRecording = false
        }
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startRecording() else errorMsg = "未授予麥克風權限"
    }

    DisposableEffect(Unit) {
        onDispose { stopRecording() }
    }

    AlertDialog(
        onDismissRequest = {
            stopRecording()
            onDismiss()
        },
        title = { Text(if (initialCard == null) "新增情境圖卡" else "編輯情境圖卡") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    singleLine = true,
                    label = { Text("卡片名稱（必填）") }
                )
                OutlinedTextField(
                    value = category,
                    onValueChange = { category = it },
                    singleLine = true,
                    label = { Text("分類（選填，可留空）") }
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { imagePicker.launch("image/*") }) {
                        Text(if (imageUri == null) "選圖片（選填）" else "已選圖片")
                    }
                    if (imageUri != null) {
                        TextButton(onClick = { imageUri = null }) { Text("清除") }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            if (isRecording) {
                                stopRecording()
                            } else {
                                val granted = ContextCompat.checkSelfPermission(
                                    context,
                                    Manifest.permission.RECORD_AUDIO
                                ) == PackageManager.PERMISSION_GRANTED
                                if (granted) startRecording()
                                else micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        }
                    ) {
                        Text(
                            when {
                                isRecording -> "停止錄音"
                                audioPath != null -> "重新錄音"
                                else -> "錄音（選填）"
                            }
                        )
                    }
                    if (audioPath != null && !isRecording) {
                        TextButton(onClick = { audioPath = null }) { Text("移除") }
                    }
                }
                if (errorMsg != null) {
                    Text(errorMsg!!, color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val trimmed = title.trim()
                    if (trimmed.isEmpty()) {
                        errorMsg = "請輸入卡片名稱"
                        return@Button
                    }
                    stopRecording()
                    onSave(
                        SituationCardItem(
                            id = initialCard?.id ?: UUID.randomUUID().toString(),
                            title = trimmed,
                            category = category.trim().ifBlank { null },
                            imageUri = imageUri?.toString(),
                            audioFilePath = audioPath
                        )
                    )
                }
            ) {
                Text("儲存")
            }
        },
        dismissButton = {
            TextButton(
                onClick = {
                    stopRecording()
                    onDismiss()
                }
            ) {
                Text("取消")
            }
        }
    )
}