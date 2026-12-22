package app.botphone.iphonebridge

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/** The launcher screen: one companion app, two modes sharing the same link to Bot Phone. */
class ModeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 64, 32, 32) }
        root.addView(TextView(this).apply { text = "Bot Phone Companion"; textSize = 22f; setPadding(0, 0, 0, 24) })
        root.addView(TextView(this).apply {
            text = "Use this phone: let your Bot Phone bots use this Android phone, with a visible indicator and a Stop connection button.\n\n" +
                "Drive my iPhone: this phone acts as a Bluetooth keyboard and mouse for an iPhone (prototype)."
            textSize = 15f; setPadding(0, 0, 0, 24)
        })
        root.addView(Button(this).apply { text = "Use this phone"; setOnClickListener { startActivity(Intent(this@ModeActivity, UseThisPhoneActivity::class.java)) } })
        root.addView(Button(this).apply { text = "Drive my iPhone"; setOnClickListener { startActivity(Intent(this@ModeActivity, MainActivity::class.java)) } })
        setContentView(root)
    }
}
