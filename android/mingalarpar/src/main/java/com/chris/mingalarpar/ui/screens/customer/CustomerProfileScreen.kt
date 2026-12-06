package com.chris.mingalarpar.ui.screens.customer

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.chris.mingalarpar.core.backend.V39BusinessApi
import com.taxi.core.models.UserAccount
import com.chris.mingalarpar.utils.SessionEventGate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

private fun customerPhotoBytes(context: android.content.Context, uri: Uri): ByteArray {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    context.contentResolver.openInputStream(uri).use { BitmapFactory.decodeStream(it, null, bounds) }
    require(bounds.outWidth > 0 && bounds.outHeight > 0) { "ပုံ ဖတ်မရပါ" }
    val options = BitmapFactory.Options().apply {
        inSampleSize = 1
        while (bounds.outWidth / inSampleSize > 512 || bounds.outHeight / inSampleSize > 512) inSampleSize *= 2
    }
    val bitmap = context.contentResolver.openInputStream(uri).use { BitmapFactory.decodeStream(it, null, options) }
        ?: error("ပုံ ဖတ်မရပါ")
    return try {
        ByteArrayOutputStream().use { output ->
            require(bitmap.compress(Bitmap.CompressFormat.JPEG, 80, output))
            output.toByteArray().also { require(it.size <= 200_000) { "ပုံ အရွယ်အစား ကြီးလွန်းပါသည်" } }
        }
    } finally { bitmap.recycle() }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CustomerProfileScreen(account: UserAccount?, onBack: () -> Unit,
    onSaved: (String, String) -> Unit, onRelogin: () -> Unit) {
    val context = LocalContext.current
    val epoch by SessionEventGate.sessionEpoch.collectAsState()
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    var name by remember(account?.userId, epoch) { mutableStateOf(account?.driverName.orEmpty()) }
    var phone by remember(account?.userId, epoch) { mutableStateOf(account?.phone.orEmpty()) }
    var imageUrl by remember(account?.userId, epoch) { mutableStateOf("") }
    var photo by remember(account?.userId, epoch) { mutableStateOf<ByteArray?>(null) }
    var ready by remember(account?.userId, epoch) { mutableStateOf(false) }
    var busy by remember(account?.userId, epoch) { mutableStateOf(false) }
    var error by remember(account?.userId, epoch) { mutableStateOf<String?>(null) }
    var retry by remember(account?.userId, epoch) { mutableStateOf(0) }
    LaunchedEffect(account?.userId, epoch, retry) {
        if (epoch.isBlank()) return@LaunchedEffect
        val expected = epoch
        try {
            val profile = V39BusinessApi.call("CUSTOMER_PROFILE_GET", expectedSessionEpoch = expected).getJSONObject("profile")
            require(profile.getString("userId") == account?.userId)
            SessionEventGate.runIfCurrent(expected) {
                name = profile.getString("name"); phone = profile.getString("phone")
                imageUrl = profile.optString("profileImageUrl"); ready = true; error = null
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { SessionEventGate.runIfCurrent(expected) { error = "Profile မရသေးပါ • Retry နှိပ်ပါ" } }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null && !busy) {
            val expected = epoch
            scope.launch {
                try {
                    val bytes = withContext(Dispatchers.IO) { customerPhotoBytes(context, uri) }
                    SessionEventGate.runIfCurrent(expected) { photo = bytes; error = null }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { SessionEventGate.runIfCurrent(expected) { error = "ပုံ ရွေးမရပါ • အခြားပုံ ရွေးပါ" } }
            }
        }
    }
    fun save() {
        val cid = account?.userId ?: return
        val originalPhone = account.phone
        if (!ready || busy || epoch.isBlank()) return
        val expected = epoch; val nextName = name.trim(); val nextPhone = phone.trim(); val nextPhoto = photo
        busy = true; error = null
        scope.launch {
            var uploadedId: String? = null
            try {
                require(nextName.isNotBlank() && nextName.length <= 80 && nextPhone.matches(Regex("09\\d{7,9}")))
                if (nextPhoto != null) {
                    val id = "cpf_" + cid.replace(Regex("[^A-Za-z0-9]"), "") + "_" + UUID.randomUUID().toString().replace("-", "").take(20)
                    require(id.length <= 36)
                    withContext(Dispatchers.IO) {
                        val temp = File.createTempFile("customer_profile_", ".jpg", context.cacheDir)
                        try { temp.writeBytes(nextPhoto)
                            com.chris.mingalarpar.core.backend.V39IsolatedFunctionsExecutor.uploadCustomerProfilePhoto(id, temp)
                            uploadedId = id
                        } finally { temp.delete() }
                    }
                }
                check(SessionEventGate.isCurrent(expected))
                val payload = JSONObject().put("name", nextName).put("phone", nextPhone)
                uploadedId?.let { payload.put("photoFileId", it) }
                val result = V39BusinessApi.call("CUSTOMER_PROFILE_UPDATE", payload, expectedSessionEpoch = expected)
                val profile = result.getJSONObject("profile")
                require(profile.getString("userId") == cid)
                SessionEventGate.runIfCurrent(expected) {
                    context.getSharedPreferences("MingalarParTaxiPrefs", android.content.Context.MODE_PRIVATE).edit()
                        .putString("customer_avatar_$cid", profile.optString("profileImageUrl")).apply()
                    if (result.optBoolean("reloginRequired") || profile.getString("phone") != originalPhone) onRelogin()
                    else onSaved(cid, profile.getString("name"))
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { SessionEventGate.runIfCurrent(expected) {
                val code = (failure as? com.taxi.core.backend.V39BackendException)?.code
                error = when (code) {
                    "CUSTOMER_PHONE_ACTIVE_RIDE" -> "လက်ရှိခရီးကို ပြီးဆုံး/ဖျက်သိမ်းပြီးမှ ဖုန်းနံပါတ် ပြောင်းနိုင်ပါသည်"
                    "PHONE_ALREADY_REGISTERED" -> "ဒီဖုန်းနံပါတ်ကို အခြားအကောင့်တွင် သုံးထားပါသည်"
                    else -> "သိမ်းမရသေးပါ • နာမည်နှင့် ဖုန်းနံပါတ်ကို စစ်ပြီး ထပ်ကြိုးစားပါ"
                }
            } }
            finally {
                // A failed response can follow a committed server write. Keep the uploaded photo;
                // never delete a potentially referenced avatar after a network failure.
                SessionEventGate.runIfCurrent(expected) { busy = false }
            }
        }
    }
    Scaffold(containerColor = MaterialTheme.colorScheme.background,
        topBar = { MingalarCustomerTopBar("Profile", { if (!busy) onBack() }) }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary) {
                Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (photo != null || imageUrl.isNotBlank()) AsyncImage(model = photo ?: imageUrl,
                        contentDescription = "Profile photo", modifier = Modifier.size(88.dp).clip(CircleShape), contentScale = ContentScale.Crop)
                    else Surface(Modifier.size(88.dp), shape = CircleShape, color = MaterialTheme.colorScheme.surface) {
                        Box(contentAlignment = Alignment.Center) { MingalarCustomerEmblem() }
                    }
                    Text(name.ifBlank { "Customer" }, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text("ID: ${account?.userId.orEmpty()}", style = MaterialTheme.typography.bodySmall)
                }
            }
            OutlinedButton(onClick = { picker.launch("image/*") }, enabled = ready && !busy) { Text("Profile ပုံ ပြောင်းမည်") }
            OutlinedTextField(value = name, onValueChange = { name = it.take(80) }, label = { Text("နာမည်") }, enabled = ready && !busy, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = phone, onValueChange = { phone = it.filter(Char::isDigit).take(11) }, label = { Text("ဖုန်းနံပါတ်") }, enabled = ready && !busy, singleLine = true, modifier = Modifier.fillMaxWidth())
            Text("ဖုန်းနံပါတ် ပြောင်းလျှင် နံပါတ်အသစ်နှင့် ပြန်ဝင်ရပါမည်။ ID နှင့် Wallet ဆက်ရှိပါမည်။", style = MaterialTheme.typography.bodySmall)
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (!ready) TextButton(onClick = { retry++ }) { Text("Retry") }
            Button(onClick = { save() }, enabled = ready && !busy, modifier = Modifier.fillMaxWidth()) { Text(if (busy) "သိမ်းနေပါသည်…" else "Save") }
        }
    }
}
