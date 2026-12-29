package io.github.thd2020.pinyinsearch.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import io.github.thd2020.pinyinsearch.ui.theme.PinyinSearchTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            PinyinSearchTheme {
                PinyinSearchApp()
            }
        }
    }
}
