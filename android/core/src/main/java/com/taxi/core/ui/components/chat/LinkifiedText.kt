package com.taxi.core.ui.components.chat

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle

@Composable
fun LinkifiedText(text: String, textColor: Color) {
    val context = LocalContext.current
    val matcher = android.util.Patterns.WEB_URL.matcher(text)
    val annotatedString = buildAnnotatedString {
        var lastIndex = 0
        while (matcher.find()) {
            val start = matcher.start()
            val end = matcher.end()
            append(AnnotatedString(text.substring(lastIndex, start), spanStyle = SpanStyle(color = textColor)))

            val visibleUrl = text.substring(start, end)
            val fullUrl = if (visibleUrl.startsWith("http://") || visibleUrl.startsWith("https://")) {
                visibleUrl
            } else {
                "http://$visibleUrl"
            }
            val link = LinkAnnotation.Url(
                url = fullUrl,
                styles = TextLinkStyles(
                    style = SpanStyle(color = Color.Blue, textDecoration = TextDecoration.Underline)
                )
            ) { annotation ->
                val url = (annotation as LinkAnnotation.Url).url
                try {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                } catch (_: Exception) {
                    Toast.makeText(context, "URL ဖွင့်၍မရပါ", Toast.LENGTH_SHORT).show()
                }
            }
            withLink(link) { append(visibleUrl) }
            lastIndex = end
        }
        withStyle(SpanStyle(color = textColor)) {
            append(text.substring(lastIndex))
        }
    }

    SelectionContainer {
        Text(text = annotatedString)
    }
}
