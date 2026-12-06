package com.chris.mingalarpar.ui.screens.driver.meter

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PinDrop
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color

/** Presentation only. Existing MeterViewModel owns the unchanged rate and charge key. */
@Composable
fun SingleStopMapButton(modifier: Modifier, count: Int, isEnglish: Boolean, onClick: () -> Unit) {
    SmallFloatingActionButton(onClick = onClick, modifier = modifier, containerColor = Color.White, contentColor = Color(0xFFC81E1E)) {
        BadgedBox(badge = { if (count > 0) Badge { Text(count.toString()) } }) {
            Icon(Icons.Default.PinDrop, contentDescription = if (isEnglish) "Single stop" else "တစ်ပင်ထောက်")
        }
    }
}

@Composable
fun SingleStopDialog(count: Int, isEnglish: Boolean, onAdd: () -> Unit, onRemove: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(if (isEnglish) "Single stop" else "တစ်ပင်ထောက်") },
        text = { Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            OutlinedButton(onClick = onRemove, enabled = count > 0) { Text("−") }
            Text(count.toString(), style = MaterialTheme.typography.headlineMedium)
            OutlinedButton(onClick = onAdd, enabled = count < 100) { Text("+") }
        } },
        confirmButton = { TextButton(onClick = onDismiss) { Text(if (isEnglish) "Done" else "ပြီးပြီ") } }
    )
}
