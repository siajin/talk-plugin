package kr.chatbrief.mobile

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Pine = Color(0xFF163F32)
internal val Muted = Color(0xFF52655B)
private val Wash = Color(0xFFEDF4EC)

@Composable
internal fun ConnectionSections(drive: Boolean, select: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Color(0xFFE7ECE6))
        .selectableGroup().padding(4.dp)) {
        listOf("카톡 수집", "Drive 연결").forEachIndexed { index, label ->
            val isDrive = index == 1
            val selected = drive == isDrive
            Box(Modifier.weight(1f).clip(RoundedCornerShape(12.dp))
                .background(if(selected) Color.White else Color.Transparent)
                .selectable(selected=selected,role=Role.Tab,onClick={select(isDrive)})
                .heightIn(min=48.dp).padding(6.dp), contentAlignment=Alignment.Center) {
                Text(label,color=if(selected) Ink else Muted,fontWeight=if(selected) FontWeight.Bold else FontWeight.Medium)
            }
        }
    }
}

@Composable
internal fun CaptureStatus(hasRooms: Boolean, notices: Boolean, access: Boolean, all: Boolean) {
    val collecting = hasRooms && (notices || access)
    val title = when {
        !hasRooms -> "보관할 방을 골라 주세요"
        !collecting -> "읽기 권한이 필요해요"
        else -> "카톡을 보관하고 있어요"
    }
    val detail = when {
        !hasRooms -> "모든 방을 한 번에 켜거나 원하는 방만 등록할 수 있어요."
        !collecting -> "아래에서 알림 읽기나 대화 화면 읽기를 켜 주세요."
        !access -> "새로 도착한 알림에서 대화를 읽고 있어요."
        !notices -> "카톡방을 열면 화면에 보이는 대화를 읽어요."
        all -> "모든 방에서 알림이 오거나 대화를 열면 이 휴대폰에 저장해요."
        else -> "선택한 방에서 알림이 오거나 대화를 열면 이 휴대폰에 저장해요."
    }
    Surface(shape = RoundedCornerShape(24.dp), color = Pine) {
        Column(Modifier.fillMaxWidth().padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(9.dp).background(if (collecting) Lime else Color(0xFFFFD098), CircleShape))
                Spacer(Modifier.width(8.dp))
                Text("휴대폰 보관", color = Color.White, style = MaterialTheme.typography.labelLarge)
            }
            Spacer(Modifier.height(12.dp))
            Text(title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 24.sp, lineHeight = 32.sp)
            Spacer(Modifier.height(5.dp))
            Text(detail, color = Color(0xFFD5E8DB), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
internal fun SettingTitle(title: String, caption: String? = null) {
    Text(title, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleLarge, color = Ink)
    if (caption != null) Text(caption, color = Muted, style = MaterialTheme.typography.bodyMedium)
}

@Composable
internal fun LabeledSwitch(title: String, description: String?, checked: Boolean, enabled: Boolean = true, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
        .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = change)
        .heightIn(min = 52.dp).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Ink, fontWeight = FontWeight.SemiBold)
            if (description != null) Text(description, color = Muted, style = MaterialTheme.typography.bodySmall)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
internal fun Disclosure(label: String, expanded: Boolean, onClick: () -> Unit, enabled: Boolean = true) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
        .semantics { stateDescription = if (expanded) "펼쳐짐" else "접힘" }
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), color = if (enabled) Leaf else Muted, fontWeight = FontWeight.SemiBold)
        Canvas(Modifier.padding(horizontal = 6.dp).size(16.dp)) {
            val y = if (expanded) .63f else .37f
            val path = Path().apply {
                moveTo(size.width*.15f,size.height*y)
                lineTo(size.width*.5f,size.height*(1-y))
                lineTo(size.width*.85f,size.height*y)
            }
            drawPath(path,Leaf,style = Stroke(2.dp.toPx()))
        }
    }
}

@Composable
internal fun PermissionRow(notification: Boolean, granted: Boolean, open: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = open)
        .heightIn(min = 66.dp).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(40.dp).background(Wash,RoundedCornerShape(13.dp)),contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(22.dp)) {
                val w = size.width
                val pen = Stroke(1.65.dp.toPx())
                if (notification) {
                    val bell = Path().apply {
                        moveTo(w*.18f,w*.72f); quadraticTo(w*.27f,w*.62f,w*.27f,w*.46f)
                        cubicTo(w*.27f,w*.13f,w*.73f,w*.13f,w*.73f,w*.46f)
                        quadraticTo(w*.73f,w*.62f,w*.82f,w*.72f); close()
                    }
                    drawPath(bell, Leaf, style = pen)
                    drawArc(Leaf,0f,180f,false,Offset(w*.39f,w*.72f),Size(w*.22f,w*.15f),style=pen)
                } else {
                    drawRoundRect(Leaf,Offset(w*.11f,w*.2f),Size(w*.78f,w*.57f),CornerRadius(w*.13f),style=pen)
                    for (i in 0..2) drawCircle(Leaf,w*.045f,Offset(w*(.33f+i*.17f),w*.49f))
                }
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(if (notification) "알림 읽기" else "대화 화면 읽기",color=Ink,fontWeight=FontWeight.SemiBold)
            Text(if (notification) "방을 열기 전에 온 메시지" else "방을 열었을 때 보이는 메시지",
                style=MaterialTheme.typography.bodySmall,color=Muted)
        }
        Spacer(Modifier.width(6.dp))
        Surface(color=if(granted) Wash else Lime,shape=CircleShape) {
            Text(if(granted) "허용됨" else "설정하기",Modifier.padding(horizontal=10.dp,vertical=5.dp),
                color=Pine,style=MaterialTheme.typography.labelMedium,fontWeight=FontWeight.Bold)
        }
    }
}
