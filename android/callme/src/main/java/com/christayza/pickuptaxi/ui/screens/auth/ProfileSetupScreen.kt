package com.christayza.pickuptaxi.ui.screens.auth

import android.annotation.SuppressLint
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.taxi.core.models.DriverProfile
import com.christayza.pickuptaxi.ui.components.media.rememberBase64ImageBitmap
import com.christayza.pickuptaxi.ui.theme.PrimaryColor
import com.christayza.pickuptaxi.ui.theme.SecondaryColor
import com.christayza.pickuptaxi.utils.AppwriteClient
import io.appwrite.ID
import io.appwrite.Query
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileSetupScreen(phone: String, currentProfile: DriverProfile?, onSave: (DriverProfile) -> Unit) {
    var name by remember { mutableStateOf(currentProfile?.name ?: "") }
    var licenseNo by remember { mutableStateOf(currentProfile?.licenseNo ?: "") }
    var carType by remember { mutableStateOf(currentProfile?.carType ?: "") }
    var carNo by remember { mutableStateOf(currentProfile?.carNo ?: "") }
    var township by remember { mutableStateOf(currentProfile?.township ?: "") }
    var hasCng by remember { mutableStateOf(currentProfile?.hasCng ?: false) }
    var profilePicBase64 by remember { mutableStateOf(currentProfile?.profilePicBase64 ?: "") }

    var isSaving by remember { mutableStateOf(false) }
    val context = LocalContext.current

    val photoScope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    val imagePickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        uri ?: return@rememberLauncherForActivityResult
        photoScope.launch {
            val scaled = runCatching { com.christayza.pickuptaxi.utils.ImageScale.decodeScaled(context, uri) }.getOrNull()
            if (scaled == null) { Toast.makeText(context, "ပုံရွေးချယ်ရာတွင် အမှားရှိပါသည်", Toast.LENGTH_SHORT).show(); return@launch }
            profilePicBase64 = com.christayza.pickuptaxi.utils.ImageScale.jpegBase64(scaled)
        }
    }

    val profileBitmap = rememberBase64ImageBitmap(profilePicBase64, maxEdge = 400)

    Scaffold(topBar = { TopAppBar(title = { Text("ကိုယ်ရေးအချက်အလက် သတ်မှတ်ရန်", fontWeight = FontWeight.Bold, color = PrimaryColor) }, colors = TopAppBarDefaults.topAppBarColors(containerColor = SecondaryColor)) }) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding).navigationBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {

            Box(contentAlignment = Alignment.BottomEnd, modifier = Modifier.padding(bottom = 8.dp)) {
                Box(
                    modifier = Modifier
                        .size(100.dp)
                        .background(Color(0xFFE0E0E0), CircleShape)
                        .clip(CircleShape)
                        .clickable { imagePickerLauncher.launch("image/*") },
                    contentAlignment = Alignment.Center
                ) {
                    if (profileBitmap != null) {
                        Image(profileBitmap, "Profile", modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    } else if (profilePicBase64.isEmpty()) {
                        @SuppressLint("DiscouragedApi") val logoResId = context.resources.getIdentifier("logo", "drawable", context.packageName)
                        if (logoResId != 0) Image(painterResource(logoResId), "Default Logo", modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        else Icon(Icons.Default.AccountCircle, "Profile", tint = Color.Gray, modifier = Modifier.size(60.dp))
                    } else {
                        CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.dp, color = PrimaryColor)
                    }
                }

                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .background(PrimaryColor, CircleShape)
                        .clickable { imagePickerLauncher.launch("image/*") }
                        .padding(6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.Edit, contentDescription = "Edit Profile Picture", tint = Color.White)
                }
            }

            Text("Profile ပုံ ပြောင်းရန် နှိပ်ပါ", fontSize = 12.sp, color = Color.Gray)
            Spacer(modifier = Modifier.height(24.dp))

            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("အမည် *") },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                trailingIcon = { Icon(Icons.Default.Edit, contentDescription = "Edit Name", tint = PrimaryColor) }
            )
            Spacer(modifier = Modifier.height(12.dp))
            OutlinedTextField(value = licenseNo, onValueChange = { licenseNo = it }, label = { Text("လိုင်စင်နံပါတ်") }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), trailingIcon = { Icon(Icons.Default.Edit, contentDescription = "Edit", tint = Color.Gray) })
            Spacer(modifier = Modifier.height(12.dp))
            OutlinedTextField(value = carType, onValueChange = { carType = it }, label = { Text("ကားအမျိုးအစား * (ဥပမာ - Honda Fit)") }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), trailingIcon = { Icon(Icons.Default.Edit, contentDescription = "Edit", tint = Color.Gray) })
            Spacer(modifier = Modifier.height(12.dp))
            OutlinedTextField(value = carNo, onValueChange = { carNo = it }, label = { Text("ကားနံပါတ် *") }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), trailingIcon = { Icon(Icons.Default.Edit, contentDescription = "Edit", tint = Color.Gray) })
            Spacer(modifier = Modifier.height(12.dp))
            OutlinedTextField(value = township, onValueChange = { township = it }, label = { Text("မြို့နယ်") }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), trailingIcon = { Icon(Icons.Default.Edit, contentDescription = "Edit", tint = Color.Gray) })
            Spacer(modifier = Modifier.height(12.dp))
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = hasCng, onCheckedChange = { hasCng = it }, colors = CheckboxDefaults.colors(checkedColor = PrimaryColor))
                Text("CNG တပ်ဆင်ထားပါသလား?")
            }
            Spacer(modifier = Modifier.height(32.dp))
            Button(
                onClick = {
                    if (name.isNotBlank() && carNo.isNotBlank() && carType.isNotBlank()) {
                        isSaving = true
                        photoScope.launch {
                            try {
                                withContext(Dispatchers.IO) {
                                    val profileQuery = AppwriteClient.databases.listDocuments(
                                        databaseId = AppwriteClient.DATABASE_ID,
                                        collectionId = AppwriteClient.COL_DRIVERS,
                                        queries = listOf(Query.equal("phone", phone), Query.limit(1))
                                    )

                                    val data = mapOf(
                                        "phone" to phone,
                                        "name" to name,
                                        "licenseNo" to licenseNo,
                                        "carType" to carType,
                                        "carNo" to carNo,
                                        "township" to township,
                                        "hasCng" to hasCng,
                                        "profilePicBase64" to profilePicBase64
                                    )

                                    if (profileQuery.documents.isNotEmpty()) {
                                        AppwriteClient.databases.updateDocument(
                                            databaseId = AppwriteClient.DATABASE_ID,
                                            collectionId = AppwriteClient.COL_DRIVERS,
                                            documentId = profileQuery.documents.first().id,
                                            data = data
                                        )
                                    } else {
                                        AppwriteClient.databases.createDocument(
                                            databaseId = AppwriteClient.DATABASE_ID,
                                            collectionId = AppwriteClient.COL_DRIVERS,
                                            documentId = ID.unique(),
                                            data = data
                                        )
                                    }

                                    val userQuery = AppwriteClient.databases.listDocuments(
                                        databaseId = AppwriteClient.DATABASE_ID,
                                        collectionId = AppwriteClient.COL_USERS,
                                        queries = listOf(Query.equal("phone", phone), Query.limit(1))
                                    )
                                    if (userQuery.documents.isNotEmpty()) {
                                        AppwriteClient.databases.updateDocument(
                                            databaseId = AppwriteClient.DATABASE_ID,
                                            collectionId = AppwriteClient.COL_USERS,
                                            documentId = userQuery.documents.first().id,
                                            data = mapOf("name" to name)
                                        )
                                    }
                                }

                                isSaving = false
                                Toast.makeText(context, "Profile အောင်မြင်စွာ ပြင်ဆင်သိမ်းဆည်းပြီးပါပြီ", Toast.LENGTH_SHORT).show()
                                onSave(DriverProfile(phone, name, licenseNo, carType, carNo, township, hasCng, profilePicBase64))
                            } catch (e: Exception) {
                                isSaving = false
                                Toast.makeText(context, "အမှားအယွင်းဖြစ်ပေါ်နေပါသည်: ${e.message}", Toast.LENGTH_LONG).show()
                            }
                        }
                    } else {
                        Toast.makeText(context, "အမည်၊ ကားအမျိုးအစား နှင့် ကားနံပါတ် မဖြစ်မနေ ထည့်ပါ။", Toast.LENGTH_SHORT).show()
                    }
                },
                modifier = Modifier.fillMaxWidth().height(54.dp),
                colors = ButtonDefaults.buttonColors(containerColor = PrimaryColor),
                shape = RoundedCornerShape(12.dp),
                enabled = !isSaving
            ) {
                Text(if (isSaving) "သိမ်းဆည်းနေသည်..." else "သိမ်းဆည်းပြီး ရှေ့ဆက်မည်", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = SecondaryColor)
            }
        }
    }
}