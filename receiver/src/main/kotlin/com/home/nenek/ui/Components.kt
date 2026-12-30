package com.home.nenek.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

val Neon = Color(0xFF39FF14)
val Warning = Color(0xFFFFD60A)
val Failure = Color(0xFFFF453A)
val Surface = Color(0xFF141414)
val Muted = Color(0xFFA0A0A0)

enum class Level(val color: Color) { OK(Neon), WARN(Warning), FAIL(Failure), INFO(Muted) }

@Composable
fun NenekTheme(content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = darkColorScheme(
        primary = Neon,
        onPrimary = Color.Black,
        background = Color.Black,
        onBackground = Color.White,
        surface = Surface,
        onSurface = Color.White,
        secondary = Neon,
        onSecondary = Color.Black,
    ),
    content = content,
)

/** Black scrolling page with a title and an optional way back. */
@Composable
fun Page(title: String, onBack: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Column(
            Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (onBack != null) {
                Text(
                    "Back",
                    color = Neon,
                    fontSize = 16.sp,
                    modifier = Modifier.clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = onBack)
                        .padding(horizontal = 4.dp, vertical = 12.dp),
                )
            }
            Text(title, color = Color.White, fontSize = 34.sp, fontWeight = FontWeight.SemiBold)
            content()
        }
    }
}

@Composable
fun Panel(content: @Composable ColumnScope.() -> Unit) = Column(
    Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(Surface).padding(vertical = 8.dp),
    content = content,
)

@Composable
fun Dot(level: Level) = Box(Modifier.size(12.dp).clip(CircleShape).background(level.color))

/** Label on the left, value on the right, state shown by colour and by words. */
@Composable
fun StatusRow(label: String, value: String, level: Level, onClick: (() -> Unit)? = null) = Row(
    Modifier
        .fillMaxWidth()
        .then(if (onClick == null) Modifier else Modifier.clickable(onClick = onClick))
        .heightIn(min = 52.dp)
        .padding(horizontal = 18.dp, vertical = 10.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Dot(level)
    Spacer(Modifier.width(14.dp))
    Text(label, color = Color.White, fontSize = 16.sp, modifier = Modifier.weight(0.9f))
    Text(
        value,
        color = if (level == Level.INFO) Color.White else level.color,
        fontSize = 15.sp,
        textAlign = TextAlign.End,
        modifier = Modifier.weight(1.2f),
    )
}

/** A row that opens something or changes a setting. */
@Composable
fun ActionRow(title: String, value: String = "", onClick: () -> Unit) = Row(
    Modifier
        .fillMaxWidth()
        .clickable(role = Role.Button, onClick = onClick)
        .heightIn(min = 56.dp)
        .padding(horizontal = 18.dp, vertical = 12.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Text(title, color = Color.White, fontSize = 17.sp, modifier = Modifier.weight(1f))
    if (value.isNotEmpty()) {
        Spacer(Modifier.width(12.dp))
        Text(value, color = Neon, fontSize = 15.sp, textAlign = TextAlign.End, modifier = Modifier.weight(1f))
    }
}

@Composable
fun BigButton(text: String, filled: Boolean = true, enabled: Boolean = true, onClick: () -> Unit) {
    val shape = RoundedCornerShape(28.dp)
    val tint = if (enabled) Neon else Muted
    Box(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .then(if (filled) Modifier.background(tint) else Modifier.border(1.5.dp, tint, shape))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 56.dp)
            .padding(16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = if (filled) Color.Black else tint, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
    }
}

@Composable
fun Note(text: String, color: Color = Muted) = Text(text, color = color, fontSize = 15.sp, lineHeight = 21.sp)
