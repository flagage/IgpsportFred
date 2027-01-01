package com.example.igpsport

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import com.example.igpsport.ui.AppTheme
import com.example.igpsport.ui.MainScreen
import com.example.igpsport.ui.Page

class MainActivity : ComponentActivity() {
    private val vm: SyncViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            AppTheme {
                Surface(Modifier.safeDrawingPadding(), color = Page) { MainScreen(vm) }
            }
        }
    }
}
