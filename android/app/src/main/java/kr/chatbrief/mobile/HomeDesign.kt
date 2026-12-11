package kr.chatbrief.mobile

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal val Ink = Color(0xFF19251F)
internal val Leaf = Color(0xFF166443)
internal val Mist = Color(0xFFF6F8F5)
internal val Lime = Color(0xFFC9F780)

@Composable
internal fun BrandHeading(title: String, date: String?) {
    Column(Modifier.fillMaxWidth().padding(top=10.dp,bottom=6.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically) {
            Box(Modifier.size(26.dp).clip(RoundedCornerShape(8.dp)).background(Ink),contentAlignment=Alignment.Center) {
                Canvas(Modifier.size(15.dp)) {
                    drawRoundRect(Lime, size=Size(size.width,size.height*.77f),cornerRadius=CornerRadius(4.dp.toPx()))
                    drawPath(Path().apply { moveTo(size.width*.18f,size.height*.6f);lineTo(size.width*.18f,size.height);lineTo(size.width*.52f,size.height*.68f);close() },Lime)
                }
            }
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.app_name),fontWeight=FontWeight.Bold,color=Ink)
            Spacer(Modifier.weight(1f))
            if (date != null) Text(date,style=MaterialTheme.typography.labelLarge,color=Leaf)
        }
        Spacer(Modifier.height(18.dp))
        Text(title,fontSize=32.sp,lineHeight=40.sp,fontWeight=FontWeight.ExtraBold,color=Ink)
    }
}

@Composable
internal fun ReceivedHero(count: Int,roomCount: Int) {
    Surface(color=Lime,shape=RoundedCornerShape(28.dp),modifier=Modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal=24.dp,vertical=24.dp),verticalAlignment=Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("오늘 받은 카톡",fontWeight=FontWeight.SemiBold,color=Ink)
                Row(verticalAlignment=Alignment.Bottom) {
                    Text(count.toString(),fontSize=56.sp,lineHeight=62.sp,fontWeight=FontWeight.ExtraBold,color=Ink)
                    Text("건",Modifier.padding(start=4.dp,bottom=8.dp),fontWeight=FontWeight.Bold,color=Ink)
                }
                Spacer(Modifier.height(8.dp))
                Text("보관 중인 방 ${roomCount}개",style=MaterialTheme.typography.labelLarge,color=Ink)
            }
            Canvas(Modifier.size(92.dp)) {
                val w=size.width
                fun note(x: Float,y: Float,s: Float,color: Color) {
                    drawRoundRect(color,Offset(w*x,w*y),Size(w*s,w*s*.72f),CornerRadius(w*.12f))
                    drawPath(Path().apply {moveTo(w*(x+s*.19f),w*(y+s*.58f));lineTo(w*(x+s*.20f),w*(y+s*.91f));lineTo(w*(x+s*.53f),w*(y+s*.62f));close()},color)
                }
                rotate(12f) { note(.32f,.12f,.62f,Color.White) }
                rotate(-9f) {
                    note(.05f,.33f,.73f,Ink)
                    for(i in 0..2) drawCircle(Lime,w*.035f,Offset(w*(.25f+.15f*i),w*.57f))
                }
            }
        }
    }
}

@Composable
internal fun SettingLine(label: String,value: String,active: Boolean,onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick=onClick).padding(vertical=12.dp,horizontal=4.dp),
        verticalAlignment=Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).background(if(active) Leaf else Color(0xFF989F99),CircleShape))
        Spacer(Modifier.width(10.dp))
        Text(label,Modifier.weight(1f),fontWeight=FontWeight.SemiBold)
        Text(value,style=MaterialTheme.typography.bodyMedium,color=Leaf)
        Spacer(Modifier.width(7.dp))
        Text("›",color=Leaf)
    }
}
