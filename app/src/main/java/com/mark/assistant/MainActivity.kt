package com.mark.assistant

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

private val Night = Color(0xFF050B12)
private val Panel = Color(0xFF0B1721)
private val Cyan = Color(0xFF28E6E2)
private val Muted = Color(0xFF83A5B2)
private val White = Color(0xFFEAFBFF)

private data class ChatLine(val text: String, val fromUser: Boolean)

class MainActivity : ComponentActivity() {
    private var speechRecognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var engine: Engine? = null
    private var conversation: Conversation? = null
    private val chat = mutableStateListOf(
        ChatLine("Systems online. I'm MARK. Choose a compatible on-device model to begin our conversation.", false)
    )
    private val status = mutableStateOf("VOICE SYSTEM STANDBY")
    private val modelReady = mutableStateOf(false)
    private val busy = mutableStateOf(false)
    private val draft = mutableStateOf("")

    private val microphonePermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startListening()
        else status.value = "MICROPHONE PERMISSION REQUIRED"
    }

    private val modelPicker = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) loadSelectedModel(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        tts = TextToSpeech(this) { result ->
            if (result == TextToSpeech.SUCCESS) configureJarvisStyleVoice()
        }
        setupSpeechRecognition()

        setContent {
            val scope = rememberCoroutineScope()
            MaterialTheme(colorScheme = darkColorScheme(
                primary = Cyan, background = Night, surface = Panel,
                onPrimary = Night, onBackground = White, onSurface = White
            )) {
                MarkScreen(
                    chat = chat,
                    status = status.value,
                    modelReady = modelReady.value,
                    busy = busy.value,
                    draft = draft.value,
                    onDraftChange = { draft.value = it },
                    onChooseModel = { modelPicker.launch(arrayOf("*/*")) },
                    onSend = { message ->
                        draft.value = ""
                        sendMessage(message, scope)
                    },
                    onMic = { requestMic() }
                )
            }
        }
    }

    private fun configureJarvisStyleVoice() {
        val speech = tts ?: return
        speech.language = Locale.US
        speech.setPitch(0.82f)
        speech.setSpeechRate(0.92f)
        val preferred = speech.voices?.firstOrNull { voice ->
            val name = voice.name.lowercase(Locale.ROOT)
            voice.locale.language == "en" &&
                (name.contains("male") || name.contains("en-us-x-iom") || name.contains("en-us-x-tpc"))
        }
        if (preferred != null) speech.voice = preferred
    }

    private fun setupSpeechRecognition() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            status.value = "DEVICE SPEECH RECOGNITION UNAVAILABLE"
            return
        }
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) { status.value = "LISTENING…" }
                override fun onBeginningOfSpeech() { status.value = "I'M LISTENING" }
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() { status.value = "PROCESSING VOICE…" }
                override fun onError(error: Int) { status.value = "VOICE INPUT FAILED — TAP MIC TO RETRY" }
                override fun onResults(results: Bundle?) {
                    val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    if (!spoken.isNullOrBlank()) {
                        draft.value = spoken
                        status.value = "VOICE CAPTURED — READY TO SEND"
                    } else status.value = "NO SPEECH DETECTED"
                }
                override fun onPartialResults(partialResults: Bundle?) = Unit
                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            })
        }
    }

    private fun requestMic() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            startListening()
        } else microphonePermission.launch(Manifest.permission.RECORD_AUDIO)
    }

    private fun startListening() {
        val recognizer = speechRecognizer ?: return
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
        }
        try { recognizer.startListening(intent) }
        catch (_: Exception) { status.value = "COULD NOT START MICROPHONE" }
    }

    private fun loadSelectedModel(uri: Uri) {
        busy.value = true
        status.value = "IMPORTING LOCAL MODEL…"
        Thread {
            try {
                val modelFile = File(filesDir, "mark-model.litertlm")
                contentResolver.openInputStream(uri).use { input ->
                    requireNotNull(input) { "Unable to open selected file" }.use { source ->
                        modelFile.outputStream().use { target -> source.copyTo(target) }
                    }
                }
                val newEngine = Engine(EngineConfig(modelPath = modelFile.absolutePath))
                newEngine.initialize()
                val newConversation = newEngine.createConversation(
                    ConversationConfig(
                        systemInstruction = Contents.of(
                            "You are MARK, a thoughtful, natural personal AI assistant inspired by a calm futuristic onboard computer. " +
                            "Talk like a helpful human conversational partner, not a voice recorder. Answer the user's actual question, " +
                            "remember the conversation context within this chat, ask a short follow-up only when needed, and be concise but useful. " +
                            "You can speak English. Never claim to perform phone actions you cannot perform."
                        )
                    )
                )
                runOnUiThread {
                    conversation?.close()
                    engine?.close()
                    engine = newEngine
                    conversation = newConversation
                    modelReady.value = true
                    busy.value = false
                    status.value = "LOCAL AI ONLINE • OFFLINE READY"
                    chat.add(ChatLine("Local AI model loaded. Ask me anything.", false))
                }
            } catch (error: Exception) {
                runOnUiThread {
                    busy.value = false
                    status.value = "MODEL LOAD FAILED"
                    chat.add(ChatLine("I couldn't load that model file: ${error.message ?: "unknown error"}. Please choose a compatible .litertlm model.", false))
                }
            }
        }.start()
    }

    private fun sendMessage(message: String, scope: kotlinx.coroutines.CoroutineScope) {
        if (message.isBlank() || busy.value) return
        chat.add(ChatLine(message, true))
        if (conversation == null) {
            chat.add(ChatLine("My conversation engine isn't loaded yet. Tap LOAD AI MODEL and select a compatible .litertlm model file first.", false))
            return
        }
        busy.value = true
        status.value = "THINKING…"
        scope.launch {
            try {
                val answer = withContext(Dispatchers.IO) {
                    conversation?.sendMessage(message)?.text?.trim().orEmpty()
                }
                val reply = answer.ifBlank { "I couldn't generate a response. Please try again." }
                chat.add(ChatLine(reply, false))
                tts?.speak(reply, TextToSpeech.QUEUE_FLUSH, null, "mark_reply")
                status.value = "MARK ONLINE"
            } catch (error: Exception) {
                chat.add(ChatLine("I hit a problem while generating that reply: ${error.message ?: "unknown error"}", false))
                status.value = "AI RESPONSE ERROR"
            } finally {
                busy.value = false
            }
        }
    }

    override fun onDestroy() {
        speechRecognizer?.destroy()
        speechRecognizer = null
        tts?.stop()
        tts?.shutdown()
        tts = null
        conversation?.close()
        engine?.close()
        conversation = null
        engine = null
        super.onDestroy()
    }
}

