package io.github.brunohp89.portfolio.ui

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.brunohp89.portfolio.data.BankLogo

private fun decode(b64: String?): ImageBitmap? = b64?.let {
    runCatching { Base64.decode(it, Base64.DEFAULT).let { bytes -> BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() } }.getOrNull()
}

private fun parseColor(hex: String?): Color? = hex?.takeIf { Regex("^#[0-9a-fA-F]{6}$").matches(it) }?.let { Color(android.graphics.Color.parseColor(it)) }

/** Bank logo in a circle; without a logo, the bank's initial on its brand colour (or a neutral one). */
@Composable
fun BankAvatar(logo: BankLogo?, fallbackName: String, size: Int = 36) {
    val bitmap = remember(logo?.logo) { decode(logo?.logo) }
    val brand = parseColor(logo?.color)
    if (bitmap != null) {
        Box(Modifier.size(size.dp).clip(CircleShape).background(Color.White).padding((size / 9).dp), contentAlignment = Alignment.Center) {
            Image(bitmap, contentDescription = logo?.name)
        }
    } else {
        val bg = brand ?: MaterialTheme.colorScheme.surfaceContainerHigh
        val fg = if (brand != null) Color.White else MaterialTheme.colorScheme.onSurfaceVariant
        val letter = (logo?.name ?: fallbackName).trim().firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "?"
        Box(Modifier.size(size.dp).clip(CircleShape).background(bg), contentAlignment = Alignment.Center) {
            Text(letter, color = fg, fontWeight = FontWeight.SemiBold, fontSize = (size * 0.4).sp)
        }
    }
}
