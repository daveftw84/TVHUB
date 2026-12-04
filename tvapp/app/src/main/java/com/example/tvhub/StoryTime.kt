package com.example.tvhub

import android.content.Intent
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.anthropic.core.JsonValue
import com.anthropic.models.messages.JsonOutputFormat
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.OutputConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Kids' AI corner (with the AI key):
 * - Story Time: an illustrated picture book about anything the child asks for, read aloud, where they choose what
 *   happens next. Claude writes the pages and draws each picture (simple SVG), so nothing is downloaded.
 * - Ask me anything: kid-safe answers to any question, short and read aloud; talk instead of typing.
 */
object KidsAi {
    var open by mutableStateOf<String?>(null)   // "story" or "ask"
    val available: Boolean get() = AiPicks.apiKey.isNotEmpty()

    data class Page(val text: String, val svg: String)
    data class Book(val title: String, val topic: String, val pages: List<Page>, val choices: List<String>, val ended: Boolean)

    private const val SHELF = "story_books"

    private fun schema(withChoices: Boolean) = JsonOutputFormat.Schema.builder()
        .putAdditionalProperty("type", JsonValue.from("object"))
        .putAdditionalProperty("properties", JsonValue.from(mapOf(
            "title" to mapOf("type" to "string"),
            "pages" to mapOf("type" to "array", "items" to mapOf("type" to "object",
                "properties" to mapOf("text" to mapOf("type" to "string"), "svg" to mapOf("type" to "string")),
                "required" to listOf("text", "svg"), "additionalProperties" to false)),
            "choices" to mapOf("type" to "array", "items" to mapOf("type" to "string")))))
        .putAdditionalProperty("required", JsonValue.from(if (withChoices) listOf("title", "pages", "choices") else listOf("title", "pages")))
        .putAdditionalProperty("additionalProperties", JsonValue.from(false))
        .build()

    /** Only plain drawing: no scripts, links, event handlers or outside pictures. */
    fun cleanSvg(s: String): String {
        val start = s.indexOf("<svg"); val end = s.lastIndexOf("</svg>")
        if (start < 0 || end < start) return ""
        return s.substring(start, end + 6)
            .replace(Regex("(?is)<script.*?</script>"), "").replace(Regex("(?is)<foreignObject.*?</foreignObject>"), "")
            .replace(Regex("(?i)\\son\\w+\\s*=\\s*(\"[^\"]*\"|'[^']*')"), "")
            .replace(Regex("(?i)(xlink:)?href\\s*=\\s*(\"(?!#)[^\"]*\"|'(?!#)[^']*')"), "")
    }

    private fun lang() = java.util.Locale.getDefault().getDisplayLanguage(java.util.Locale.ENGLISH).let { if (LangMode.setting == "es") "Spanish" else it }

    /** The first part of a book (4 pages and two choices), or (with [choice]) its ending. Blocking. */
    fun write(topic: String, book: Book? = null, choice: String? = null): Book {
        val kid = Profiles.active?.name
        val ending = book != null && choice != null
        val system = "You write and illustrate picture books for young children (about 3 to 8). Warm, funny, gentle, never scary or sad; " +
            "no violence, no brands, nothing unkind. Short sentences a parent can read aloud, 1 to 3 per page. Write in ${lang()}. " +
            "Each page has an illustration as one complete SVG: viewBox=\"0 0 400 300\", bright friendly colours, simple shapes (circles, " +
            "rounded rectangles, paths), a filled background, the characters large and recognisable, consistent across pages; no text, no " +
            "scripts, no images, no links; under 3500 characters." +
            (if (kid != null) " The listener is called $kid; you may make them a friend in the story." else "")
        val user = if (!ending) "Write the first 4 pages of a story about: $topic. Then give 2 short choices for what happens next (a few words each), in choices."
            else "The story so far:\n" + book!!.pages.joinToString("\n") { it.text } + "\n\nThe child chose: $choice. Write the last 3 pages with a happy ending. Same title. choices is empty."
        val params = MessageCreateParams.builder().cacheControl(AiPicks.CACHE)
            .model(AiPicks.MODEL).maxTokens(24000L)
            .outputConfig(OutputConfig.builder().effort(OutputConfig.Effort.LOW).format(JsonOutputFormat.builder().schema(schema(true)).build()).build())
            .putAdditionalHeader("anthropic-beta", "server-side-fallback-2026-07-01")
            .putAdditionalBodyProperty("fallbacks", JsonValue.from("default"))
            .system(system).addUserMessage(user).build()
        val msg = AiPicks.client().messages().create(params)
        val o = JSONObject(msg.content().mapNotNull { b -> b.text().orElse(null)?.text() }.joinToString(""))
        val a = o.getJSONArray("pages")
        val pages = (0 until a.length()).map { a.getJSONObject(it) }.map { Page(it.optString("text"), cleanSvg(it.optString("svg"))) }
        val ch = o.optJSONArray("choices")?.let { c -> (0 until c.length()).map { c.getString(it) } }.orEmpty().take(3)
        val b = Book(o.optString("title").ifBlank { book?.title ?: topic }, topic, (book?.pages.orEmpty()) + pages, if (ending) emptyList() else ch, ending || ch.isEmpty())
        if (b.ended) save(b)
        return b
    }

