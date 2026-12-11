package kr.chatbrief.mobile

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    internal val driveAuth = DriveAuthorization(this)
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        driveAuth.save(outState)
    }
    private var update by mutableIntStateOf(0)
    internal var connecting by mutableStateOf(false)
    internal var callbackStatus by mutableStateOf("")
    internal var returnToSettings by mutableIntStateOf(0)
    private val observer =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                update++
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        driveAuth.restore(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        ContextCompat.registerReceiver(
            this,
            observer,
            IntentFilter(packageName + ".CAPTURE_CHANGED"),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        setContent { BriefHome(this, update) { update++ } }
    }

    override fun onResume() {
        super.onResume()
        update++
    }

    override fun onDestroy() {
        unregisterReceiver(observer)
        super.onDestroy()
    }
}

private val paper = Mist
private val forest = Leaf
private val theme =
    lightColorScheme(
        primary = forest,
        onPrimary = Color.White,
        primaryContainer = Lime,
        onPrimaryContainer = Color(0xFF153E34),
        secondary = Color(0xFF746737),
        background = paper,
        surface = Color.White,
        surfaceVariant = Color(0xFFE8EBE3),
        onSurface = Color(0xFF202B25),
    )

internal fun displayTime(time: Long): String =
    Instant.ofEpochMilli(time)
        .atZone(ZoneId.systemDefault())
        .format(DateTimeFormatter.ofPattern("M월 d일 HH:mm", Locale.KOREAN))

