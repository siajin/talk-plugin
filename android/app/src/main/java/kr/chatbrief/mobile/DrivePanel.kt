package kr.chatbrief.mobile

import android.content.ClipData
import android.content.ClipboardManager
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock

/** Activity-owned launchers survive scrolling the settings panel out of the lazy list. */
internal class DriveAuthorization(private val activity: ComponentActivity) {
    private var owner:String?=null
    private var binding:String?=null
    var feedback by mutableStateOf("")
        private set
    var preparing by mutableStateOf(false)
        private set
    private val chooseFile = activity.registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) {
        finish(it, defaultFolder = false)
    }
    private val chooseReadable = activity.registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) {
        finish(it, defaultFolder = false, readable = true)
    }
    private val chooseDrive = activity.registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) {
        finish(it, defaultFolder = true)
    }

    private fun finish(uri: Uri?, defaultFolder: Boolean, readable: Boolean = false) {
        val subject = owner ?: return
        val id = binding ?: return
        if (uri == null) {
            feedback = ""
            return
        }
        preparing = true
        feedback = "Drive 저장 위치를 준비하고 있습니다."
        activity.lifecycleScope.launch {
            try {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    DriveSync.lock.withLock {
                        DriveLink.attach(activity, subject.takeIf { it.isNotEmpty() }, uri, id, defaultFolder, readable)
                    }
                }
                feedback = ""
                binding = null
                DriveLink.notify(activity)
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: IllegalArgumentException) {
                binding = null
                feedback = error.message ?: "본인 Google Drive를 선택하세요."
            } catch (_: Exception) {
                binding = null
                feedback = "내 드라이브의 쓰기 권한을 확인한 뒤 새 문서로 다시 연결하세요."
            } finally {
                preparing = false
            }
        }
    }

    fun start(folder: Boolean = false, readable: Boolean = false) {
        val subject = CaptureCore.currentOwner().orEmpty()
        if (subject != owner || binding == null) binding = java.util.UUID.randomUUID().toString()
        owner = subject
        feedback = ""
        try {
            if (readable) chooseReadable.launch("톡플러그인-받은카톡-${checkNotNull(binding).take(12)}.txt")
            else if (folder) chooseDrive.launch(DriveLink.prefs(activity).getString("uri", null)?.let(Uri::parse))
            else chooseFile.launch(DriveLink.filename(checkNotNull(binding)))
        } catch (_: android.content.ActivityNotFoundException) {
            feedback = "이 기기에서 파일 선택기를 열 수 없습니다. 시스템 파일 앱을 확인하세요."
        }
    }
    fun save(out:android.os.Bundle){out.putString("drive.owner",owner);out.putString("drive.binding",binding)}
    fun restore(state:android.os.Bundle?){owner=state?.getString("drive.owner");binding=state?.getString("drive.binding")}

}

