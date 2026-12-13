package com.ohassnmusa.ytdownload

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Link
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Background = Color(0xFF080C09)
private val SurfaceDark = Color(0xFF151E18)
private val Emerald = Color(0xFF00C781)
private val Muted = Color(0xFFA5B2AA)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { YTDownloadScreen() }
    }
}

@Composable
private fun YTDownloadScreen() {
    var url by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("ألصق رابط فيديو YouTube للبدء") }
    val qualities = listOf("1080p", "720p", "480p", "360p", "240p", "144p")

    MaterialTheme(colorScheme = darkColorScheme(primary = Emerald, background = Background, surface = SurfaceDark)) {
        Surface(Modifier.fillMaxSize(), color = Background) {
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(48.dp).background(Emerald, RoundedCornerShape(15.dp)), contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.Download, null, tint = Background)
                    }
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text("YT DOWNLOAD", fontSize = 21.sp, fontWeight = FontWeight.Black, color = Color.White)
                        Text("تنزيل الفيديوهات بسهولة", color = Muted, fontSize = 12.sp)
                    }
                }
                Card(colors = CardDefaults.cardColors(containerColor = SurfaceDark), shape = RoundedCornerShape(22.dp)) {
                    Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        Text("رابط الفيديو", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                        OutlinedTextField(
                            value = url, onValueChange = { url = it }, modifier = Modifier.fillMaxWidth(),
                            placeholder = { Text("https://youtube.com/watch?v=...") },
                            leadingIcon = { Icon(Icons.Default.Link, null, tint = Emerald) },
                            singleLine = true, shape = RoundedCornerShape(14.dp)
                        )
                        Button(
                            onClick = {
                                status = when {
                                    url.contains("youtube.com") || url.contains("youtu.be") -> "تم إدخال الرابط. فحص الفيديو والتنزيل سيُفعّلان في المرحلة التالية."
                                    else -> "يرجى إدخال رابط YouTube صحيح."
                                }
                            },
                            modifier = Modifier.fillMaxWidth().height(52.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Emerald),
                            shape = RoundedCornerShape(14.dp)
                        ) { Text("فحص الرابط", color = Background, fontWeight = FontWeight.Bold) }
                        Text(status, color = Muted, fontSize = 13.sp)
                    }
                }
                Text("الجودات المستهدفة", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Text("سيعرض التطبيق الدقات المتاحة فقط، مع اختيار أصغر تنسيق أصلي متاح لكل دقة دون إعادة ضغط الفيديو.", color = Muted, fontSize = 13.sp)
                qualities.forEach { q ->
                    Row(
                        Modifier.fillMaxWidth().background(SurfaceDark, RoundedCornerShape(13.dp)).padding(16.dp),
                        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(q, color = Color.White, fontWeight = FontWeight.SemiBold)
                        Text("عند توفرها", color = Muted, fontSize = 12.sp)
                    }
                }
                Text("YT Download • 1.0.0", color = Muted, fontSize = 11.sp, modifier = Modifier.align(Alignment.CenterHorizontally))
            }
        }
    }
}
