package com.mark.assistant

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.google.firebase.Firebase
import com.google.firebase.FirebaseApp
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.debug.DebugAppCheckProviderFactory
import com.google.firebase.ai.Chat
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.GenerativeBackend
import com.google.firebase.appcheck.debug.DebugAppCheckProviderFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

private val Night = Color(0xFF050B12)
private val Panel = Color(0xFF0B1721)
private val Cyan = Color(0xFF28E6E2)
private val Muted = Color(0xFF83A5B2)
private val White = Color(0xFFEAFBFF)
private data class ChatLine(val text: String, val fromUser: Boolean)

class MainActivity : ComponentActivity() {
    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var session: Chat? = null
    private val messages = mutableStateListOf(ChatLine("Systems online. I'm MARK. Connecting to Gemini…", false))
    private val status = mutableStateOf("CONNECTING TO GEMINI")
    private val ready = mutableStateOf(false)
    private val busy = mutableStateOf(false)
    private val draft = mutableStateOf("")

    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) listen() else status.value = "MICROPHONE PERMISSION REQUIRED"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tts = TextToSpeech(this) { result ->
            if (result == TextToSpeech.SUCCESS) {
                tts?.language = Locale.US
                tts?.setPitch(0.82f)
                tts?.setSpeechRate(0.92f)
            }
        }
        setupRecognition()
        connectGemini()
        setContent {
            val scope = rememberCoroutineScope()
            MaterialTheme(colorScheme = darkColorScheme(primary = Cyan, background = Night, surface = Panel, onPrimary = Night, onBackground = White, onSurface = White)) {
                MarkScreen(messages, status.value, ready.value, busy.value, draft.value,
                    { draft.value = it },
                    { value -> draft.value = ""; send(value, scope) },
                    { requestMic() })
            }
        }
    }

    private fun connectGemini() {
        try {
            FirebaseApp.initializeApp(this)
            FirebaseAppCheck.getInstance().installAppCheckProviderFactory(DebugAppCheckProviderFactory.getInstance())
            session = Firebase.ai(backend = GenerativeBackend.googleAI())
                .generativeModel("gemini-4-hydrogen")
                .startChat()
            ready.value = true
            status.value = "GEMINI ONLINE"
            messages.add(ChatLine("Gemini is connected. What would you like to talk about?", false))
        } catch (e: Exception) {
            ready.value = false
            status.value = "GEMINI SETUP ERROR"
            messages.add(ChatLine("I couldn't connect to Gemini. Check Firebase AI Logic setup and your internet connection. Details: ${e.message ?: "unknown error"}", false))
        }
    }

    private fun setupRecognition() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            status.value = "DEVICE SPEECH RECOGNITION UNAVAILABLE"
            return
        }
        recognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) { status.value = "LISTENING…" }
                override fun onBeginningOfSpeech() { status.value = "I'M LISTENING" }
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() { status.value = "PROCESSING VOICE…" }
                override fun onError(error: Int) { status.value = "VOICE INPUT FAILED — TAP MIC TO RETRY" }
                override fun onResults(results: Bundle?) {
                    val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    if (!spoken.isNullOrBlank()) { draft.value = spoken; status.value = "VOICE CAPTURED — TAP SEND" }
                }
                override fun onPartialResults(partialResults: Bundle?) = Unit
                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            })
        }
    }

    private fun requestMic() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) listen()
        else micPermission.launch(Manifest.permission.RECORD_AUDIO)
    }

    private fun listen() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
        }
        try { recognizer?.startListening(intent) } catch (_: Exception) { status.value = "COULD NOT START MICROPHONE" }
    }

    private fun send(value: String, scope: kotlinx.coroutines.CoroutineScope) {
        if (value.isBlank() || busy.value) return
        messages.add(ChatLine(value, true))
        val chat = session
        if (chat == null) {
            messages.add(ChatLine("Gemini is not connected yet. Please check Firebase setup.", false))
            return
        }
        busy.value = true
        status.value = "THINKING…"
        scope.launch {
            try {
                val answer = withContext(Dispatchers.IO) { chat.sendMessage(value).text.orEmpty().trim() }
                val reply = answer.ifBlank { "I couldn't generate a reply. Please try again." }
                messages.add(ChatLine(reply, false))
                tts?.speak(reply, TextToSpeech.QUEUE_FLUSH, null, "mark_reply")
                status.value = "GEMINI ONLINE"
            } catch (e: Exception) {
                messages.add(ChatLine("I couldn't reach Gemini. Check your connection or Firebase setup. ${e.message ?: ""}", false))
                status.value = "GEMINI REQUEST FAILED"
            } finally { busy.value = false }
        }
    }

    override fun onDestroy() {
        recognizer?.destroy()
        recognizer = null
        tts?.stop()
        tts?.shutdown()
        tts = null
        session = null
        super.onDestroy()
    }
}

