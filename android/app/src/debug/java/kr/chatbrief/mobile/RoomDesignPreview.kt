package kr.chatbrief.mobile

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.time.ZonedDateTime

/** Shareable design reference. Only fixed example data is rendered. */
class RoomDesignPreview : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val title="독서 모임"
        val lines=listOf(
            Triple("OTHER","다음 모임은 토요일 오후가 어떠세요?", "2026-12-09T18:20"),
            Triple("ME","좋아요. 저는 두 시부터 가능해요.", "2026-12-09T18:24"),
            Triple("OTHER","그럼 토요일 두 시에 만나요.", "2026-12-10T09:12"),
            Triple("ME","네! 읽고 싶은 책 한 권 가져갈게요.", "2026-12-10T09:16"),
            Triple("OTHER","좋아요. 모임 때 봐요!", "2026-12-10T09:18")
        ).mapIndexed { index,(side,body,time) ->
            val stamp=ZonedDateTime.parse(time+":00+09:00[Asia/Seoul]").toInstant().toEpochMilli()
            LocalMessage(index.toLong(),"demo",body,side,stamp,stamp,if(side=="ME") null else "참여자")
        }.reversed()
        setContent {
            var opened by remember { mutableStateOf(intent.getBooleanExtra("thread",false)) }
            BackHandler(enabled=opened) { opened=false }
            MaterialTheme(colorScheme=lightColorScheme(primary=Leaf,background=Mist)) {
                Box(Modifier.fillMaxSize().background(Mist).systemBarsPadding()) {
                if(opened) RoomThread(title,lines,back={opened=false},reset={opened=false})
                else Column(Modifier.fillMaxSize().background(Mist).padding(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                    BrandHeading("대화방","12월 10일 목요일")
                    RoomRow(title,lines.first().text) { opened=true }
                }
                }
            }
        }
    }
}
