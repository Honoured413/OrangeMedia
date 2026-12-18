package com.orangemedia

import android.os.Bundle
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.viewmodel.compose.viewModel

class MainActivity : ComponentActivity() {
    private val app get() = application as App

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            AppTheme {
                Surface(Modifier.fillMaxSize(), color = Color.Black, contentColor = Color.White) {
                    AppRoot(viewModel<MainViewModel>())
                }
            }
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        app.session.touch()
        return super.dispatchTouchEvent(ev)
    }

    /** Vault locks whenever the app leaves the foreground (except our own system pickers). */
    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations && !app.session.externalFlow) app.store.lock()
    }
}
