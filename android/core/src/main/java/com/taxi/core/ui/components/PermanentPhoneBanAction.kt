package com.taxi.core.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import com.taxi.core.backend.Backend
import com.taxi.core.session.Session
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.UUID

/** Only render from a SuperAdmin surface. Server repeats every permission check. */
@Composable
fun PermanentPhoneBanAction(accountId: String, label: String, accountKind: String = "UserAccount", customerUserId: String? = null, onChanged: (Long) -> Unit) {
    var open by remember(accountId) { mutableStateOf(false) }
    var busy by remember(accountId) { mutableStateOf(false) }
    var enabled by remember(accountId) { mutableStateOf(false) }
    var permanentlyBanned by remember(accountId) { mutableStateOf(false) }
    var reason by remember(accountId) { mutableStateOf("") }
    var error by remember(accountId) { mutableStateOf<String?>(null) }
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    val epoch = remember(accountId) { Session.snapshot()?.epoch.orEmpty() }
    val operationKey = remember(accountId, reason, permanentlyBanned) { UUID.randomUUID().toString() }
    var resolvedId by remember(accountId, customerUserId) { mutableStateOf(accountId) }
    var resolvedKind by remember(accountId, customerUserId) { mutableStateOf(accountKind) }
    OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
        Text("ဖုန်းနံပါတ် အပြီးပိတ်ခြင်း (Permanent Ban)")
    }
    if (open) {
        LaunchedEffect(accountId, accountKind) {
            busy = true
            try {
                if (resolvedId.isBlank() && !customerUserId.isNullOrBlank()) {
                    val target = Backend.call("CUSTOMER_PERMANENT_BAN_TARGET", JSONObject().put("userId", customerUserId), expectedSessionEpoch = epoch)
                    resolvedId = target.getString("accountId")
                    resolvedKind = target.getString("accountKind")
                }
                val result = Backend.call("ACCOUNT_PERMANENT_BAN_STATUS",
                    JSONObject().put("accountId", resolvedId).put("accountKind", resolvedKind), expectedSessionEpoch = epoch)
                permanentlyBanned = result.optBoolean("permanentlyBanned")
                enabled = result.optBoolean("enabled")
                if (!enabled) error = "ဒီ Testing backend မှာ phone-ban protection မဖွင့်ရသေးပါ။"
            } catch (cancel: CancellationException) { throw cancel }
            catch (failure: Exception) { error = failure.message ?: "Backend စစ်ဆေးမရသေးပါ။"; enabled = false }
            finally { busy = false }
        }
        AlertDialog(
            onDismissRequest = { if (!busy) open = false },
            title = { Text(if (permanentlyBanned) "Permanent Ban ဖြုတ်မည်လား" else "ဖုန်းနံပါတ်ကို အပြီးပိတ်မည်လား") },
            text = {
                Column {
                    Text(label)
                    Text("ဒီ app မှာ ယခုဖုန်းနံပါတ်နဲ့ login / account အသစ်ဖွင့်ခြင်းကို ပိတ်မည်။ Wallet နဲ့ ခရီးမှတ်တမ်း မဖျက်ပါ။")
                    OutlinedTextField(value = reason, onValueChange = { reason = it.take(500) },
                        enabled = !busy, label = { Text("အကြောင်းပြချက်") }, modifier = Modifier.fillMaxWidth())
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    if (busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                TextButton(enabled = enabled && !busy && reason.trim().length >= 3, onClick = {
                    scope.launch {
                        busy = true
                        error = null
                        try {
                            val result = Backend.call(
                                if (permanentlyBanned) "ACCOUNT_ADMIN_LIFT_PERMANENT_BAN" else "ACCOUNT_ADMIN_PERMANENT_BAN",
                                JSONObject().put("accountId", resolvedId).put("accountKind", resolvedKind)
                                    .put("reason", reason.trim()).put("operationKey", operationKey), expectedSessionEpoch = epoch)
                            Session.requireCurrent(epoch)
                            open = false
                            onChanged(result.optLong("bannedUntil"))
                        } catch (cancel: CancellationException) { throw cancel }
                        catch (failure: Exception) { error = failure.message ?: "မအောင်မြင်သေးပါ။ ထပ်ကြိုးစားပါ။" }
                        finally { busy = false }
                    }
                }) { Text(if (permanentlyBanned) "အပြီးပိတ်ထားခြင်း ဖြုတ်မည်" else "အတည်ပြုပြီး အပြီးပိတ်မည်") }
            },
            dismissButton = { TextButton(enabled = !busy, onClick = { open = false }) { Text("မလုပ်တော့ပါ") } }
        )
    }
}
