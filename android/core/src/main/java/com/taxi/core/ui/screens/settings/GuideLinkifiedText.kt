package com.taxi.core.ui.screens.settings

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.TextUnit

@Composable
fun GuideLinkifiedText(
    text: String,
    modifier: Modifier = Modifier,
    color: Color,
    fontSize: TextUnit,
    lineHeight: TextUnit
) {
    val context = LocalContext.current
    val matcher = android.util.Patterns.WEB_URL.matcher(text)
    val annotated = buildAnnotatedString {
        var last = 0
        while (matcher.find()) {
            val start = matcher.start()
            val end = matcher.end()
            withStyle(SpanStyle(color = color)) { append(text.substring(last, start)) }
            val visible = text.substring(start, end)
            val full = if (visible.startsWith("http://") || visible.startsWith("https://")) visible else "https://$visible"
            val link = LinkAnnotation.Url(
                url = full,
                styles = TextLinkStyles(style = SpanStyle(color = Color(0xFF1565C0), textDecoration = TextDecoration.Underline))
            ) { annotation ->
                val url = (annotation as LinkAnnotation.Url).url
                try { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                catch (_: Exception) { Toast.makeText(context, "URL ဖွင့်၍မရပါ", Toast.LENGTH_SHORT).show() }
            }
            withLink(link) { append(visible) }
            last = end
        }
        withStyle(SpanStyle(color = color)) { append(text.substring(last)) }
    }
    SelectionContainer {
        Text(text = annotated, modifier = modifier, fontSize = fontSize, lineHeight = lineHeight)
    }
}
