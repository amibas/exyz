package net.exyz.app.ui.post

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import net.exyz.app.ui.theme.LocalCornerScale
import net.exyz.app.ui.theme.appCornerShape

// Rows can form one continuous card without giving up lazy list recycling.
@Composable
internal fun DetailCard(top: Boolean = true, bottom: Boolean = true, content: @Composable ColumnScope.() -> Unit) {
    val start = if (top) 18.dp else 0.dp
    val end = if (bottom) 18.dp else 0.dp
    val cornerScale = LocalCornerScale.current
    Surface(
        modifier = Modifier.widthIn(max = 800.dp).fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, top = if (top) 12.dp else 0.dp),
        shape = appCornerShape(cornerScale, topStart = start, topEnd = start, bottomEnd = end, bottomStart = end),
        color = MaterialTheme.colorScheme.surface,
    ) { Column(content = content) }
}
