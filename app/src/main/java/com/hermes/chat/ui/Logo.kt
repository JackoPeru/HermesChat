package com.hermes.chat.ui

import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.res.painterResource
import com.hermes.chat.R

/** Il mark di HermesChat: bolla di chat alata. Tracciato vettoriale proprietario. */
@Composable
fun Wordmark(modifier: Modifier = Modifier, color: androidx.compose.ui.graphics.Color) {
    Image(
        painter = painterResource(R.drawable.ic_mark),
        contentDescription = null,
        colorFilter = ColorFilter.tint(color),
        modifier = modifier,
    )
}
