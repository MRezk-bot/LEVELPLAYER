package com.levelplayer.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.levelplayer.app.data.PlaylistRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val Bg = Color(0xFF090909)
private val Surface = Color(0xFF191919)
private val Red = Color(0xFFE32636)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { LevelPlayerApp() }
    }
}

@Composable
fun LevelPlayerApp() {
    var url by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var loggedIn by remember { mutableStateOf(false) }
    var itemCount by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val repository = remember { PlaylistRepository() }

    MaterialTheme(colorScheme = darkColorScheme(primary = Red, background = Bg, surface = Surface)) {
        Surface(modifier = Modifier.fillMaxSize(), color = Bg) {
            if (!loggedIn) {
                Column(
                    modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Text("LEVEL", color = Color.White, fontSize = 38.sp, fontWeight = FontWeight.Black, letterSpacing = 3.sp)
                    Text("PLAYER", color = Red, fontSize = 22.sp, fontWeight = FontWeight.Bold, letterSpacing = 7.sp)
                    Spacer(Modifier.height(10.dp))
                    Text("استمتع بمحتواك في مكان واحد", color = Color.LightGray, fontSize = 14.sp)
                    Spacer(Modifier.height(30.dp))
                    EntryField("رابط السيرفر URL", url, { url = it }, KeyboardType.Uri)
                    Spacer(Modifier.height(12.dp))
                    EntryField("اسم المستخدم", username, { username = it }, KeyboardType.Text)
                    Spacer(Modifier.height(12.dp))
                    EntryField("كلمة المرور", password, { password = it }, KeyboardType.Password, true)
                    Spacer(Modifier.height(20.dp))
                    Button(
                        onClick = {
                            if (url.isBlank()) { message = "أدخل رابط السيرفر"; return@Button }
                            loading = true; message = ""
                            scope.launch {
                                try {
                                    val result = withContext(Dispatchers.IO) { repository.login(url, username, password) }
                                    itemCount = result.items.size
                                    loggedIn = true
                                } catch (e: Exception) { message = e.message ?: "تعذر تسجيل الدخول" }
                                finally { loading = false }
                            }
                        },
                        enabled = !loading,
                        modifier = Modifier.fillMaxWidth().height(54.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Red)
                    ) {
                        Text(if (loading) "جارٍ الاتصال..." else "تسجيل الدخول", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    }
                    if (message.isNotBlank()) Text(message, color = Color(0xFFFF7777), modifier = Modifier.padding(top = 14.dp))
                    Spacer(Modifier.height(24.dp))
                    Text("يدعم Xtream Codes و M3U", color = Color.Gray, fontSize = 12.sp)
                }
            } else {
                Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("LEVEL PLAYER", color = Red, fontSize = 30.sp, fontWeight = FontWeight.Black)
                    Spacer(Modifier.height(12.dp))
                    Text("تم الاتصال بنجاح", color = Color.White, fontSize = 20.sp)
                    if (itemCount > 0) Text("عدد عناصر قائمة M3U: $itemCount", color = Color.LightGray)
                    Text("الخطوة التالية: شاشة تصفح المحتوى ومشغل الفيديو", color = Color.Gray, fontSize = 13.sp)
                    Spacer(Modifier.height(20.dp))
                    OutlinedButton(onClick = { loggedIn = false }, colors = ButtonDefaults.outlinedButtonColors(contentColor = Red)) { Text("تسجيل الخروج") }
                }
            }
        }
    }
}

@Composable
private fun EntryField(label: String, value: String, onValueChange: (String) -> Unit, keyboard: KeyboardType, secret: Boolean = false) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = Modifier.fillMaxWidth(),
        label = { Text(label, color = Color.LightGray) },
        singleLine = true,
        visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = keyboard),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = Red,
            unfocusedBorderColor = Color(0xFF444444),
            focusedTextColor = Color.White,
            unfocusedTextColor = Color.White,
            cursorColor = Red,
            focusedContainerColor = Surface,
            unfocusedContainerColor = Surface
        ),
        shape = RoundedCornerShape(12.dp)
    )
}
