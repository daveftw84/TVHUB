package com.example.tvhub

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * Shown (in its own process) when TV Hub crashes: the error, with Copy and Share,
 * so it can be sent to whoever fixes the app. Plain views, so it works even when the app's screens don't.
 */
class CrashActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val text = intent.getStringExtra("trace") ?: CrashLog.read(this) ?: "No details."
        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad); setBackgroundColor(Color.BLACK) }
        root.addView(TextView(this).apply {
            this.text = "TV Hub crashed"
            textSize = 22f; setTextColor(Color.WHITE); setTypeface(null, Typeface.BOLD)
        })
        root.addView(TextView(this).apply {
            this.text = "Copy or share this and send it over so it can be fixed."
            setTextColor(Color.LTGRAY); setPadding(0, pad / 2, 0, pad / 2)
        })
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        buttons.addView(Button(this).apply {
            this.text = "Copy"
            setOnClickListener {
                (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("TV Hub crash", text))
                Toast.makeText(this@CrashActivity, Ui.tr("Copied"), Toast.LENGTH_SHORT).show()
            }
        })
        buttons.addView(Button(this).apply {
            this.text = "Share"
            setOnClickListener {
                runCatching { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "Share crash")) }
            }
        })
        buttons.addView(Button(this).apply {
            this.text = "Restart TV Hub"
            setOnClickListener {
                startActivity(Intent(this@CrashActivity, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
                finish()
            }
        })
        root.addView(buttons)
        root.addView(ScrollView(this).apply {
            addView(TextView(this@CrashActivity).apply {
                this.text = text
                typeface = Typeface.MONOSPACE; textSize = 11f; setTextColor(Color.rgb(255, 170, 170)); setTextIsSelectable(true)
            })
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
    }
}