@Composable
private fun BriefHome(activity: MainActivity, update: Int, refresh: () -> Unit) {
    var tab by rememberSaveable { mutableStateOf(0) }
    LaunchedEffect(activity.returnToSettings) { if (activity.returnToSettings > 0) tab = 2 }
    val scope = rememberCoroutineScope()
    var driveSection by rememberSaveable { mutableStateOf(false) }
    val todayScroll = rememberLazyListState()
    val roomScroll = rememberLazyListState()
    val captureScroll = rememberLazyListState()
    val driveScroll = rememberLazyListState()
    val scroll = when(tab) { 0 -> todayScroll; 1 -> roomScroll; else -> if(driveSection) driveScroll else captureScroll }
    val owner = Connection.owner
    var query by remember(owner) { mutableStateOf("") }
    var sourceFilter by rememberSaveable(owner) { mutableStateOf<String?>(null) }
    val showSource: (String) -> Unit = { roomId ->
        sourceFilter = roomId
        query = ""
        tab = 1
    }
    var rooms by remember(owner) { mutableStateOf(emptyList<LocalRoom>()) }
    var received by remember(owner) { mutableIntStateOf(0) }
    var roomSettings by rememberSaveable { mutableStateOf(false) }
    var found by remember(owner) { mutableStateOf(emptyList<LocalMessage>()) }
    var previews by remember(owner) { mutableStateOf(emptyMap<String,LocalMessage>()) }
    LaunchedEffect(update,owner,tab,sourceFilter) {
        if (owner.isNotEmpty() && tab==1 && sourceFilter==null) previews=withContext(Dispatchers.IO) { CaptureCore.roomPreviews() }
    }
    val today by produceState(initialValue=LocalDate.now(SEOUL).toString(),update) {
        while (true) {
            val date=LocalDate.now(SEOUL)
            value=date.toString()
            val midnight=date.plusDays(1).atStartOfDay(SEOUL).toInstant().toEpochMilli()
            delay((midnight-System.currentTimeMillis()).coerceAtLeast(1))
        }
    }
    LaunchedEffect(update, owner, today) {
        if (owner.isNotEmpty()) {
            val data =
                withContext(Dispatchers.IO) {
                    CaptureCore.purge()
                    CaptureCore.rooms() to CaptureCore.todayReceived()
                }
            rooms = data.first
            received = data.second
        }
    }
    LaunchedEffect(update, query, sourceFilter, owner, tab) {
        found = emptyList()
        if (owner.isNotEmpty() && tab == 1 && (query.isNotBlank() || sourceFilter != null)) {
            delay(180)
            found = withContext(Dispatchers.IO) { CaptureCore.search(query.trim(), sourceFilter) }
        }
    }
    MaterialTheme(colorScheme = theme, shapes=Shapes(
        small=RoundedCornerShape(12.dp),medium=RoundedCornerShape(18.dp),large=RoundedCornerShape(24.dp))) {
        Scaffold(
            containerColor = paper,
            bottomBar = {
                NavigationBar(containerColor = Color.White, tonalElevation=0.dp) {
                    listOf("오늘", "대화방", "수집·연결").forEachIndexed { idx, title ->
                        NavigationBarItem(
                            selected = tab == idx,
                            onClick = { if (tab == idx && tab == 2) scope.launch { scroll.animateScrollToItem(0) }; tab = idx },
                            icon = {
                                Icon(androidx.compose.ui.res.painterResource(listOf(R.drawable.ic_today,R.drawable.ic_find,R.drawable.ic_links)[idx]),null)
                            },
                            label = { Text(title) },
                            colors=NavigationBarItemDefaults.colors(indicatorColor=Lime,selectedIconColor=Ink,selectedTextColor=Ink),
                        )
                    }
                }
            },
        ) { inset ->
            if(tab==1 && sourceFilter!=null) {
                val closeRoom = { sourceFilter=null; query="" }
                BackHandler(onBack=closeRoom)
                Box(Modifier.fillMaxSize().padding(inset)) {
                    val roomId = requireNotNull(sourceFilter)
                    key(roomId) {
                        RoomThread(rooms.firstOrNull { it.id==roomId }?.alias ?: "대화방",found.filter { it.roomId==roomId },closeRoom) {
                            scope.launch { withContext(Dispatchers.IO) { CaptureCore.resetRoomHistory(owner,roomId) } }
                        }
                    }
                }
            } else
            LazyColumn(
                state = scroll,
                contentPadding =
                    PaddingValues(
                        start = 20.dp,
                        end = 20.dp,
                        top = inset.calculateTopPadding() + 20.dp,
                        bottom = inset.calculateBottomPadding() + 24.dp,
                    ),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                item {
                    BrandHeading(listOf("오늘의 대화","대화방","수집과 연결")[tab],
                        if (tab==2) null else LocalDate.now(SEOUL).format(DateTimeFormatter.ofPattern("M월 d일 E요일",Locale.KOREAN)))
                }
                when (tab) {
                    0 -> {
                        item { ReceivedHero(received,rooms.count { it.enabled }) }
                        item {
                            Panel {
                                Text("연결 상태",style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold)
                                val all=CaptureCore.allRooms()
                                SettingLine("카톡 보관",if(all) "모든 방" else if(rooms.any { it.enabled }) "선택한 방" else "시작하기",all || rooms.any { it.enabled }) { driveSection=false; tab=2 }
                                HorizontalDivider(color=Mist)
                                val linked=DriveLink.active(activity)
                                SettingLine("Google Drive",if(linked) DriveLink.prefs(activity).getString("status",null) ?: "준비 중" else "연결하기",linked) { driveSection=true; tab=2 }
                            }
                        }
                    }
                    1 -> {
                        item {
                            OutlinedTextField(
                                query,
                                { query = it },
                                Modifier.fillMaxWidth(),
                                singleLine = true,
                                label = { Text("최근 30일 · 보낸 사람 또는 내용") },
                            )
                        }
                        val matchingRooms=rooms.filter { query.isBlank() || it.alias.contains(query.trim(),ignoreCase=true) }
                            .sortedByDescending { previews[it.id]?.let { m -> m.orderTime() ?: m.estimatedEnd ?: m.estimatedStart ?: m.capturedAt } ?: 0L }
                        items(matchingRooms,key={it.id}) { room ->
                            RoomRow(room.alias,previews[room.id]?.text.orEmpty()) { showSource(room.id) }
                        }
                        if (query.isNotBlank() && found.isEmpty() && matchingRooms.isEmpty()) item { Text("일치하는 대화가 없습니다.") }
                        if (rooms.isEmpty() && query.isBlank()) item { Text("보관된 대화방이 없어요.") }
                        items(found) { msg ->
                            Panel {
                                Text(
                                    rooms.firstOrNull { it.id == msg.roomId }?.alias ?: "선택한 방",
                                    fontWeight = FontWeight.SemiBold,
                                    color = forest,
                                )
                                val senderLabel = msg.senderName ?: "보낸 사람 미확인"
                                Text(
                                    if (msg.speaker == "ME") "$senderLabel (나)" else senderLabel,
                                    fontWeight = FontWeight.SemiBold,
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                Text(msg.text)
                                Text(
                                    msg.occurredAt?.let(::displayTime) ?: listOfNotNull(
                                        msg.screenDayStart?.let(::dayOf) ?: dateRangeLabel(msg.estimatedStart?.let(::dayOf), msg.estimatedEnd?.let(::dayOf)),
                                        msg.messageClock() ?: msg.clockRange()).joinToString(" · "),
                                    style = MaterialTheme.typography.labelMedium,
                                )
                                TextButton(onClick={showSource(msg.roomId)}) { Text("대화방 열기") }
                            }
                        }
                    }
                    2 -> {
                        item { ConnectionSections(driveSection) { driveSection = it } }
                        if (driveSection) item(key="drive-panel") { DrivePanel(activity,rooms,update,refresh) }
                        else item(key="capture-panel") { CapturePanel(activity,owner,rooms,update,refresh) }
                        if (!driveSection && owner.isNotBlank()) {
                            if(rooms.isNotEmpty()) item { Panel {
                                Disclosure("방별 보관 설정 · ${rooms.size}개",roomSettings,{roomSettings=!roomSettings})
                            } }
                            if(roomSettings) items(rooms, key = { it.id }) { room ->
                                SourceCard(activity, room, refresh) { showSource(room.id) }
                            }
                        }
                    }
                }
            }
        }

    }
}

@Composable
internal fun Panel(content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp,Color(0xFFE4EAE3)),
        color = Color.White,
    ) {
        Column(
            Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            content = content,
        )
    }
}