    // ---- The bookshelf: finished books, newest first (20 kept).
    fun shelf(): List<Book> = runCatching { JSONArray(Opt.str(SHELF, "[]")).let { a -> (0 until a.length()).map { a.getJSONObject(it) }.map { o ->
        Book(o.getString("title"), o.optString("topic"), o.getJSONArray("pages").let { p -> (0 until p.length()).map { p.getJSONObject(it) }.map { Page(it.optString("text"), it.optString("svg")) } }, emptyList(), true)
    } } }.getOrDefault(emptyList())
    private fun save(b: Book) {
        val all = listOf(b) + shelf().filter { it.title != b.title }
        Opt.set(SHELF, JSONArray(all.take(20).map { x -> JSONObject().put("title", x.title).put("topic", x.topic)
            .put("pages", JSONArray(x.pages.map { JSONObject().put("text", it.text).put("svg", it.svg) })) }).toString())
    }

    /** A kid-safe answer to any question (blocking). */
    fun answer(q: String): String {
        val params = MessageCreateParams.builder().cacheControl(AiPicks.CACHE)
            .model(AiPicks.MODEL).maxTokens(1500L)
            .outputConfig(OutputConfig.builder().effort(OutputConfig.Effort.LOW).build())
            .putAdditionalHeader("anthropic-beta", "server-side-fallback-2026-07-01")
            .putAdditionalBodyProperty("fallbacks", JsonValue.from("default"))
            .system("You answer questions from a young child (about 4 to 10) watching TV. Be warm, curious and encouraging. Answer in 2 to 5 short " +
                "sentences they can understand, with a fun fact or a tiny experiment when it fits; true and accurate. For grown-up, scary or unsafe " +
                "topics, give a gentle, age-appropriate answer and suggest asking a grown-up. Never ask for personal information. No links. " +
                "Answer in the language of the question.")
            .addUserMessage(q).build()
        return runCatching { AiPicks.client().messages().create(params).content().mapNotNull { b -> b.text().orElse(null)?.text() }.joinToString("").trim() }
            .getOrElse { "Hmm, I couldn't think of an answer right now. Ask a grown-up to check the internet connection." }
    }
}

/** Reads text aloud (the device's voice in the current language). */
@Composable
private fun rememberVoice(): (String) -> Unit {
    val ctx = LocalContext.current
    val tts = remember { arrayOfNulls<TextToSpeech>(1) }
    DisposableEffect(Unit) {
        tts[0] = TextToSpeech(ctx.applicationContext) { if (it == TextToSpeech.SUCCESS) runCatching { tts[0]?.language = java.util.Locale.getDefault(); tts[0]?.setSpeechRate(0.9f) } }
        onDispose { tts[0]?.stop(); tts[0]?.shutdown() }
    }
    return { t -> tts[0]?.speak(t, TextToSpeech.QUEUE_FLUSH, null, "kid" + System.nanoTime()) }
}

