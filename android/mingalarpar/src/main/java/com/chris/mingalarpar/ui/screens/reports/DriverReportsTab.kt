package com.chris.mingalarpar.ui.screens.reports

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chris.mingalarpar.repository.ManageUserSearchEntry
import com.chris.mingalarpar.repository.ManageUsersSearchRepository
import com.chris.mingalarpar.ui.theme.PrimaryColor
import com.chris.mingalarpar.ui.theme.SurfaceColor
import kotlinx.coroutines.launch
import java.util.Locale

@Composable
internal fun DriverReportsTab(
    currentRole: String?,
    onSelect: (ManageUserSearchEntry) -> Unit
) {
    val role = currentRole.orEmpty().replace(" ", "").replace("_", "").lowercase(Locale.ROOT)
    val allowed = role in setOf("monitor", "admin", "superadmin")
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()

    var users by remember { mutableStateOf<List<ManageUserSearchEntry>>(emptyList()) }
    var query by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf("") }

    fun reload(force: Boolean) {
        scope.launch {
            loading = true
            error = ""
            runCatching { ManageUsersSearchRepository.listDirectory(force) }
                .onSuccess { rows ->
                    users = rows
                        .filter { it.userId.isNotBlank() || it.phone.isNotBlank() }
                        .filterNot { it.phone == "0999999999" }
                        .sortedWith(compareBy<ManageUserSearchEntry> { it.userId }.thenBy { it.name })
                }
                .onFailure { error = it.message ?: "Driver list load မရပါ" }
            loading = false
        }
    }

    LaunchedEffect(allowed) {
        if (allowed) reload(force = false) else loading = false
    }

    if (!allowed) {
        Text(com.chris.mingalarpar.utils.AppText.t("Monitor / Admin / SuperAdmin only", "စောင့်ကြည့်သူ / အက်ဒမင် / စူပါအက်ဒမင်သာ"), color = com.chris.mingalarpar.ui.theme.MPBrand.Danger, modifier = Modifier.padding(12.dp))
        return
    }

    val needle = query.trim()
    val visible = remember(users, needle) {
        if (needle.isBlank()) users
        else users.filter { row ->
            row.userId.contains(needle, ignoreCase = true) ||
                row.name.contains(needle, ignoreCase = true) ||
                row.phone.contains(needle, ignoreCase = true) ||
                row.carNo.contains(needle, ignoreCase = true)
        }
    }

    Column(Modifier.fillMaxWidth()) {
        ReportSectionTitle(
            "Driver Reports",
            "User ကိုရွေးပြီး လက်ရှိ Individual / Personal Report page အတိုင်း ကြည့်နိုင်သည်"
        )
        OutlinedTextField(
            value = query,
            onValueChange = { query = it.take(128) },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text(com.chris.mingalarpar.utils.AppText.t("Search drivers", "ယာဉ်မောင်း ရှာရန်")) },
            placeholder = { Text(com.chris.mingalarpar.utils.AppText.t("User ID / Name / Phone / Car No", "အသုံးပြုသူ ID / အမည် / ဖုန်း / ကားနံပါတ်")) },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape
        )
        Spacer(Modifier.height(8.dp))

        when {
            loading -> Row(
                Modifier.fillMaxWidth().padding(18.dp),
                horizontalArrangement = Arrangement.Center
            ) { CircularProgressIndicator() }
            error.isNotBlank() -> Column(Modifier.fillMaxWidth()) {
                Text(error, color = com.chris.mingalarpar.ui.theme.MPBrand.Danger, fontSize = 12.sp)
                OutlinedButton(onClick = { reload(force = true) },
    shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape) { Text(com.chris.mingalarpar.utils.AppText.t("Retry", "ပြန်စမ်းမည်")) }
            }
            visible.isEmpty() -> Text(com.chris.mingalarpar.utils.AppText.t("No user found.", "အသုံးပြုသူ မတွေ့ပါ"), color = Color.Gray, modifier = Modifier.padding(12.dp))
            else -> visible.take(200).forEach { user ->
                Card(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 7.dp)
                        .clickable { onSelect(user) },
                    colors = CardDefaults.cardColors(containerColor = SurfaceColor),
                    shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape,
                    border = androidx.compose.foundation.BorderStroke(1.dp, com.chris.mingalarpar.ui.theme.MPBrand.Divider),
                    elevation = androidx.compose.material3.CardDefaults.cardElevation(defaultElevation = 2.dp)
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(11.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.Person, contentDescription = null, tint = PrimaryColor)
                        Column(Modifier.weight(1f).padding(start = 10.dp)) {
                            Text(user.name.ifBlank { user.userId.ifBlank { user.phone } }, fontWeight = FontWeight.Bold)
                            Text(com.chris.mingalarpar.utils.AppText.t("User ID ${user.userId} • ${user.phone}", "အသုံးပြုသူ ID ${user.userId} • ${user.phone}"), fontSize = 11.sp, color = Color.Gray)
                            Text("${user.role} • ${user.carType} ${user.carNo}".trim(), fontSize = 10.sp, color = Color.Gray)
                        }
                        Text(com.chris.mingalarpar.utils.AppText.t("View", "ကြည့်ရန်"), color = PrimaryColor, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}
