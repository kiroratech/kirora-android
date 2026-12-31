package io.kirora.demo

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import io.kirora.demo.ui.DemoScreen
import io.kirora.demo.ui.DemoTheme

class MainActivity : ComponentActivity() {
    private val store get() = (application as DemoApplication).store

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        store.kirora.handleNotificationIntent(intent)
        setContent { DemoTheme { DemoScreen(store) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        store.kirora.handleNotificationIntent(intent)
    }
}
