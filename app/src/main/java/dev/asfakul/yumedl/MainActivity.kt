package dev.asfakul.yumedl

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dev.asfakul.yumedl.ui.screens.YumeDlApp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val sharedUrl = extractSharedUrl(intent)
        setContent {
            YumeDlApp(initialSharedUrl = sharedUrl)
        }
    }

    private fun extractSharedUrl(intent: Intent?): String? = when (intent?.action) {
        Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)?.trim()
        Intent.ACTION_VIEW -> intent.dataString?.trim()
        else -> null
    }
}
