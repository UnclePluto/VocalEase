package com.vocaease.patient.feature.auth

import android.view.WindowManager.LayoutParams
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp

@Composable
internal fun AuthForm(modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    val window = LocalActivity.current?.window
    val view = LocalView.current
    if (window != null) {
        DisposableEffect(window, view) {
            // 系统在首次布局时也会依据原生滚动容器重新选择键盘避让方式。
            val wasScrollContainer = view.isScrollContainer
            val previous = window.attributes.softInputMode
            view.isScrollContainer = true
            @Suppress("DEPRECATION")
            val resize = (previous and LayoutParams.SOFT_INPUT_MASK_ADJUST.inv()) or
                LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            window.setSoftInputMode(resize)
            onDispose {
                view.isScrollContainer = wasScrollContainer
                window.attributes.softInputMode = previous
                window.setSoftInputMode(previous)
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 40.dp),
        verticalArrangement = Arrangement.Center,
        content = content,
    )
}
