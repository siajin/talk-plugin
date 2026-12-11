package kr.chatbrief.mobile

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun CapturePanel(activity: MainActivity, owner: String, rooms: List<LocalRoom>, update: Int, refresh: () -> Unit) {
    var title by remember(owner) { mutableStateOf("") }
    var message by remember(owner) { mutableStateOf("") }
    var manual by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val access = remember(activity,update) { activity.getSystemService(android.view.accessibility.AccessibilityManager::class.java)
        .getEnabledAccessibilityServiceList(android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
        .any { it.resolveInfo.serviceInfo.packageName == activity.packageName } }
    val notices = remember(activity, update) {
        if (android.os.Build.VERSION.SDK_INT >= 27) {
            activity.getSystemService(android.app.NotificationManager::class.java)
                .isNotificationListenerAccessGranted(android.content.ComponentName(activity, KakaoNotices::class.java))
        } else {
            activity.packageName in androidx.core.app.NotificationManagerCompat.getEnabledListenerPackages(activity)
        }
    }
    fun settings(action: String) {
        try { activity.startActivity(android.content.Intent(action)) }
        catch (_: android.content.ActivityNotFoundException) { message = "기기 설정에서 해당 권한을 열어 주세요." }
    }
    val all = CaptureCore.allRooms()
    val activeRooms = rooms.count { it.live && it.enabled && !it.conflict }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        CaptureStatus(all || activeRooms > 0, notices, access, all)
        Panel {
            SettingTitle("보관할 대화방")
            LabeledSwitch("모든 카톡방 보관", "새로 생긴 방도 자동으로 포함해요.", all) { on ->
                if (Connection.owner.isBlank()) Connection.startOffline()
                CaptureCore.setAllRooms(on)
                refresh()
            }
            if (!all) {
                HorizontalDivider(color=Mist)
                Disclosure("특정 방만 직접 등록", manual, { manual = !manual })
            }
            if (!all && manual) {
                OutlinedTextField(title, { title = it }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("카톡에 표시되는 정확한 방 이름") })
                Text("같은 이름의 방이 있다면 카톡에서 먼저 이름을 구분해 주세요.", color=Muted,style=MaterialTheme.typography.bodySmall)
                Button(enabled = title.isNotBlank(), onClick = {
                    val requested = title
                    if(Connection.owner.isBlank()) Connection.startOffline()
                    val subject=Connection.owner
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) { CaptureCore.registerLiveRoom(requested,subject) }
                            title = ""
                            message = "등록했습니다."
                            refresh()
                        } catch (e: IllegalArgumentException) { message = e.message.orEmpty() }
                    }
                }) { Text("이 방 보관 시작") }
            }
            if (message.isNotBlank()) Text(message, color=Leaf)
        }
        Panel {
            SettingTitle("카톡 읽기 권한")
            PermissionRow(true, notices) { settings(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS) }
            HorizontalDivider(color=Mist)
            PermissionRow(false, access) { settings(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS) }
        }
    }
}

@Composable
internal fun SourceCard(
    activity: MainActivity,
    room: LocalRoom,
    refresh: () -> Unit,
    showOriginals: () -> Unit,
) {
    var viewing by remember(room.id) { mutableStateOf(false) }
    var removing by remember(room.id) { mutableStateOf(false) }
    var editing by remember(room.id) { mutableStateOf(false) }
    var alias by remember(room.id,room.alias,room.hasAlias) { mutableStateOf(if(room.hasAlias) room.alias else "") }
    val scope = rememberCoroutineScope()
    Panel {
        Text(
            room.alias,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        if (room.live && !room.conflict) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("이 방 자동 보관", Modifier.weight(1f))
                Switch(checked = room.enabled, onCheckedChange = {
                    CaptureCore.setEnabled(room.id,it)
                    refresh()
                })
            }
        } else Text(if (room.conflict) "같은 제목의 다른 방을 감지해 보관을 중지했습니다. 카톡방 제목을 구분해 새로 등록하세요." else "이전에 가져온 기록")
        TextButton(onClick={editing=!editing}) { Text("피클에 표시할 방 별칭") }
        if(editing) {
            OutlinedTextField(alias,{if(it.length<=40) alias=it},singleLine=true,label={Text("방 별칭")},placeholder={Text(if(CaptureCore.showPickleRoomTitles()) "카톡방 이름 사용" else room.automaticLabel())})
            Text("비우면 자동 표시됩니다. 별칭도 기기에서 개인정보를 가립니다.",style=MaterialTheme.typography.bodySmall)
            TextButton(onClick={CaptureCore.setRoomAlias(Connection.owner,room.id,alias);editing=false;refresh()}) { Text("별칭 저장") }
        }
        TextButton(onClick = showOriginals) { Text("기기 원문 보기") }
        Row {
            TextButton(onClick = { viewing = true }) { Text("공유 항목 미리보기") }
            TextButton(onClick = { removing = true }) { Text("기기에서 삭제") }
        }
    }
    if (viewing) SharingDialog(room.id) { viewing=false }
    if (removing)
        AlertDialog(
            onDismissRequest = { removing = false },
            title = { Text("보관한 대화 삭제") },
            text = {
                Text(
                    "이 기기에 보관한 방의 대화 기록을 지웁니다. 피클 목록은 다음 동기화 때 갱신됩니다."
                )
            },
            dismissButton = { TextButton(onClick = { removing = false }) { Text("취소") } },
            confirmButton = {
                TextButton(
                    onClick = {
                        removing = false
                        scope.launch {
                            withContext(Dispatchers.IO) { CaptureCore.deleteLocalRoom(room.id) }
                            refresh()
                        }
                    }
                ) {
                    Text("삭제")
                }
            },
        )
}

@Composable
private fun SharingDialog(roomId: String, close: () -> Unit) {
    var preview by remember(roomId) { mutableStateOf<List<MaskedMessage>?>(null) }
    var failed by remember(roomId) { mutableStateOf(false) }
    val owner = Connection.owner
    LaunchedEffect(roomId, owner) {
        try {
            preview = withContext(Dispatchers.IO) { CaptureCore.maskedTranscript(owner,roomId) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        }
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Drive에 저장될 내용") },
        text = {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    Text(
                        "선택한 방에서 기기 내 가림 처리를 거친 내용입니다. 자동 가림은 이름이나 사적인 사정을 놓칠 수 있습니다."
                    )
                }
                if (failed) item { Text("가림 처리에 실패했습니다. 자동 공유를 시작할 수 없습니다.") }
                else if (preview == null) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                else {
                    val visible = preview.orEmpty()
                    if (visible.isEmpty()) item { Text("공유할 대화가 없습니다.") }
                    items(visible) { message -> Text(message.text) }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = close) { Text("닫기") }
        },
    )
}

