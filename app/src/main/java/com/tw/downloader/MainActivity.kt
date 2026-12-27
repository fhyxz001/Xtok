package com.tw.downloader

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.navigation.compose.rememberNavController
import com.tw.downloader.ui.navigation.TwNavGraph
import com.tw.downloader.ui.theme.TwTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(0xFF161823.toInt()),
        )
        setContent {
            TwTheme {
                val navController = rememberNavController()
                TwNavGraph(navController = navController)
            }
        }
    }
}