@Composable
private fun SvgPicture(svg: String, modifier: Modifier) {
    val html = "<html><body style='margin:0;background:#fff8e7;display:flex;align-items:center;justify-content:center;height:100vh'>" +
        svg.replaceFirst("<svg", "<svg style='width:100%;height:100%'") + "</body></html>"
    AndroidView({ c -> android.webkit.WebView(c).apply { settings.javaScriptEnabled = false; isFocusable = false; setBackgroundColor(0) } },
        modifier, update = { it.loadDataWithBaseURL(null, html, "text/html", "utf-8", null) })
}

private val KidBg = Brush.verticalGradient(listOf(Color(0xFF2D1B69), Color(0xFF1B3A6B)))

/** 📚 Story Time and 🦉 Ask me anything, full screen. */
@Composable
fun KidsAiScreen() {
    val mode = KidsAi.open ?: return
    BackHandler { KidsAi.open = null }
    Box(Modifier.fillMaxSize().background(KidBg)) {
        if (!KidsAi.available) Column(Modifier.align(Alignment.Center).padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("A grown-up needs to add the AI key first (Settings › Accounts › Services).", color = Color.White, fontSize = 22.sp, textAlign = TextAlign.Center)
            Button(onClick = { KidsAi.open = null }, modifier = Modifier.padding(16.dp).focusRing(ButtonShape)) { Text("OK") }
        } else if (mode == "ask") KidAsk() else StoryTime()
    }
}

@Composable
private fun StoryTime() {
    val scope = rememberCoroutineScope()
    val say = rememberVoice()
    var topic by remember { mutableStateOf("") }
    var book by remember { mutableStateOf<KidsAi.Book?>(null) }
    var page by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val listen = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let { topic = it }
    }
    fun start(t: String) { if (t.isBlank()) return; busy = "✏️ Writing and drawing your story…"; error = null
        scope.launch { val b = withContext(Dispatchers.IO) { runCatching { KidsAi.write(t) } }
            busy = null; b.onSuccess { book = it; page = 0 }.onFailure { error = "The story machine is taking a nap. Try again!" } } }
    val b = book
    LaunchedEffect(b, page) { b?.pages?.getOrNull(page)?.let { say(it.text) } }
    when {
        busy != null -> Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Text("📖", fontSize = 80.sp); Text(busy!!, color = Color.White, fontSize = 24.sp)
            Text("(it takes about a minute)", color = Color(0xAAFFFFFF))
        }
        b == null -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("📚 Story Time", color = Color.White, fontSize = 40.sp, fontWeight = FontWeight.Black)
            Text("What should the story be about?", color = Color.White, fontSize = 22.sp)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(topic, { topic = it }, singleLine = true, placeholder = { Text("a dinosaur who loves pancakes") }, modifier = Modifier.widthIn(max = 520.dp))
                OutlinedButton(onClick = { runCatching { listen.launch(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)) } },
                    modifier = Modifier.focusRing(ButtonShape)) { Text("🎤") }
                Button(onClick = { start(topic) }, modifier = Modifier.focusRing(ButtonShape)) { Text("Make my book!") }
            }
            error?.let { Text(it, color = Color(0xFFFFCC80)) }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(listOf("🦖 A brave little dinosaur", "🚀 A trip to the moon", "🐶 A puppy's first day at school", "🧚 A tiny fairy in the garden",
                    "🐉 A friendly dragon who can't fly", "🚒 A fire truck that saves the day", "🐙 Under the sea")) { s ->
                    OutlinedButton(onClick = { start(s.substringAfter(' ')) }, modifier = Modifier.focusRing(ButtonShape)) { Text(s, color = Color.White) }
                }
            }
            val shelf = remember { KidsAi.shelf() }
            if (shelf.isNotEmpty()) {
                Text("📖 My books", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(shelf) { s -> Button(onClick = { book = s; page = 0 }, modifier = Modifier.focusRing(ButtonShape)) { Text(s.title) } }
                }
            }
            TextButton2("✕ Close") { KidsAi.open = null }
        }
        else -> {
            val p = b.pages.getOrNull(page)
            val last = page >= b.pages.lastIndex
            Column(Modifier.fillMaxSize().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(b.title, color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Black)
                if (p != null) {
                    Box(Modifier.weight(1f).fillMaxWidth().padding(vertical = 10.dp).clip(RoundedCornerShape(24.dp)).background(Color(0xFFFFF8E7))) {
                        if (p.svg.isNotEmpty()) SvgPicture(p.svg, Modifier.fillMaxSize())
                    }
                    Text(p.text, color = Color.White, fontSize = 24.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 24.dp))
                }
                Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (page > 0) Button(onClick = { page-- }, modifier = Modifier.focusRing(ButtonShape)) { Text("◀") }
                    OutlinedButton(onClick = { p?.let { say(it.text) } }, modifier = Modifier.focusRing(ButtonShape)) { Text("🔊 Read again", color = Color.White) }
                    when {
                        !last -> Button(onClick = { page++ }, modifier = Modifier.focusRing(ButtonShape)) { Text("Next ▶") }
                        b.choices.isNotEmpty() -> b.choices.forEach { c ->
                            Button(onClick = {
                                busy = "✏️ What happens next…"
                                scope.launch { val n = withContext(Dispatchers.IO) { runCatching { KidsAi.write(b.topic, b, c) } }
                                    busy = null; n.onSuccess { book = it; page += 1 }.onFailure { error = "Oops! Try that again." } }
                            }, modifier = Modifier.focusRing(ButtonShape)) { Text("👉 $c") }
                        }
                        else -> Button(onClick = { book = null; topic = "" }, modifier = Modifier.focusRing(ButtonShape)) { Text("🌟 The end! Another story") }
                    }
                }
                error?.let { Text(it, color = Color(0xFFFFCC80)) }
            }
        }
    }
}

