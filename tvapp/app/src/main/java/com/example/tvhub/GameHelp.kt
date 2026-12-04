package com.example.tvhub

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.SurfaceView
import com.anthropic.core.JsonValue
import com.anthropic.models.messages.Base64ImageSource
import com.anthropic.models.messages.ContentBlockParam
import com.anthropic.models.messages.ImageBlockParam
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.MessageParam
import com.anthropic.models.messages.OutputConfig
import com.anthropic.models.messages.StopReason
import com.anthropic.models.messages.WebSearchTool20260209

/**
 * "I'm stuck": a picture of the game right now plus the question go to Claude (with web search for guides),
 * which answers like a friend who knows the game: where to go next, how to beat this part, controls.
 */
object GameHelp {
    private val history = ArrayList<MessageParam>()
    private var forGame = ""

    /** The game's current frame (the emulator draws on a SurfaceView, which normal screenshots can't see). */
    fun capture(view: SurfaceView, done: (Bitmap?) -> Unit) {
        if (view.width <= 0 || view.height <= 0) { done(null); return }
        val bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        try {
            PixelCopy.request(view, bmp, { r -> done(if (r == PixelCopy.SUCCESS) bmp else null) }, Handler(Looper.getMainLooper()))
        } catch (_: Exception) { done(null) }
    }

    private fun jpeg(b: Bitmap): String {
        val scale = minOf(1f, 1024f / maxOf(b.width, b.height))
        val small = if (scale < 1f) Bitmap.createScaledBitmap(b, (b.width * scale).toInt(), (b.height * scale).toInt(), true) else b
        val out = java.io.ByteArrayOutputStream()
        small.compress(Bitmap.CompressFormat.JPEG, 82, out)
        return android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP)
    }

    /** Asks about [game] (blocking). Follow-up questions about the same game keep the conversation. */
    fun ask(game: String, system: String, question: String, frame: Bitmap?): String {
        if (AiPicks.apiKey.isEmpty()) return "Add your Anthropic API key in Settings > App Behavior > AI first."
        if (forGame != game) { history.clear(); forGame = game }
        while (history.size > 12) history.removeAt(0)
        val blocks = ArrayList<ContentBlockParam>()
        frame?.let { blocks += ContentBlockParam.ofImage(ImageBlockParam.builder().source(
            Base64ImageSource.builder().data(jpeg(it)).mediaType(Base64ImageSource.MediaType.IMAGE_JPEG).build()).build()) }
        blocks += ContentBlockParam.ofText((if (frame != null) "This is my screen right now. " else "") + question)
        history += MessageParam.ofUserOfContentBlockParams(blocks)
        val out = StringBuilder()
        return try {
            for (round in 0 until 4) {
                val params = MessageCreateParams.builder().cacheControl(AiPicks.CACHE)
                    .model(AiPicks.MODEL).maxTokens(8000L)
                    .outputConfig(OutputConfig.builder().effort(OutputConfig.Effort.LOW).build())
                    .putAdditionalHeader("anthropic-beta", "server-side-fallback-2026-07-01")
                    .putAdditionalBodyProperty("fallbacks", JsonValue.from("default"))
                    .system("You help someone playing \"$game\" on $system (an emulator on a TV, played with a game controller). Look at the screenshot " +
                        "to work out where they are (area, level, menu, boss) and answer exactly what they asked: where to go next, how to get past this " +
                        "part, what an item does, which button does what. Search the web for a walkthrough when you aren't sure. Short, step by step, " +
                        "no spoilers beyond the next step unless asked. Answer in the language of the question.")
                    .addTool(WebSearchTool20260209.builder().maxUses(3L).build())
                    .messages(history)
                    .build()
                val msg = AiPicks.client().messages().create(params)
                history += msg.toParam()
                msg.content().forEach { b -> b.text().ifPresent { t -> out.append(t.text()) } }
                if (msg.stopReason().orElse(null) != StopReason.PAUSE_TURN) break
            }
            out.toString().trim().ifEmpty { "I couldn't work that out. Try describing where you are." }
        } catch (e: Exception) { "Claude couldn't answer: ${e.message}" }
    }
}
