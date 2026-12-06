package com.christayza.pickuptaxi.ui.screens.driver.dispatch

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.taxi.core.models.DriverProfile
import com.christayza.pickuptaxi.ui.theme.PrimaryColor

@Composable
fun DispatchDriverDialog(
    driverProfilesList: List<DriverProfile>,
    selectedExcludedDrivers: Set<String>,
    onDismiss: () -> Unit,
    onSelectionChange: (Set<String>) -> Unit,
    isLoading: Boolean = false
) {
    var searchQuery by remember { mutableStateOf("") }
    val keyedDrivers = remember(driverProfilesList, searchQuery) {
        val filtered = driverProfilesList.filter {
            it.name.contains(searchQuery, ignoreCase = true) || it.phone.contains(searchQuery)
        }
        val seen = HashMap<String, Int>(filtered.size)
        filtered.map { driver ->
            val base = driver.phone.ifBlank { driver.name }
            val count = (seen[base] ?: 0) + 1
            seen[base] = count
            val uniqueKey = if (count == 1) base else "$base#$count"
            uniqueKey to driver
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("ယာဉ်မောင်းများကို ရွေးချယ်ပါ", fontWeight = FontWeight.Bold) },
        text = {
            Column(modifier = Modifier.fillMaxWidth().fillMaxHeight(0.7f)) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    label = { Text("အမည် သို့မဟုတ် ဖုန်းဖြင့် ရှာရန်") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = "Search") },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(8.dp)
                )
                Spacer(modifier = Modifier.height(8.dp))

                if (isLoading && driverProfilesList.isEmpty()) {
                    Box(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(color = PrimaryColor)
                    }
                } else {
                    LazyColumn(modifier = Modifier.weight(1f)) {
                        items(keyedDrivers, key = { it.first }) { (_, driver) ->
                            val isSelected = selectedExcludedDrivers.contains(driver.phone)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        val newSelection = if (isSelected) {
                                            selectedExcludedDrivers - driver.phone
                                        } else {
                                            selectedExcludedDrivers + driver.phone
                                        }
                                        onSelectionChange(newSelection)
                                    }
                                    .padding(vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = isSelected,
                                    onCheckedChange = null,
                                    colors = CheckboxDefaults.colors(checkedColor = PrimaryColor)
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Column {
                                    Text(driver.name, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                                    Text(driver.phone, color = Color.Gray, fontSize = 14.sp)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onDismiss,
                colors = ButtonDefaults.buttonColors(containerColor = PrimaryColor)
            ) {
                Text("အတည်ပြုမည်", color = Color.White)
            }
        }
    )
}