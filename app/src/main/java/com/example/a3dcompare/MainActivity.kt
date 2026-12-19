package com.example.a3dcompare

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.example.a3dcompare.ui.AppRoot

/**
 * 唯一的 Activity。
 *
 * 这里刻意保持极薄：只负责启用 edge-to-edge 并把根 Composable 挂上去，
 * 业务逻辑分布在 ViewModel / Repository / WebEngine 各层，避免 Activity 膨胀。
 */
class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val container = (application as CompareApplication).container

        setContent {
            AppRoot(container = container)
        }
    }
}