@Composable
private fun MarkScreen(
    chat: List<ChatLine>,
    status: String,
    modelReady: Boolean,
    busy: Boolean,
    draft: String,
    onDraftChange: (String) -> Unit,
    onChooseModel: () -> Unit,
    onSend: (String) -> Unit,
    onMic: () -> Unit
) {
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    LaunchedEffect(chat.size) {
        if (chat.isNotEmpty()) listState.animateScrollToItem(chat.lastIndex)
    }
    Column(
        modifier = Modifier.fillMaxSize().background(Night).padding(horizontal = 18.dp, vertical = 12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.weight(1f)) {
                Text("M A R K", color = Cyan, fontSize = 23.sp, fontWeight = FontWeight.Bold, letterSpacing = 5.sp)
                Text("PERSONAL INTELLIGENCE SYSTEM", color = Muted, fontSize = 9.sp, letterSpacing = 2.sp)
            }
            Text("●  ${if (modelReady) "AI READY" else "STANDBY"}", color = if (modelReady) Cyan else Muted, fontSize = 10.sp)
        }
        Spacer(Modifier.height(10.dp))
        Box(Modifier.fillMaxWidth().height(190.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(180.dp)) {
                val c = center
                drawCircle(Cyan.copy(alpha = 0.08f), radius = size.minDimension * 0.48f)
                drawCircle(Cyan.copy(alpha = 0.45f), radius = size.minDimension * 0.43f, style = androidx.compose.ui.graphics.drawscope.Stroke(1.5.dp.toPx()))
                drawCircle(Cyan.copy(alpha = 0.8f), radius = size.minDimension * 0.34f, style = androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx()))
                drawArc(Cyan, -90f, 245f, false, style = androidx.compose.ui.graphics.drawscope.Stroke(3.dp.toPx(), cap = StrokeCap.Round), topLeft = androidx.compose.ui.geometry.Offset(c.x-size.width*0.43f,c.y-size.height*0.43f), size = androidx.compose.ui.geometry.Size(size.width*0.86f,size.height*0.86f))
                drawCircle(Cyan.copy(alpha = 0.14f), radius = size.minDimension * 0.22f)
                drawCircle(Cyan, radius = size.minDimension * 0.055f)
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("M", color = White, fontSize = 29.sp, fontWeight = FontWeight.Light)
                Text("CORE", color = Cyan, fontSize = 8.sp, letterSpacing = 3.sp)
            }
        }
        Text(status, color = Cyan, fontSize = 10.sp, letterSpacing = 1.5.sp, modifier = Modifier.align(Alignment.CenterHorizontally))
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text("CONVERSATION", color = White, fontSize = 12.sp, letterSpacing = 2.sp, modifier = Modifier.weight(1f))
            Text(if (modelReady) "ON-DEVICE" else "MODEL NOT LOADED", color = Muted, fontSize = 9.sp)
        }
        Spacer(Modifier.height(8.dp))
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Panel).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(chat) { line ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = if (line.fromUser) Arrangement.End else Arrangement.Start) {
                    Column(
                        Modifier.widthIn(max = 300.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (line.fromUser) Color(0xFF12313A) else Color(0xFF10202B))
                            .border(1.dp, if (line.fromUser) Cyan.copy(alpha = 0.28f) else Muted.copy(alpha = 0.18f), RoundedCornerShape(14.dp))
                            .padding(12.dp)
                    ) {
                        Text(if (line.fromUser) "YOU" else "MARK", color = if (line.fromUser) Cyan else Muted, fontSize = 9.sp, letterSpacing = 1.5.sp)
                        Spacer(Modifier.height(4.dp))
                        Text(line.text, color = White, fontSize = 14.sp, lineHeight = 20.sp)
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        if (!modelReady) {
            OutlinedButton(onClick = onChooseModel, enabled = !busy, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.outlinedButtonColors(contentColor = Cyan)) {
                Text(if (busy) "LOADING MODEL…" else "＋  LOAD AI MODEL (.litertlm)")
            }
            Text("The model is a separate download; MARK's app file does not include it.", color = Muted, fontSize = 10.sp, modifier = Modifier.padding(top = 4.dp, bottom = 4.dp))
        }
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(Color(0xFF101F2A)).border(1.dp, Cyan.copy(alpha = 0.45f), RoundedCornerShape(28.dp)).padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            BasicTextField(
                value = draft,
                onValueChange = onDraftChange,
                modifier = Modifier.weight(1f).padding(vertical = 8.dp),
                textStyle = androidx.compose.ui.text.TextStyle(color = White, fontSize = 14.sp),
                cursorBrush = androidx.compose.ui.graphics.SolidColor(Cyan),
                decorationBox = { inner ->
                    if (draft.isEmpty()) Text("Talk to MARK…", color = Muted, fontSize = 14.sp)
                    inner()
                }
            )
            TextButton(onClick = onMic) { Text("🎙", fontSize = 20.sp, color = Cyan) }
            TextButton(onClick = { onSend(draft) }, enabled = draft.isNotBlank() && !busy) { Text("SEND", color = Cyan, fontWeight = FontWeight.Bold) }
        }
        Spacer(Modifier.height(4.dp))
        Text("VOICE • LOCAL CHAT • PRIVATE BY DESIGN", color = Muted, fontSize = 8.sp, letterSpacing = 1.3.sp, modifier = Modifier.align(Alignment.CenterHorizontally))
    }
}
