package com.chris.mingalarpar.ui.components.orders

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import com.chris.mingalarpar.utils.CustomerBookingNotePolicy

/** Preserve the complete ordinary note while highlighting its visible requirement tags. */
@Composable
fun CustomerBookingNoteText(note: String, prefix: String = "Customer မှတ်ချက်: ", fontSize: TextUnit = 13.sp) {
    val text = prefix + note
    Text(buildAnnotatedString {
        append(text)
        CustomerBookingNotePolicy.labels.forEach { label ->
            val tag = "[$label]"
            var start = text.indexOf(tag)
            while (start >= 0) {
                val goods = label == "ကုန်ပို"
                addStyle(SpanStyle(
                    color = if (goods) Color(0xFFC62828) else Color(0xFF6D4C00),
                    background = if (goods) Color(0xFFFFEBEE) else Color(0xFFFFF3CD),
                    fontWeight = FontWeight.Bold
                ), start, start + tag.length)
                start = text.indexOf(tag, start + tag.length)
            }
        }
    }, color = MaterialTheme.colorScheme.onSurface, fontSize = fontSize)
}