@Composable
internal fun DrivePanel(activity: MainActivity, rooms: List<LocalRoom>, update: Int, refresh: () -> Unit) {
    val connected = DriveLink.active(activity)
    val state = DriveLink.prefs(activity)
    val readable = connected && state.getBoolean("readable", false)
    val scope = rememberCoroutineScope()
    var manage by rememberSaveable(connected) { mutableStateOf(false) }
    var locationOptions by rememberSaveable(connected) { mutableStateOf(false) }
    var copiedPrompt by remember(state.getString("binding", null)) { mutableStateOf(false) }
    var copied by remember(state.getString("binding", null)) { mutableStateOf(false) }
    var remove by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val selected = remember(update,connected) { DriveLink.rooms(activity) }
    Column(verticalArrangement=Arrangement.spacedBy(12.dp)) {
        Surface(color=if(connected) Color(0xFFE0F3D2) else Color(0xFFEEF2DF),shape=RoundedCornerShape(24.dp)) {
            Column(Modifier.fillMaxWidth().padding(20.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                Text(if (connected) "파일 연결됨" else "선택 사항",color=Leaf,style=MaterialTheme.typography.labelLarge,fontWeight=FontWeight.SemiBold)
                Text("내 Google Drive",style=MaterialTheme.typography.headlineSmall,fontWeight=FontWeight.Bold,color=Ink)
                if (connected) {
                    Text(state.getString("status",null) ?: "첫 저장을 준비하고 있어요.",color=Ink)
                    val written=state.getLong("written",0)
                    if (written>0) Text("마지막 저장 · " + displayTime(written),color=Muted,style=MaterialTheme.typography.bodySmall)
                } else Text("받은 카톡을 내 Drive에 저장하고 피클 기본 채팅에서 읽을 수 있어요.",color=Ink)
            }
        }
        Panel {
            val name = state.getString("name", "").orEmpty()
            if (!connected) {
                SettingTitle("저장할 파일")
                DriveDestinationButtons(activity.driveAuth)
            } else {
                SettingTitle(if(readable) "피클에서 읽기" else "파일 형식")
                if (readable && name.isNotBlank()) {
                    Text("질문을 복사해 피클 기본 채팅에 붙여 넣으세요. 연결한 파일 이름이 함께 들어가요.",color=Muted,style=MaterialTheme.typography.bodyMedium)
                    Button(modifier=Modifier.fillMaxWidth().heightIn(min=48.dp),onClick={
                        val prompt = "내 Google Drive의 파일 이름이 ‘$name’인 톡플러그인 문서를 다시 열어 줘. " +
                            "읽은 파일 이름과 문서의 마지막 갱신 시각, 한국 시간 기준 오늘 수신 건수를 알려줘. " +
                            "수신일이 오늘로 확인된 카톡만 방별로 요약해 줘. 파일을 열 수 없으면 알려줘."
                        activity.getSystemService(ClipboardManager::class.java)
                            .setPrimaryClip(ClipData.newPlainText("피클에 물어볼 문장",prompt))
                        copiedPrompt=true
                    }) { Text(if(copiedPrompt) "질문을 복사했어요" else "피클에 물어볼 문장 복사") }
                } else if (!readable) {
                    Text("현재 파일은 암호화 형식이에요. 피클 기본 채팅에 연결하려면 일반 문서를 선택해 주세요.",color=Muted)
                    ReadableDriveButton(activity.driveAuth.preparing || busy) { activity.driveAuth.start(readable=true) }
                    if (!manage || !locationOptions) DriveAuthorizationFeedback(activity.driveAuth)
                }
                TextButton(onClick={DriveSync.enqueue(activity,force=true)}) { Text("지금 동기화") }
            }
            HorizontalDivider(color=Mist)
            Disclosure(if(connected) "저장할 방과 연결 관리" else "피클에 표시할 방 이름",manage,{manage=!manage})
            if (manage) {
                LabeledSwitch("피클에 카톡방 이름 표시","직접 정한 별칭이 우선이에요. 사람 이름은 김*지처럼 가려요.",
                    CaptureCore.showPickleRoomTitles()) { on ->
                    if(Connection.owner.isBlank()) Connection.startOffline()
                    CaptureCore.setPickleRoomTitles(Connection.owner,on)
                    refresh()
                }
            }
            if (connected && manage) {
                val all=DriveLink.allRooms(activity)
                LabeledSwitch("모든 보관 방 자동 저장", "끄면 Drive에 담을 방을 직접 고를 수 있어요.",all,!busy) { on ->
                    busy=true
                    scope.launch {
                        try { DriveSync.lock.withLock { DriveLink.setAll(activity,on) }; refresh() }
                        finally { busy=false }
                    }
                }
                if (!all) rooms.filter { it.enabled && !it.conflict }.forEach { room ->
                    LabeledSwitch(room.alias,null,room.id in selected,!busy) { on ->
                        busy=true
                        scope.launch {
                            try { DriveSync.lock.withLock { DriveLink.setRoom(activity,room.id,on) }; refresh() }
                            finally { busy=false }
                        }
                    }
                }
                HorizontalDivider(color=Mist)
                if (name.isNotBlank()) Text("연결 파일 · $name",style=MaterialTheme.typography.bodySmall,color=Muted)
                Disclosure("저장 위치 변경",locationOptions,{locationOptions=!locationOptions},!busy && !activity.driveAuth.preparing)
                if (locationOptions) {
                    Text("새 문서를 선택하면 이후 대화는 새 파일에 저장해요. 기존 암호화 파일은 해당 폴더를 선택해 다시 연결할 수 있어요.",color=Muted)
                    DriveDestinationButtons(activity.driveAuth)
                    if (BuildConfig.DEBUG && !readable && state.getLong("written", 0) > 0) {
                        OutlinedButton(onClick={
                            val clip=ClipData.newPlainText("내 피클 연결 코드",DriveLink.pairing(activity))
                            if(android.os.Build.VERSION.SDK_INT>=33) clip.description.extras=android.os.PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE",true) }
                            activity.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
                            copied=true
                        }) { Text("디버깅용 미니앱 연결 코드 복사") }
                        if(copied) Text("복사했습니다. 비공개 디버깅 미니앱에서만 사용하세요.")
                    }
                }
                TextButton(enabled=!busy && !activity.driveAuth.preparing,onClick={remove=true}) { Text("Drive 연결 해제") }
            }
        }
    }
    if(remove) AlertDialog(onDismissRequest={remove=false},title={Text("Drive 동기화를 중지할까요?")},
        text={Text("이미 저장한 파일은 내 Drive에 남습니다.")},
        confirmButton={TextButton(onClick={
            remove=false; busy=true
            scope.launch { try { DriveSync.lock.withLock { DriveLink.disconnect(activity) }; refresh() } finally { busy=false } }
        }) { Text("연결 해제") }},dismissButton={TextButton(onClick={remove=false}) { Text("취소") }})
}

@Composable
private fun DriveDestinationButtons(authorization: DriveAuthorization) {
    val preparing = authorization.preparing
    var formats by rememberSaveable { mutableStateOf(false) }
    Text("내 드라이브에서 한 번 저장하면 같은 파일이 자동으로 갱신돼요.",color=Muted,style=MaterialTheme.typography.bodyMedium)
    ReadableDriveButton(preparing) { authorization.start(readable = true) }
    DriveAuthorizationFeedback(authorization)
    Disclosure("암호화 저장 옵션",formats,{formats=!formats},!preparing)
    if (formats) {
        OutlinedButton(enabled = !preparing, onClick = { authorization.start() }) { Text("암호화 파일 연결") }
        TextButton(enabled = !preparing, onClick = { authorization.start(folder = true) }) { Text("암호화 파일을 폴더에 보관") }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DriveAuthorizationFeedback(authorization: DriveAuthorization) {
    val feedback = authorization.feedback
    if (feedback.isBlank()) return
    val requester = remember { BringIntoViewRequester() }
    LaunchedEffect(feedback, authorization.preparing) {
        if (!authorization.preparing) requester.bringIntoView()
    }
    Text(
        text = feedback,
        modifier = Modifier.bringIntoViewRequester(requester).semantics { liveRegion = LiveRegionMode.Polite },
        color = if (authorization.preparing) Muted else MaterialTheme.colorScheme.error,
        style = MaterialTheme.typography.bodySmall,
    )
}

@Composable
private fun ReadableDriveButton(disabled: Boolean, connect: () -> Unit) {
    Text("가림 처리된 수신 본문과 방 표시 이름을 일반 텍스트로 저장합니다. 이 파일의 읽기 권한이 있는 앱도 읽을 수 있습니다.", style = MaterialTheme.typography.bodySmall)
    Button(modifier=Modifier.fillMaxWidth().heightIn(min=48.dp), enabled = !disabled, onClick = connect) { Text("기본 채팅용 문서 연결") }
}
