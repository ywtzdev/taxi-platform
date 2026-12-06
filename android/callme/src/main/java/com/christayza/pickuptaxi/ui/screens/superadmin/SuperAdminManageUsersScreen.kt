package com.christayza.pickuptaxi.ui.screens.superadmin

import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.taxi.core.models.DriverProfile
import com.taxi.core.models.UserAccount
import com.christayza.pickuptaxi.ui.theme.*
import com.christayza.pickuptaxi.utils.AppwriteClient
import com.christayza.pickuptaxi.utils.formatKs
import com.christayza.pickuptaxi.utils.hashPasscode
import io.appwrite.ID
import io.appwrite.Query
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

data class SuperAdminUserWithProfile(
    val account: UserAccount,
    val profile: DriverProfile?
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SuperAdminManageUsersScreen(currentUserAccount: UserAccount?, onBack: () -> Unit) {
    BackHandler { onBack() }
    val context = LocalContext.current
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    val prefs = remember(context) { context.getSharedPreferences("CallMeTaxiPrefs", Context.MODE_PRIVATE) }
    val isEnglishMode by remember(prefs) { mutableStateOf(prefs.getBoolean("IS_ENGLISH_MODE", false)) }

    var users by remember { mutableStateOf(listOf<SuperAdminUserWithProfile>()) }
    var searchQuery by remember { mutableStateOf("") }
    var isLoading by remember { mutableStateOf(false) }

    // Pagination States
    var currentPage by remember { mutableStateOf(1) }
    var hasMore by remember { mutableStateOf(true) }
    val PAGE_LIMIT = 50

    // Sorting States
    var sortOption by remember { mutableStateOf("Newest") }
    var sortExpanded by remember { mutableStateOf(false) }

    var selectedUser by remember { mutableStateOf<SuperAdminUserWithProfile?>(null) }
    var profileUser by remember { mutableStateOf<SuperAdminUserWithProfile?>(null) }
    var showBanDialogFor by remember { mutableStateOf<SuperAdminUserWithProfile?>(null) }
    var confirmDeleteUser by remember { mutableStateOf<SuperAdminUserWithProfile?>(null) }
    var confirmResetProfileUser by remember { mutableStateOf<SuperAdminUserWithProfile?>(null) }
    var actionBusy by remember { mutableStateOf(false) }
    var searchJob by remember { mutableStateOf<Job?>(null) }

    val renderedUsers = remember(users) {
        users.filterNot {
            com.taxi.core.utils.AppVisibilityPolicy
                .isSuperAdminRole(it.account.role)
        }
    }

    suspend fun fetchUsers(queryStr: String, page: Int, sortBy: String) {

        if (queryStr.isNotBlank()) {
            isLoading = true
            try {
                val searchResults = withContext(Dispatchers.IO) {
                    com.christayza.pickuptaxi.repository.ManageUsersSearchRepository
                        .search(queryStr)
                }

                var combined = searchResults
                    .map { entry ->
                        SuperAdminUserWithProfile(
                            account = UserAccount(
                                phone = entry.phone,
                                role = entry.role,
                                userId = entry.userId,
                                firstLogin = entry.firstLogin,
                                balance = entry.balance,
                                cashWallet = entry.cashWallet,
                                passcode = "",
                                bannedUntil = entry.bannedUntil
                            ),
                            profile = DriverProfile(
                                phone = entry.phone,
                                name = entry.name,
                                licenseNo = entry.licenseNo,
                                carType = entry.carType,
                                carNo = entry.carNo,
                                township = entry.township,
                                hasCng = entry.hasCng,
                                profilePicBase64 = ""
                            )
                        )
                    }
                    .filter {
                        !it.account.role.equals("Customer", ignoreCase = true) &&
                        it.account.phone != "0999999999" &&
                            it.account.userId != currentUserAccount?.userId &&
                            !com.taxi.core.utils.AppVisibilityPolicy.isSuperAdminRole(it.account.role)
                    }

                combined = when (sortBy) {
                    "ID" -> combined.sortedBy { it.account.userId }
                    "Balance" -> combined.sortedByDescending { it.account.balance }
                    "Role" -> combined.sortedBy { it.account.role.lowercase() }
                    "Name" -> combined.sortedBy {
                        it.profile?.name?.lowercase().orEmpty()
                    }
                    else -> combined
                }

                users = combined
                hasMore = false
            } catch (error: Exception) {
                com.taxi.core.core.logging.AppLog.w("SuperAdminManageUsersSc", "Handled exception: " + error.javaClass.simpleName, error)
                users = emptyList()
                hasMore = false
            } finally {
                isLoading = false
            }
            return
        }

        withContext(Dispatchers.IO) {
            isLoading = true
            try {
                val queries = mutableListOf<String>()
                val skip = (page - 1) * PAGE_LIMIT
                queries.add(Query.limit(PAGE_LIMIT))
                queries.add(Query.offset(skip))

                if (queryStr.isNotEmpty()) {
                    queries.add(Query.search("phone", queryStr))
                }

                when (sortBy) {
                    "ID" -> queries.add(Query.orderAsc("userId"))
                    "Balance" -> queries.add(Query.orderDesc("balance"))
                    "Role" -> queries.add(Query.orderAsc("role"))
                    else -> queries.add(Query.orderDesc("\$createdAt"))
                }

                val results = AppwriteClient.databases.listDocuments(
                    databaseId = AppwriteClient.DATABASE_ID,
                    collectionId = AppwriteClient.COL_USERS,
                    queries = queries
                )

                hasMore = results.documents.size == PAGE_LIMIT

                val accounts = results.documents.map { obj ->
                    val data = obj.data
                    UserAccount(
                        objectId = obj.id,
                        phone = data["phone"] as? String ?: "",
                        role = data["role"] as? String ?: "Driver",
                        userId = data["userId"] as? String ?: "",
                        firstLogin = data["firstLogin"] as? Boolean ?: false,
                        balance = (data["balance"] as? Number)?.toInt() ?: 0,
                        cashWallet = (data["cashWallet"] as? Number)?.toInt() ?: 0,
                        driverName = (data["name"] as? String).orEmpty().ifBlank {
                            (data["driverName"] as? String).orEmpty()
                        },
                        passcode = "",
                        bannedUntil = (data["bannedUntil"] as? Number)?.toLong() ?: 0L
                    )
                }

                val phonesToFetch = accounts.map { it.phone }
                val profResults = if (phonesToFetch.isNotEmpty()) {
                    AppwriteClient.databases.listDocuments(
                        databaseId = AppwriteClient.DATABASE_ID,
                        collectionId = AppwriteClient.COL_DRIVERS,
                        queries = listOf(Query.equal("phone", phonesToFetch), Query.limit(PAGE_LIMIT))
                    ).documents
                } else emptyList()

                val profileMap = profResults.associateBy { it.data["phone"] as? String ?: "" }

                var combined = accounts.map { acc ->
                    val pObj = profileMap[acc.phone]
                    val profile = if (pObj != null) {
                        val pData = pObj.data
                        DriverProfile(
                            phone = acc.phone,
                            name = pData["name"] as? String ?: "",
                            licenseNo = pData["licenseNo"] as? String ?: "",
                            carType = pData["carType"] as? String ?: "",
                            carNo = pData["carNo"] as? String ?: "",
                            township = pData["township"] as? String ?: "",
                            hasCng = pData["hasCng"] as? Boolean ?: false,
                            profilePicBase64 = ""
                        )
                    } else null
                    SuperAdminUserWithProfile(acc, profile)
                }.filter {
                        !it.account.role.equals("Customer", ignoreCase = true) &&
                        it.account.phone != "0999999999" && it.account.userId != currentUserAccount?.userId &&
                            !com.taxi.core.utils.AppVisibilityPolicy.isSuperAdminRole(it.account.role)
                }

                if (sortBy == "Name") {
                    combined = combined.sortedBy { it.profile?.name?.lowercase() ?: "z" }
                }

                if (queryStr.isNotEmpty() && combined.isEmpty()) {
                    val profSearchRes = AppwriteClient.databases.listDocuments(
                        databaseId = AppwriteClient.DATABASE_ID,
                        collectionId = AppwriteClient.COL_DRIVERS,
                        queries = listOf(Query.search("name", queryStr), Query.limit(PAGE_LIMIT))
                    )
                    val matchedPhones = profSearchRes.documents.mapNotNull { it.data["phone"] as? String }

                    if(matchedPhones.isNotEmpty()) {
                        val accResultsByName = AppwriteClient.databases.listDocuments(
                            databaseId = AppwriteClient.DATABASE_ID,
                            collectionId = AppwriteClient.COL_USERS,
                            queries = listOf(Query.equal("phone", matchedPhones))
                        )

                        val accountsByName = accResultsByName.documents.map { obj ->
                            val data = obj.data
                            UserAccount(
                                objectId = obj.id,
                                phone = data["phone"] as? String ?: "",
                                role = data["role"] as? String ?: "Driver",
                                userId = data["userId"] as? String ?: "",
                                firstLogin = data["firstLogin"] as? Boolean ?: false,
                                balance = (data["balance"] as? Number)?.toInt() ?: 0,
                                cashWallet = (data["cashWallet"] as? Number)?.toInt() ?: 0,
                                driverName = (data["name"] as? String).orEmpty().ifBlank {
                                    (data["driverName"] as? String).orEmpty()
                                },
                                passcode = "",
                                bannedUntil = (data["bannedUntil"] as? Number)?.toLong() ?: 0L
                            )
                        }
                        val profileMapByName = profSearchRes.documents.associateBy { it.data["phone"] as? String ?: "" }
                        combined = accountsByName.map { acc ->
                            val pObj = profileMapByName[acc.phone]
                            val profile = if (pObj != null) {
                                val pData = pObj.data
                                DriverProfile(
                                    phone = acc.phone,
                                    name = pData["name"] as? String ?: "",
                                    carNo = pData["carNo"] as? String ?: "",
                                    profilePicBase64 = ""
                                )
                            } else null
                            SuperAdminUserWithProfile(acc, profile)
                        }.filter {
                        !it.account.role.equals("Customer", ignoreCase = true) &&
                        it.account.phone != "0999999999" && it.account.userId != currentUserAccount?.userId &&
                            !com.taxi.core.utils.AppVisibilityPolicy.isSuperAdminRole(it.account.role) }
                    }
                }

                withContext(Dispatchers.Main) {
                    users = combined
                }
            } catch (e: Exception) { com.taxi.core.core.logging.AppLog.w("SuperAdminManageUsersSc", "Handled exception: " + e.javaClass.simpleName, e) }
            isLoading = false
        }
    }

    LaunchedEffect(currentPage, sortOption) {
        fetchUsers(searchQuery, currentPage, sortOption)
    }

    val applyBan = { phone: String, days: Int ->
        val banUntil = System.currentTimeMillis() + (days * 24L * 60L * 60L * 1000L)
        scope.launch(Dispatchers.IO) {
            try {
                val qRes = AppwriteClient.databases.listDocuments(
                    databaseId = AppwriteClient.DATABASE_ID,
                    collectionId = AppwriteClient.COL_USERS,
                    queries = listOf(Query.equal("phone", phone), Query.limit(1))
                )
                if (qRes.documents.isNotEmpty()) {
                    val userObj = qRes.documents.first()
                    AppwriteClient.databases.updateDocument(
                        databaseId = AppwriteClient.DATABASE_ID,
                        collectionId = AppwriteClient.COL_USERS,
                        documentId = userObj.id,
                        data = mapOf("bannedUntil" to banUntil)
                    )

                    val msgData = mapOf(
                        "customId" to UUID.randomUUID().toString(),
                        "chatCategory" to "support_chats",
                        "channelId" to phone,
                        "senderId" to "system",
                        "senderName" to "System Auto Message",
                        "senderPhone" to "SuperAdmin",
                        "senderRole" to "SuperAdmin",
                        "text" to "🚫 အသိပေးချက်: သင့်အကောင့်အား စည်းကမ်းချက်များနှင့် မကိုက်ညီသောကြောင့် $days ရက် တိုင်တိုင် Order လက်ခံခြင်းကို ပိတ်ပင် (Ban) လိုက်ပါသည်။",
                        "timestamp" to System.currentTimeMillis()
                    )
                    AppwriteClient.databases.createDocument(
                        databaseId = AppwriteClient.DATABASE_ID,
                        collectionId = AppwriteClient.COL_CHATS,
                        documentId = ID.unique(),
                        data = msgData
                    )

                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, "$days ရက် ဒဏ်ရိုက်လိုက်ပါပြီ။", Toast.LENGTH_SHORT).show()
                        users = users.map { if (it.account.phone == phone) it.copy(account = it.account.copy(bannedUntil = banUntil)) else it }
                    }
                }
            } catch (e: Exception) {
                com.taxi.core.core.logging.AppLog.w("SuperAdminManageUsersSc", "Handled exception: " + e.javaClass.simpleName, e)
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, e.message ?: "ဒဏ်ရိုက်မှု မအောင်မြင်ပါ။ ထပ်ကြိုးစားပါ။", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if(isEnglishMode) "SuperAdmin Control Panel" else "SuperAdmin ထိန်းချုပ်မှုစနစ်", fontWeight = FontWeight.Bold, color = PrimaryColor, fontSize = 18.sp) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "", tint = PrimaryColor) } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = SecondaryColor)
            )
        }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().background(BackgroundColor).padding(padding)) {
            // SuperAdmin, Admin and Monitor share the same approval workflow.
            PendingRegistrationSection(
                currentReviewer = currentUserAccount,
                onApproved = {
                    scope.launch {
                        currentPage = 1
                        fetchUsers(searchQuery, currentPage, sortOption)
                    }
                }
            )

            // Header Section: Search & Sort
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = {
                        searchQuery = it
                        currentPage = 1
                        searchJob?.cancel()
                        searchJob = scope.launch {
                            delay(500)
                            fetchUsers(it, currentPage, sortOption)
                        }
                    },
                    placeholder = { Text(if(isEnglishMode) "Search Phone or Name..." else "အမည်, ဖုန်းဖြင့် ရှာရန်", fontSize = 14.sp) },
                    leadingIcon = { Icon(Icons.Default.Search, "") },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = ""; currentPage = 1; scope.launch { fetchUsers("", 1, sortOption) } }) {
                                Icon(Icons.Default.Close, "")
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth().height(56.dp),
                    shape = RoundedCornerShape(12.dp),
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = PrimaryColor, unfocusedBorderColor = Color.LightGray,
                        focusedContainerColor = SurfaceColor, unfocusedContainerColor = SurfaceColor
                    )
                )

                Spacer(modifier = Modifier.height(8.dp))

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Total: 50/page", fontSize = 12.sp, color = Color.Gray, fontWeight = FontWeight.Medium)

                    Box {
                        OutlinedButton(
                            onClick = { sortExpanded = true },
                            shape = RoundedCornerShape(8.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                            modifier = Modifier.height(36.dp)
                        ) {
                            Icon(Icons.AutoMirrored.Filled.Sort, "", modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(sortOption, fontSize = 13.sp)
                        }
                        DropdownMenu(expanded = sortExpanded, onDismissRequest = { sortExpanded = false }) {
                            val options = listOf("Newest", "ID", "Name", "Role", "Balance")
                            options.forEach { opt ->
                                DropdownMenuItem(
                                    text = { Text(opt, fontSize = 14.sp) },
                                    onClick = { sortOption = opt; currentPage = 1; sortExpanded = false }
                                )
                            }
                        }
                    }
                }
            }
