package com.christayza.pickuptaxi.ui.screens.staff

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.taxi.core.models.TripRecord
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.max

private data class DailyPoint(val label:String,val app:Int,val manual:Int)
private val AppGreen=Color(0xFF00C853)
private val ManualRed=Color(0xFFFF3D3D)
private val ChartBg=Color(0xFF101214)

private fun dailyPoints(trips:List<TripRecord>):List<DailyPoint>{
    val base=Calendar.getInstance().apply{set(Calendar.HOUR_OF_DAY,0);set(Calendar.MINUTE,0);set(Calendar.SECOND,0);set(Calendar.MILLISECOND,0)}
    val fmt=SimpleDateFormat("MM/dd",Locale.getDefault())
    return (6 downTo 0).map{ago->
        val start=(base.clone() as Calendar).apply{add(Calendar.DAY_OF_YEAR,-ago)}
        val end=(start.clone() as Calendar).apply{add(Calendar.DAY_OF_YEAR,1)}.timeInMillis
        var app=0; var manual=0
        trips.forEach{t-> if(t.timestamp>=start.timeInMillis && t.timestamp<end){if(t.isManualTrip) manual++ else app++} }
        DailyPoint(fmt.format(Date(start.timeInMillis)),app,manual)
    }
}

@Composable
internal fun StaffDailyOrderTypeChart(trips:List<TripRecord>,isEnglishMode:Boolean){
    val points=remember(trips){dailyPoints(trips)}
    val appTotal=points.sumOf{it.app}; val manualTotal=points.sumOf{it.manual}
    val maxValue=max(1,points.maxOfOrNull{max(it.app,it.manual)}?:1)
    Card(modifier=Modifier.fillMaxWidth(),colors=CardDefaults.cardColors(containerColor=ChartBg),elevation=CardDefaults.cardElevation(3.dp),shape=RoundedCornerShape(16.dp)){
        Column(Modifier.padding(16.dp)){
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically){
                Column{
                    Text(if(isEnglishMode) "7-Day Order Trend" else "၇ ရက် Order အခြေအနေ",color=Color.White,fontWeight=FontWeight.Bold,fontSize=16.sp)
                    Text(if(isEnglishMode) "Completed trips by day" else "နေ့အလိုက် ပြီးဆုံးခရီးစဉ်",color=Color.White.copy(alpha=.56f),fontSize=11.sp)
                }
                Text("MAX $maxValue",color=Color.White.copy(alpha=.52f),fontSize=10.sp)
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement=Arrangement.spacedBy(16.dp)){
                Row(verticalAlignment=Alignment.CenterVertically){Box(Modifier.size(8.dp).background(AppGreen,RoundedCornerShape(50)));Text("  App Order  $appTotal",color=AppGreen,fontWeight=FontWeight.SemiBold,fontSize=12.sp)}
                Row(verticalAlignment=Alignment.CenterVertically){Box(Modifier.size(8.dp).background(ManualRed,RoundedCornerShape(50)));Text(if(isEnglishMode) "  Manual  $manualTotal" else "  လက်တား  $manualTotal",color=ManualRed,fontWeight=FontWeight.SemiBold,fontSize=12.sp)}
            }
            Spacer(Modifier.height(12.dp))
            Canvas(Modifier.fillMaxWidth().height(190.dp)){
                val l=4.dp.toPx(); val r=size.width-4.dp.toPx(); val t=6.dp.toPx(); val b=size.height-6.dp.toPx(); val w=(r-l).coerceAtLeast(1f); val h=(b-t).coerceAtLeast(1f)
                repeat(5){g->val y=t+h*(g/4f);drawLine(Color.White.copy(alpha=.08f),Offset(l,y),Offset(r,y),1.dp.toPx())}
                fun x(i:Int)=if(points.size<=1)l else l+w*i.toFloat()/(points.size-1).toFloat()
                fun y(v:Int)=b-h*v.toFloat()/maxValue.toFloat()
                fun series(values:List<Int>,c:Color){
                    if(values.isEmpty())return
                    val line=Path();val fill=Path()
                    values.forEachIndexed{i,v->val px=x(i);val py=y(v);if(i==0){line.moveTo(px,py);fill.moveTo(px,b);fill.lineTo(px,py)}else{line.lineTo(px,py);fill.lineTo(px,py)}}
                    fill.lineTo(x(values.lastIndex),b);fill.close();drawPath(fill,c.copy(alpha=.08f));drawPath(line,c,style=Stroke(3.dp.toPx(),cap=StrokeCap.Round))
                    values.forEachIndexed{i,v->drawCircle(ChartBg,4.5.dp.toPx(),Offset(x(i),y(v)));drawCircle(c,2.8.dp.toPx(),Offset(x(i),y(v)))}
                }
                series(points.map{it.app},AppGreen);series(points.map{it.manual},ManualRed)
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){points.forEach{Text(it.label,color=Color.White.copy(alpha=.52f),fontSize=9.sp)}}
            Spacer(Modifier.height(8.dp));val today=points.lastOrNull()
            Text(if(isEnglishMode) "Today • App ${today?.app?:0}  Manual ${today?.manual?:0}" else "ယနေ့ • App Order ${today?.app?:0}  လက်တား ${today?.manual?:0}",color=Color.White.copy(alpha=.74f),fontSize=11.sp,fontWeight=FontWeight.Medium)
        }
    }
}
