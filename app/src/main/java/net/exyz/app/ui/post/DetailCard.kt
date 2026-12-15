package net.exyz.app.ui.post

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

// Rows can form one continuous card without giving up lazy list recycling.
@Composable
internal fun DetailCard(top: Boolean = true, bottom: Boolean = true, content: @Composable ColumnScope.() -> Unit) {
    val start = if (top) 18.dp else 0.dp
    val end = if (bottom) 18.dp else 0.dp
    Surface(
        modifier = Modifier.widthIn(max = 800.dp).fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, top = if (top) 12.dp else 0.dp),
        shape = RoundedCornerShape(start, start, end, end),
        color = MaterialTheme.colorScheme.surface,
    ) { Column(content = content) }
}
