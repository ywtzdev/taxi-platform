package com.chris.mingalarpar.ui.screens.driver.dispatch

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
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
import com.chris.mingalarpar.ui.theme.PrimaryColor

@Composable
fun DispatchDriverDialog(
    driverProfilesList: List<DriverProfile>,
    selectedExcludedDrivers: Set<String>,
    onDismiss: () -> Unit,
    onSelectionChange: (Set<String>) -> Unit,
    driverIdsByPhone: Map<String, String> = emptyMap(),
    loading: Boolean = false,
    error: String = "",
    onRetry: () -> Unit = {}
) {
    var searchQuery by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(com.chris.mingalarpar.utils.AppText.t("Select drivers", "ယာဉ်မောင်းများကို ရွေးချယ်ပါ"), fontWeight = FontWeight.Bold) },
        text = {
            Column(modifier = Modifier.fillMaxWidth().fillMaxHeight(0.7f)) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    label = { Text(com.chris.mingalarpar.utils.AppText.t("Search by name, ID or phone", "အမည်၊ ID သို့မဟုတ် ဖုန်းဖြင့် ရှာရန်")) },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = com.chris.mingalarpar.utils.AppText.t("Search", "ရှာရန်")) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                )
                Spacer(modifier = Modifier.height(8.dp))
                if (loading) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                if (error.isNotBlank()) {
                    Text(error, color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = onRetry) { Text("ထပ်စမ်းမည်") }
                }

                val filteredDrivers = remember(driverProfilesList, driverIdsByPhone, searchQuery) {
                    driverProfilesList.filter {
                        DriverSearchPolicy.matches(it.name, driverIdsByPhone[it.phone].orEmpty(), it.phone, searchQuery)
                    }
                }
                LazyColumn(modifier = Modifier.weight(1f)) {
                    itemsIndexed(
                        items = filteredDrivers,
                        key = { index, driver -> driver.phone.ifBlank { "driver_${index}_${driver.name}" } }
                    ) { _, driver ->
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
                                Text(listOfNotNull(driverIdsByPhone[driver.phone]?.let { "ID: $it" }, driver.phone).joinToString(" · "), color = Color.Gray, fontSize = 14.sp)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onDismiss,
                colors = ButtonDefaults.buttonColors(containerColor = PrimaryColor),
                shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape
            ) {
                Text(com.chris.mingalarpar.utils.AppText.t("Confirm", "အတည်ပြုမည်"), color = Color.White)
            }
        },
        shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape,
        containerColor = com.chris.mingalarpar.ui.theme.MPBrand.SurfaceSoft
    )
}
