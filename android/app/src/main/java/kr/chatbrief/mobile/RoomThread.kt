package kr.chatbrief.mobile

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale

private val threadDate = DateTimeFormatter.ofPattern("yyyy년 M월 d일 EEEE", Locale.KOREAN).withZone(SEOUL)
private fun LocalMessage.dateLabel() = (occurredAt ?: screenDayStart)?.let { threadDate.format(Instant.ofEpochMilli(it)) } ?: dateRangeLabel(estimatedStart?.let(::dayOf), estimatedEnd?.let(::dayOf))

@Composable
internal fun RoomRow(title: String, detail: String, onOpen: () -> Unit) {
    Surface(shape=RoundedCornerShape(20.dp), color=Color.White) {
        Row(Modifier.fillMaxWidth().clickable(onClick=onOpen).padding(16.dp),verticalAlignment=Alignment.CenterVertically) {
            RoomAvatar(title)
            Column(Modifier.weight(1f).padding(horizontal=14.dp)) {
                Text(title,fontWeight=FontWeight.Bold,color=Ink,maxLines=1,overflow=TextOverflow.Ellipsis)
                if (detail.isNotBlank()) Text(detail,color=Leaf,style=MaterialTheme.typography.bodySmall,maxLines=1,overflow=TextOverflow.Ellipsis)
            }
            Text("›",color=Leaf,fontSize=24.sp)
        }
    }
}

@Composable
private fun RoomAvatar(name: String) {
    Box(Modifier.size(42.dp).background(Color(0xFFE1F3CA),RoundedCornerShape(15.dp)),contentAlignment=Alignment.Center) {
        Text(name.take(1),fontWeight=FontWeight.Bold,color=Leaf,fontSize=19.sp)
    }
}

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
internal fun RoomThread(title: String, messages: List<LocalMessage>, back: () -> Unit, reset: () -> Unit) {
    var confirming by remember { mutableStateOf(false) }
    if (confirming) AlertDialog(onDismissRequest={confirming=false},
        title={ Text("이 방의 기록을 비울까요?") },
        text={ Text("‘$title’의 저장 기록을 지웁니다. 연결된 파일도 다음 동기화 때 갱신됩니다. 카톡방을 다시 열면 보이는 대화부터 수집합니다.") },
        confirmButton={ TextButton(onClick={confirming=false;reset()}) { Text("이 방 기록 지우기") } },
        dismissButton={ TextButton(onClick={confirming=false}) { Text("취소") } })
    Column(Modifier.fillMaxSize().background(Mist).semantics { testTagsAsResourceId=true }) {
        Surface(color=Color.White) {
            Row(Modifier.fillMaxWidth().padding(horizontal=8.dp,vertical=8.dp),verticalAlignment=Alignment.CenterVertically) {
                TextButton(onClick=back) { Text("‹ 목록",color=Leaf) }
                RoomAvatar(title)
                Column(Modifier.weight(1f).padding(start=12.dp)) {
                    Text(title,fontWeight=FontWeight.Bold,color=Ink,maxLines=1,overflow=TextOverflow.Ellipsis)
                    Text("보관된 메시지 ${messages.size}건",color=Leaf,style=MaterialTheme.typography.labelMedium)
                }
                TextButton(onClick={confirming=true},enabled=messages.isNotEmpty()) { Text("기록 비우기") }
            }
        }
        if (messages.isEmpty()) Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center) { Text("보관된 메시지가 없어요.",color=Leaf) }
        LazyColumn(reverseLayout=true,contentPadding=PaddingValues(horizontal=16.dp,vertical=18.dp),
            verticalArrangement=Arrangement.spacedBy(10.dp,Alignment.Bottom)) {
            itemsIndexed(messages,key={_,m->m.id}) { index,m ->
                val mine=m.speaker=="ME"
                Column(Modifier.fillMaxWidth()) {
                    if (messages.getOrNull(index+1)?.dateLabel()!=m.dateLabel()) {
                        Surface(Modifier.align(Alignment.CenterHorizontally).padding(vertical=10.dp),shape=CircleShape,color=Color(0xFFE4EAE2)) {
                            Text(m.dateLabel(),Modifier.padding(horizontal=14.dp,vertical=5.dp),color=Ink,style=MaterialTheme.typography.labelMedium)
                        }
                    }
                    Column(Modifier.align(if(mine) Alignment.End else Alignment.Start).fillMaxWidth(.82f),
                        horizontalAlignment=if(mine) Alignment.End else Alignment.Start) {
                        Text(if(mine) "나" else m.senderName ?: if(m.speaker=="OTHER") "참여자" else "발신자 미확인",color=Leaf,style=MaterialTheme.typography.labelMedium)
                        Surface(color=if(mine) Lime else Color.White,shape=RoundedCornerShape(
                            topStart=if(mine) 18.dp else 4.dp,topEnd=if(mine) 4.dp else 18.dp,bottomStart=18.dp,bottomEnd=18.dp)) {
                            Text(m.text,Modifier.testTag(when(m.speaker) { "ME" -> "sent_message_body"; "OTHER" -> "received_message_body"; else -> "unknown_message_body" }).padding(horizontal=14.dp,vertical=10.dp),color=Ink,lineHeight=23.sp)
                        }
                        (m.messageClock() ?: m.clockRange())?.let { Text(it,color=Color(0xFF56645C),style=MaterialTheme.typography.labelSmall) }
                    }
                }
            }
        }
    }
}
