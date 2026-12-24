package com.example.gofree

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import com.example.gofree.ui.GoFreeApp
import com.example.gofree.ui.theme.GoFreeTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            GoFreeTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    GoFreeApp()
                }
            }
        }
    }
}