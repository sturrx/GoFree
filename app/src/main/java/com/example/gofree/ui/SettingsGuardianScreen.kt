package com.example.gofree.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage

private enum class GuardianRole {
    USER,     // 使用者端
    GUARDIAN  // 保護者端
}

@Composable
fun SettingsGuardianScreen(
    antiMistouchEnabled: Boolean,
    onToggleAntiMistouch: (Boolean) -> Unit,
    selectedAvatarUri: Uri?,
    onSelectAvatarUri: (Uri?) -> Unit,
    trackedGuardianCode: String,
    onApplyGuardianCode: (String) -> String?, // 返り値: ステータスメッセージ
    onClearGuardianCode: () -> Unit,
    onOpenMapTab: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current

    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            val savedUri = AvatarStorage.saveAvatarFromUri(context, uri) ?: uri
            onSelectAvatarUri(savedUri)
        }
    }

    var role by remember { mutableStateOf(GuardianRole.USER) }
    var myGuardianCode by remember { mutableStateOf(GuardianStorage.loadOrCreateMyCode(context)) }
    var isSharingLocation by remember { mutableStateOf(GuardianStorage.isSharingEnabled(context)) }
    var inputCode by remember { mutableStateOf(trackedGuardianCode) }
    var statusMessage by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(trackedGuardianCode) {
        if (inputCode.isBlank() && trackedGuardianCode.isNotBlank()) {
            inputCode = trackedGuardianCode
        }
    }

    val guardianStatus = when {
        trackedGuardianCode.isBlank() -> "未連線"
        trackedGuardianCode == myGuardianCode && !isSharingLocation -> "已停止分享"
        else -> "模擬連線中（$trackedGuardianCode）"
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(
            text = "設定與守護",
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold
        )

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "個人行走頭像（目前位置圖示）",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "可將地圖上的目前位置圖示換成喜歡的圖片，提升外出時的安心感。",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    if (selectedAvatarUri != null) {
                        AsyncImage(
                            model = selectedAvatarUri,
                            contentDescription = "個人行走頭像",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(64.dp)
                                .clip(CircleShape)
                                .border(3.dp, Color.White, CircleShape)
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .size(64.dp)
                                .clip(CircleShape)
                                .background(Color(0x331E88E5))
                                .border(3.dp, Color.White, CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(28.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xFF1E88E5))
                            )
                        }
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { imagePicker.launch("image/*") }) {
                            Text("選擇圖片")
                        }
                        if (selectedAvatarUri != null) {
                            OutlinedButton(
                                onClick = {
                                    AvatarStorage.clearSavedAvatar(context)
                                    onSelectAvatarUri(null)
                                }
                            ) {
                                Text("恢復預設藍點")
                            }
                        }
                    }
                }
            }
        }

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "情境圖卡防誤觸",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "開啟後需長按 0.7 秒才會播放語音，避免誤觸。",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Switch(
                    checked = antiMistouchEnabled,
                    onCheckedChange = onToggleAntiMistouch
                )
            }
        }

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "保護者模式／守護代碼",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = role == GuardianRole.USER,
                        onClick = {
                            role = GuardianRole.USER
                            statusMessage = null
                        },
                        label = { Text("使用者端") }
                    )
                    FilterChip(
                        selected = role == GuardianRole.GUARDIAN,
                        onClick = {
                            role = GuardianRole.GUARDIAN
                            statusMessage = null
                        },
                        label = { Text("保護者端") }
                    )
                }

                if (role == GuardianRole.USER) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text("我的守護代碼", fontSize = 12.sp)
                            Text(
                                text = myGuardianCode,
                                fontSize = 24.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = {
                                        clipboardManager.setText(AnnotatedString(myGuardianCode))
                                        statusMessage = "已複製守護代碼：$myGuardianCode"
                                    }
                                ) {
                                    Text("複製")
                                }
                                OutlinedButton(
                                    onClick = {
                                        myGuardianCode = GuardianStorage.regenerateMyCode(context)
                                        statusMessage = "已重新產生代碼（舊代碼已失效）"
                                    }
                                ) {
                                    Text("重新產生代碼")
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("允許守護位置分享", fontSize = 14.sp)
                        Switch(
                            checked = isSharingLocation,
                            onCheckedChange = { enabled ->
                                isSharingLocation = enabled
                                GuardianStorage.setSharingEnabled(context, enabled)
                                statusMessage = if (enabled) {
                                    "已開啟位置分享（模擬）"
                                } else {
                                    "已暫停位置分享（守護端將無法查看）"
                                }
                            }
                        )
                    }
                } else {
                    OutlinedTextField(
                        value = inputCode,
                        onValueChange = { inputCode = it.uppercase() },
                        singleLine = true,
                        label = { Text("輸入守護代碼（例如：GF-8K3M）") },
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Button(
                            onClick = {
                                val normalized = inputCode.trim().uppercase()
                                if (normalized.isBlank()) {
                                    statusMessage = "請先輸入守護代碼"
                                } else {
                                    statusMessage = onApplyGuardianCode(normalized)
                                }
                            }
                        ) {
                            Text("查看定位")
                        }
                        OutlinedButton(onClick = onOpenMapTab) {
                            Text("前往地圖")
                        }
                        if (trackedGuardianCode.isNotBlank()) {
                            TextButton(
                                onClick = {
                                    inputCode = ""
                                    onClearGuardianCode()
                                    statusMessage = "已清除守護連線"
                                }
                            ) {
                                Text("解除")
                            }
                        }
                    }

                    AssistChip(
                        onClick = {},
                        label = { Text("狀態：$guardianStatus") }
                    )
                }

                statusMessage?.let {
                    Text(
                        text = it,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                Text(
                    text = "※ 守護代碼僅供授權對象使用；實際上線需搭配後端驗證、傳輸加密與撤銷機制。",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}