@Composable
private fun MarkScreen(
    messages: List<ChatLine>, status: String, ready: Boolean, busy: Boolean,
    draft: String, onDraft: (String) -> Unit, onSend: (String) -> Unit, onMic: () -> Unit
) {
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    LaunchedEffect(messages.size) { if (messages.isNotEmpty()) listState.animateScrollToItem(messages.lastIndex) }
    Column(Modifier.fillMaxSize().background(Night).padding(horizontal = 18.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.weight(1f)) {
                Text("M A R K", color = Cyan, fontSize = 23.sp, fontWeight = FontWeight.Bold, letterSpacing = 5.sp)
                Text("PERSONAL INTELLIGENCE SYSTEM", color = Muted, fontSize = 9.sp, letterSpacing = 2.sp)
            }
            Text(if (ready) "● GEMINI ONLINE" else "● STANDBY", color = if (ready) Cyan else Muted, fontSize = 10.sp)
        }
        Spacer(Modifier.height(12.dp))
        Box(Modifier.fillMaxWidth().height(150.dp), contentAlignment = Alignment.Center) {
            androidx.compose.foundation.Canvas(Modifier.size(142.dp)) {
                drawCircle(Cyan.copy(alpha = .08f), size.minDimension * .48f)
                drawCircle(Cyan.copy(alpha = .5f), size.minDimension * .42f, style = androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx()))
                drawCircle(Cyan.copy(alpha = .8f), size.minDimension * .32f, style = androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx()))
                drawCircle(Cyan.copy(alpha = .18f), size.minDimension * .2f)
                drawCircle(Cyan, size.minDimension * .055f)
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("M", color = White, fontSize = 28.sp, fontWeight = FontWeight.Light)
                Text("CORE", color = Cyan, fontSize = 8.sp, letterSpacing = 3.sp)
            }
        }
        Text(status, color = Cyan, fontSize = 10.sp, letterSpacing = 1.5.sp, modifier = Modifier.align(Alignment.CenterHorizontally))
        Spacer(Modifier.height(10.dp))
        Text("CONVERSATION", color = White, fontSize = 12.sp, letterSpacing = 2.sp)
        Spacer(Modifier.height(8.dp))
        LazyColumn(state = listState, modifier = Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Panel).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(messages) { line ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = if (line.fromUser) Arrangement.End else Arrangement.Start) {
                    Column(Modifier.widthIn(max = 300.dp).clip(RoundedCornerShape(14.dp)).background(if (line.fromUser) Color(0xFF12313A) else Color(0xFF10202B)).border(1.dp, Cyan.copy(alpha = .2f), RoundedCornerShape(14.dp)).padding(12.dp)) {
                        Text(if (line.fromUser) "YOU" else "MARK", color = Cyan, fontSize = 9.sp, letterSpacing = 1.5.sp)
                        Spacer(Modifier.height(4.dp))
                        Text(line.text, color = White, fontSize = 14.sp, lineHeight = 20.sp)
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(Color(0xFF101F2A)).border(1.dp, Cyan.copy(alpha = .45f), RoundedCornerShape(28.dp)).padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            BasicTextField(value = draft, onValueChange = onDraft, modifier = Modifier.weight(1f).padding(vertical = 8.dp), textStyle = androidx.compose.ui.text.TextStyle(color = White, fontSize = 14.sp), cursorBrush = androidx.compose.ui.graphics.SolidColor(Cyan), decorationBox = { inner -> if (draft.isEmpty()) Text("Talk to MARK…", color = Muted, fontSize = 14.sp); inner() })
            TextButton(onClick = onMic) { Text("🎙", fontSize = 20.sp, color = Cyan) }
            TextButton(onClick = { onSend(draft) }, enabled = draft.isNotBlank() && !busy) { Text("SEND", color = Cyan, fontWeight = FontWeight.Bold) }
        }
        Spacer(Modifier.height(4.dp))
        Text("GEMINI AI • VOICE • NATURAL CHAT", color = Muted, fontSize = 8.sp, letterSpacing = 1.3.sp, modifier = Modifier.align(Alignment.CenterHorizontally))
    }
}