@Composable
private fun TextButton2(label: String, onClick: () -> Unit) =
    androidx.compose.material3.TextButton(onClick = onClick, modifier = Modifier.focusRing(ButtonShape)) { Text(label, color = Color(0xCCFFFFFF)) }

@Composable
private fun KidAsk() {
    val scope = rememberCoroutineScope()
    val say = rememberVoice()
    var q by remember { mutableStateOf("") }
    var a by remember { mutableStateOf<String?>(null) }
    var asked by remember { mutableStateOf("") }
    fun ask(t: String) { if (t.isBlank()) return; asked = t; a = "🤔 Thinking…"; q = ""
        scope.launch { val r = withContext(Dispatchers.IO) { KidsAi.answer(t) }; a = r; say(r) } }
    val listen = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let { ask(it) }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("🦉 Ask me anything!", color = Color.White, fontSize = 40.sp, fontWeight = FontWeight.Black)
        Button(onClick = { runCatching { listen.launch(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)) } },
            modifier = Modifier.height(72.dp).focusRing(ButtonShape)) { Text("🎤  Press and ask", fontSize = 24.sp) }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(q, { q = it }, singleLine = true, placeholder = { Text("Why is the sky blue?") }, modifier = Modifier.widthIn(max = 520.dp))
            Button(onClick = { ask(q) }, modifier = Modifier.focusRing(ButtonShape)) { Text("Ask") }
        }
        if (asked.isNotEmpty()) Text("“$asked”", color = Color(0xFFFFE082), fontSize = 22.sp, textAlign = TextAlign.Center)
        a?.let { Text(it, color = Color.White, fontSize = 24.sp, textAlign = TextAlign.Center, modifier = Modifier.clip(RoundedCornerShape(20.dp)).background(Color(0x22FFFFFF)).padding(20.dp)) }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(listOf("Why is the sky blue?", "How do fish breathe?", "How big is the sun?", "Why do cats purr?", "What are dinosaurs?")) { s ->
                OutlinedButton(onClick = { ask(s) }, modifier = Modifier.focusRing(ButtonShape)) { Text(s, color = Color.White) }
            }
        }
        TextButton2("✕ Close") { KidsAi.open = null }
    }
}