Box(modifier = Modifier.weight(1f)) {
                if (isLoading) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(color = PrimaryColor)
                    }
                } else if (renderedUsers.isEmpty()) {
                    Text("No users found.", modifier = Modifier.align(Alignment.Center), color = Color.Gray)
                } else {
                    LazyColumn(modifier = Modifier.fillMaxSize()) {
                        itemsIndexed(
                            items = renderedUsers,
                            key = { _, u -> u.account.objectId.ifBlank { "${u.account.phone}:${u.account.userId}" } }
                        ) { _, userObj ->
                            val acc = userObj.account
                            val prof = userObj.profile
                            val isBanned = acc.bannedUntil > System.currentTimeMillis()

                            val roleColor = when (acc.role) {
                                "SuperAdmin" -> Color.Red
                                "Admin" -> Color(0xFFE65100)
                                "Monitor" -> Color.Blue
                                else -> Color(0xFF388E3C)
                            }

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { selectedUser = userObj }
                                    .background(SurfaceColor)
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(modifier = Modifier.size(46.dp).clip(CircleShape).background(roleColor.copy(alpha = 0.1f)), contentAlignment = Alignment.Center) {
                                    Text(acc.role.first().toString(), fontSize = 20.sp, fontWeight = FontWeight.Bold, color = roleColor)
                                }
                                Spacer(Modifier.width(12.dp))

                                Column(modifier = Modifier.weight(1f)) {
                                    Column(modifier = Modifier.fillMaxWidth()) {
                                        Text(
                                            prof?.name?.takeIf { it.isNotBlank() }
                                                ?: acc.driverName.ifBlank { if (isEnglishMode) "Unknown" else "အမည်မသိ" },
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 15.sp,
                                            color = TextPrimary,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Spacer(Modifier.height(4.dp))
                                        Box(modifier = Modifier.background(roleColor, RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 2.dp)) {
                                            Text(acc.role, color = Color.White, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                    Spacer(Modifier.height(2.dp))
                                    Text("${acc.userId.ifEmpty { "N/A" }}  |  ${acc.phone}", fontSize = 12.sp, color = Color.Gray)

                                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
                                        Text(formatKs(acc.balance), fontSize = 13.sp, color = PrimaryColor, fontWeight = FontWeight.Bold)
                                        if (isBanned) {
                                            Spacer(Modifier.width(8.dp))
                                            Text("• Banned", color = Color.Red, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                                Icon(Icons.Default.ChevronRight, "", tint = Color.LightGray)
                            }
                            HorizontalDivider(color = Color.LightGray.copy(alpha = 0.3f))
                        }
                    }
                }
            }

            // Pagination Footer
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(SurfaceColor)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = { if (currentPage > 1) currentPage-- },
                    enabled = currentPage > 1 && !isLoading,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.height(40.dp)
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "", modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Prev", fontSize = 14.sp)
                }

                Text("Page $currentPage", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = PrimaryColor)

                Button(
                    onClick = { if (hasMore) currentPage++ },
                    enabled = hasMore && !isLoading,
                    shape = RoundedCornerShape(8.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = PrimaryColor),
                    modifier = Modifier.height(40.dp)
                ) {
                    Text("Next", fontSize = 14.sp)
                    Spacer(Modifier.width(4.dp))
                    Icon(Icons.AutoMirrored.Filled.ArrowForward, "", modifier = Modifier.size(16.dp))
                }
            }
        }

        // --- Dialogs ---

        if (showBanDialogFor != null) {
            BackHandler { showBanDialogFor = null }
            AlertDialog(
                onDismissRequest = { showBanDialogFor = null },
                shape = RoundedCornerShape(20.dp),
                title = { Text(if(isEnglishMode) "Ban Account" else "ဒဏ်ရိုက်ရန်", fontWeight = FontWeight.Bold) },
                text = { Text(if(isEnglishMode) "How long to ban?" else "မည်မျှကြာအောင် ဒဏ်ရိုက်မည်နည်း။ ဤကာလအတွင်း ယာဉ်မောင်းသည် Order လက်ခံနိုင်မည် မဟုတ်ပါ။") },
                confirmButton = {
                    Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        Button(onClick = { showBanDialogFor?.let { applyBan(it.account.phone, 1) }; showBanDialogFor = null }, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = Color.Red)) { Text(if(isEnglishMode) "1 Day" else "၁ ရက်") }
                        Button(onClick = { showBanDialogFor?.let { applyBan(it.account.phone, 3) }; showBanDialogFor = null }, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = Color.Red)) { Text(if(isEnglishMode) "3 Days" else "၃ ရက်") }
                        Button(onClick = { showBanDialogFor?.let { applyBan(it.account.phone, 7) }; showBanDialogFor = null }, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = Color.Red)) { Text(if(isEnglishMode) "7 Days" else "၇ ရက်") }
                        Spacer(Modifier.height(12.dp))
                        TextButton(onClick = { showBanDialogFor = null }) { Text(if(isEnglishMode) "Cancel" else "ပိတ်မည်", color = Color.Gray) }
                    }
                }
            )
        }

        if (selectedUser != null) {
            BackHandler(enabled = !actionBusy) { selectedUser = null }
            val currentSelection = selectedUser!!
            val targetAcc = currentSelection.account
            val isTargetBanned = targetAcc.bannedUntil > System.currentTimeMillis()

            AlertDialog(
                onDismissRequest = { if (!actionBusy) selectedUser = null },
                shape = RoundedCornerShape(20.dp),
                title = { Text("SuperAdmin Actions: ${currentSelection.profile?.name ?: targetAcc.userId}", fontWeight = FontWeight.Bold) },
                text = {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                    ) {
                        if (actionBusy) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = PrimaryColor)
                                Spacer(Modifier.width(8.dp))
                                Text(if (isEnglishMode) "Processing..." else "လုပ်ဆောင်နေပါသည်...", fontSize = 13.sp, color = PrimaryColor)
                            }
                        }
                        if (com.christayza.pickuptaxi.BuildConfig.APPLICATION_ID.endsWith(".test") &&
                            currentUserAccount?.role.equals("SuperAdmin", ignoreCase = true) &&
                            !targetAcc.role.equals("SuperAdmin", ignoreCase = true) && targetAcc.objectId.isNotBlank()) {
                            com.taxi.core.ui.components.PermanentPhoneBanAction(
                                accountId = targetAcc.objectId, label = targetAcc.userId,
                                onChanged = { until ->
                                    users = users.map { if (it.account.objectId == targetAcc.objectId) it.copy(account = it.account.copy(bannedUntil = until)) else it }
                                    selectedUser = null
                                }
                            )
                        }
                        OutlinedButton(
                            enabled = !actionBusy,
                            onClick = {
                                profileUser = currentSelection
                                selectedUser = null
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.Person, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text("Profile ကြည့်ရန်")
                        }
                        Spacer(Modifier.height(10.dp))

                        if (targetAcc.role == "SuperAdmin") {
                            Text("⚠️ ဤအကောင့်သည် SuperAdmin ဖြစ်သောကြောင့် ပြုပြင်၍မရပါ။", color = Color.Red, fontWeight = FontWeight.Bold)
                        } else {
                            Text("ရာထူးပြောင်းရန်:", fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(8.dp))
                            Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                val setRole = { newRole: String ->
                                    if (!actionBusy) {
                                        actionBusy = true
                                        scope.launch {
                                            try {
                                                val updated = withContext(Dispatchers.IO) {
                                                    val qRes = AppwriteClient.databases.listDocuments(
                                                        databaseId = AppwriteClient.DATABASE_ID,
                                                        collectionId = AppwriteClient.COL_USERS,
                                                        queries = listOf(Query.equal("phone", targetAcc.phone), Query.limit(1))
                                                    )
                                                    if (qRes.documents.isNotEmpty()) {
                                                        AppwriteClient.databases.updateDocument(
                                                            databaseId = AppwriteClient.DATABASE_ID,
                                                            collectionId = AppwriteClient.COL_USERS,
                                                            documentId = qRes.documents.first().id,
                                                            data = mapOf("role" to newRole)
                                                        )
                                                        true
                                                    } else false
                                                }
                                                if (updated) {
                                                    Toast.makeText(context, "$newRole ရာထူးသို့ ပြောင်းလိုက်ပါပြီ", Toast.LENGTH_SHORT).show()
                                                    users = users.map { if (it.account.phone == targetAcc.phone) it.copy(account = it.account.copy(role = newRole)) else it }
                                                    selectedUser = null
                                                } else {
                                                    Toast.makeText(context, "အကောင့် မတွေ့ပါ။", Toast.LENGTH_SHORT).show()
                                                }
                                            } catch (e: Exception) {
                                                Toast.makeText(context, e.message ?: "ရာထူးပြောင်းမရပါ။ ထပ်ကြိုးစားပါ။", Toast.LENGTH_LONG).show()
                                            } finally {
                                                actionBusy = false
                                            }
                                        }
                                    }
                                }
                                Button(enabled = !actionBusy, onClick = { setRole("Admin") }, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = Color.DarkGray)) { Text("Admin") }
                                Button(enabled = !actionBusy, onClick = { setRole("Monitor") }, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = Color.Blue)) { Text("Monitor") }
                                Button(enabled = !actionBusy, onClick = { setRole("Driver") }, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF4CAF50))) { Text("Driver") }
                            }
                            Spacer(Modifier.height(16.dp))

                            Button(
                                enabled = !actionBusy,
                                onClick = {
                                    if (actionBusy) return@Button
                                    actionBusy = true
                                    scope.launch {
                                        try {
                                            val updated = withContext(Dispatchers.IO) {
                                                val qRes = AppwriteClient.databases.listDocuments(
                                                    databaseId = AppwriteClient.DATABASE_ID,
                                                    collectionId = AppwriteClient.COL_USERS,
                                                    queries = listOf(Query.equal("phone", targetAcc.phone), Query.limit(1))
                                                )
                                                if (qRes.documents.isNotEmpty()) {
                                                    AppwriteClient.databases.updateDocument(
                                                        databaseId = AppwriteClient.DATABASE_ID,
                                                        collectionId = AppwriteClient.COL_USERS,
                                                        documentId = qRes.documents.first().id,
                                                        data = mapOf("passcode" to hashPasscode("1234"), "firstLogin" to true)
                                                    )
                                                    true
                                                } else false
                                            }
                                            if (updated) {
                                                Toast.makeText(context, "Passcode ကို 1234 သို့ ပြောင်းလိုက်ပါပြီ", Toast.LENGTH_SHORT).show()
                                                selectedUser = null
                                            } else {
                                                Toast.makeText(context, "အကောင့် မတွေ့ပါ။", Toast.LENGTH_SHORT).show()
                                            }
                                        } catch (e: Exception) {
                                            Toast.makeText(context, e.message ?: "Passcode ပြောင်းမရပါ။ ထပ်ကြိုးစားပါ။", Toast.LENGTH_LONG).show()
                                        } finally {
                                            actionBusy = false
                                        }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = PrimaryColor)
                            ) { Text("Passcode 1234 သို့ ပြောင်းမည်", color = SecondaryColor) }

                            Spacer(Modifier.height(8.dp))

                            OutlinedButton(
                                enabled = !actionBusy,
                                onClick = { confirmResetProfileUser = currentSelection },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("ကိုယ်ရေးအချက်အလက် Reset ချမည်") }

                            Spacer(Modifier.height(8.dp))

                            if (isTargetBanned) {
                                OutlinedButton(
                                    enabled = !actionBusy,
                                    onClick = {
                                        if (actionBusy) return@OutlinedButton
                                        actionBusy = true
                                        scope.launch {
                                            try {
                                                val updated = withContext(Dispatchers.IO) {
                                                    val qRes = AppwriteClient.databases.listDocuments(
                                                        databaseId = AppwriteClient.DATABASE_ID,
                                                        collectionId = AppwriteClient.COL_USERS,
                                                        queries = listOf(Query.equal("phone", targetAcc.phone), Query.limit(1))
                                                    )
                                                    if (qRes.documents.isNotEmpty()) {
                                                        AppwriteClient.databases.updateDocument(
                                                            databaseId = AppwriteClient.DATABASE_ID,
                                                            collectionId = AppwriteClient.COL_USERS,
                                                            documentId = qRes.documents.first().id,
                                                            data = mapOf("bannedUntil" to 0L)
                                                        )
                                                        val msgData = mapOf(
                                                            "customId" to UUID.randomUUID().toString(),
                                                            "chatCategory" to "support_chats",
                                                            "channelId" to targetAcc.phone,
                                                            "senderId" to "system",
                                                            "senderName" to "System Auto Message",
                                                            "senderPhone" to "SuperAdmin",
                                                            "senderRole" to "SuperAdmin",
                                                            "text" to "✅ အသိပေးချက်: သင့်အကောင့်အား ပိတ်ပင် (Ban) ထားခြင်းမှ ပြန်လည်ဖွင့်ပေးလိုက်ပါပြီ။",
                                                            "timestamp" to System.currentTimeMillis()
                                                        )
                                                        AppwriteClient.databases.createDocument(
                                                            databaseId = AppwriteClient.DATABASE_ID,
                                                            collectionId = AppwriteClient.COL_CHATS,
                                                            documentId = ID.unique(),
                                                            data = msgData
                                                        )
                                                        true
                                                    } else false
                                                }
                                                if (updated) {
                                                    Toast.makeText(context, "ဒဏ်ရိုက်ထားခြင်းမှ ပယ်ဖျက်လိုက်ပါပြီ။", Toast.LENGTH_SHORT).show()
                                                    users = users.map { if (it.account.phone == targetAcc.phone) it.copy(account = it.account.copy(bannedUntil = 0L)) else it }
                                                    selectedUser = null
                                                } else {
                                                    Toast.makeText(context, "အကောင့် မတွေ့ပါ။", Toast.LENGTH_SHORT).show()
                                                }
                                            } catch (e: Exception) {
                                                Toast.makeText(context, e.message ?: "Unban မအောင်မြင်ပါ။ ထပ်ကြိုးစားပါ။", Toast.LENGTH_LONG).show()
                                            } finally {
                                                actionBusy = false
                                            }
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) { Text("ဒဏ်ရိုက်ထားခြင်းမှ ဖြုတ်မည် (Unban)", color = Color(0xFF388E3C)) }
                            } else {
                                OutlinedButton(enabled = !actionBusy, onClick = { showBanDialogFor = currentSelection; selectedUser = null }, modifier = Modifier.fillMaxWidth()) {
                                    Text("ဒဏ်ရိုက်ရန် (Ban Order Accept)", color = Color.Red)
                                }
                            }

                            Spacer(Modifier.height(8.dp))

                            Button(
                                enabled = !actionBusy,
                                onClick = { confirmDeleteUser = currentSelection },
                                modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = Color.Red)
                            ) { Text("အကောင့် အပြီးဖျက်သိမ်းမည် (Delete)", color = Color.White) }
                        }
                    }
                },
                confirmButton = { TextButton(enabled = !actionBusy, onClick = { selectedUser = null }) { Text(if(isEnglishMode) "Close" else "ပိတ်မည်") } }
            )
        }

        confirmResetProfileUser?.let { target ->
            val targetAcc = target.account
            AlertDialog(
                onDismissRequest = { if (!actionBusy) confirmResetProfileUser = null },
                title = { Text("ကိုယ်ရေးအချက်အလက် Reset ချမည်လား?", fontWeight = FontWeight.Bold, color = PrimaryColor) },
                text = {
                    Text("${target.profile?.name?.ifBlank { targetAcc.userId } ?: targetAcc.userId} (${targetAcc.phone}) ၏ Profile အချက်အလက်များကို Reset ချရန် သေချာပါသလား?")
                },
                confirmButton = {
                    Button(
                        enabled = !actionBusy,
                        colors = ButtonDefaults.buttonColors(containerColor = PrimaryColor),
                        onClick = {
                            if (actionBusy) return@Button
                            actionBusy = true
                            scope.launch {
                                try {
                                    withContext(Dispatchers.IO) {
                                        val qRes = AppwriteClient.databases.listDocuments(
                                            databaseId = AppwriteClient.DATABASE_ID,
                                            collectionId = AppwriteClient.COL_DRIVERS,
                                            queries = listOf(Query.equal("phone", targetAcc.phone), Query.limit(1))
                                        )
                                        qRes.documents.forEach { doc ->
                                            AppwriteClient.databases.deleteDocument(
                                                databaseId = AppwriteClient.DATABASE_ID,
                                                collectionId = AppwriteClient.COL_DRIVERS,
                                                documentId = doc.id
                                            )
                                        }
                                    }
                                    Toast.makeText(context, "ကိုယ်ရေးအချက်အလက်များကို ဖျက်လိုက်ပါပြီ။", Toast.LENGTH_SHORT).show()
                                    confirmResetProfileUser = null
                                    selectedUser = null
                                } catch (e: Exception) {
                                    Toast.makeText(context, e.message ?: "Profile Reset မအောင်မြင်ပါ။ ထပ်ကြိုးစားပါ။", Toast.LENGTH_LONG).show()
                                } finally {
                                    actionBusy = false
                                }
                            }
                        }
                    ) { Text(if (actionBusy) "လုပ်ဆောင်နေသည်..." else "Reset ချမည်", color = SecondaryColor) }
                },
                dismissButton = {
                    TextButton(enabled = !actionBusy, onClick = { confirmResetProfileUser = null }) {
                        Text(if (isEnglishMode) "Cancel" else "မလုပ်တော့ပါ")
                    }
                }
            )
        }

        confirmDeleteUser?.let { target ->
            val targetAcc = target.account
            AlertDialog(
                onDismissRequest = { if (!actionBusy) confirmDeleteUser = null },
                title = { Text("အကောင့် အပြီးဖျက်သိမ်းရန် အတည်ပြုပါ", fontWeight = FontWeight.Bold, color = Color.Red) },
                text = {
                    Text("${target.profile?.name?.ifBlank { targetAcc.userId } ?: targetAcc.userId} (ID: ${targetAcc.userId}, Phone: ${targetAcc.phone}) ကို အပြီးတိုင် ဖျက်သိမ်းပါမည်။ ပြန်ယူ၍ မရနိုင်ပါ။ သေချာပါသလား?")
                },
                confirmButton = {
                    Button(
                        enabled = !actionBusy,
                        colors = ButtonDefaults.buttonColors(containerColor = Color.Red),
                        onClick = {
                            if (actionBusy) return@Button
                            actionBusy = true
                            scope.launch {
                                try {
                                    withContext(Dispatchers.IO) {
                                        val uRes = AppwriteClient.databases.listDocuments(AppwriteClient.DATABASE_ID, AppwriteClient.COL_USERS, listOf(Query.equal("phone", targetAcc.phone)))
                                        uRes.documents.forEach { AppwriteClient.databases.deleteDocument(AppwriteClient.DATABASE_ID, AppwriteClient.COL_USERS, it.id) }

                                        val pRes = AppwriteClient.databases.listDocuments(AppwriteClient.DATABASE_ID, AppwriteClient.COL_DRIVERS, listOf(Query.equal("phone", targetAcc.phone)))
                                        pRes.documents.forEach { AppwriteClient.databases.deleteDocument(AppwriteClient.DATABASE_ID, AppwriteClient.COL_DRIVERS, it.id) }
                                    }
                                    Toast.makeText(context, "အကောင့်ကို အပြီးဖျက်သိမ်းလိုက်ပါပြီ", Toast.LENGTH_SHORT).show()
                                    users = users.filter { it.account.phone != targetAcc.phone }
                                    confirmDeleteUser = null
                                    selectedUser = null
                                } catch (e: Exception) {
                                    Toast.makeText(context, e.message ?: "အကောင့် ဖျက်သိမ်းမရပါ။ ထပ်ကြိုးစားပါ။", Toast.LENGTH_LONG).show()
                                } finally {
                                    actionBusy = false
                                }
                            }
                        }
                    ) { Text(if (actionBusy) "ဖျက်နေသည်..." else "အပြီးဖျက်မည်", color = Color.White) }
                },
                dismissButton = {
                    TextButton(enabled = !actionBusy, onClick = { confirmDeleteUser = null }) {
                        Text(if (isEnglishMode) "Cancel" else "မလုပ်တော့ပါ")
                    }
                }
            )
        }

        profileUser?.let { target ->
            com.christayza.pickuptaxi.ui.screens.sharedscreen.ManagedUserProfileDialog(
                account = target.account,
                initialProfile = target.profile,
                onDismiss = { profileUser = null }
            )
        }
    }
}
