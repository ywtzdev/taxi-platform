package com.chris.mingalarpar.ui.screens.admin
import com.chris.mingalarpar.ui.theme.MPBrand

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
import com.chris.mingalarpar.core.backend.V39BusinessApi
import com.taxi.core.models.DriverProfile
import com.taxi.core.models.UserAccount
import com.chris.mingalarpar.repository.AccountManagementRepository
import com.chris.mingalarpar.ui.theme.*
import com.chris.mingalarpar.ui.screens.superadmin.PendingRegistrationSection
import com.chris.mingalarpar.utils.AppwriteClient
import io.appwrite.ID
import io.appwrite.Query
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

data class UserWithProfile(
    val account: UserAccount,
    val profile: DriverProfile?
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdminManageUsersScreen(currentUserAccount: UserAccount?, onBack: () -> Unit) {
    BackHandler { onBack() }
    val context = LocalContext.current
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    val prefs = context.getSharedPreferences("MingalarParTaxiPrefs", Context.MODE_PRIVATE)
    val isEnglishMode = com.chris.mingalarpar.utils.AppLanguageState.isEnglish.value

    var users by remember { mutableStateOf(listOf<UserWithProfile>()) }
    var searchQuery by remember { mutableStateOf("") }
    var isLoading by remember { mutableStateOf(false) }
    var currentPage by remember { mutableIntStateOf(1) }
    var hasMore by remember { mutableStateOf(true) }
    val PAGE_LIMIT = 50
    var sortOption by remember { mutableStateOf("Newest") }
    var sortExpanded by remember { mutableStateOf(false) }

    var selectedUser by remember { mutableStateOf<UserWithProfile?>(null) }
    var profileUser by remember { mutableStateOf<UserWithProfile?>(null) }
    var showBanDialogFor by remember { mutableStateOf<UserWithProfile?>(null) }
    var showVehicleClassResetFor by remember { mutableStateOf<UserWithProfile?>(null) }
    var searchJob by remember { mutableStateOf<Job?>(null) }
    var resetPasscodeResult by remember { mutableStateOf<Pair<String, String>?>(null) }
    var accountCommandBusy by remember { mutableStateOf(false) }
    val activeSessionEpoch by com.chris.mingalarpar.utils.SessionEventGate.sessionEpoch.collectAsState()
    LaunchedEffect(activeSessionEpoch) { resetPasscodeResult = null }

    val operatorRole = com.taxi.core.core.domain.AccountRole
        .fromWire(currentUserAccount?.role)

    suspend fun fetchUsers(queryStr: String, page: Int, sortBy: String) {

        if (queryStr.isNotBlank()) {
            isLoading = true
            try {
                val searchResults = withContext(Dispatchers.IO) {
                    com.chris.mingalarpar.repository.ManageUsersSearchRepository
                        .search(queryStr)
                }

                var combined = searchResults
                    .map { entry ->
                        UserWithProfile(
                            account = UserAccount(
                                phone = entry.phone,
                                role = entry.role,
                                userId = entry.userId,
                                firstLogin = entry.firstLogin,
                                balance = entry.balance,
                                cashWallet = entry.balance,
                                passcode = "",
                                bannedUntil = entry.bannedUntil,
                                vehicleClass = entry.vehicleClass
                            ),
                            profile = DriverProfile(
                                phone = entry.phone,
                                name = entry.name,
                                licenseNo = entry.licenseNo,
                                carType = entry.carType,
                                carNo = entry.carNo,
                                township = entry.township,
                                hasCng = entry.hasCng,
                                profilePicBase64 = "",
                                vehicleClass = entry.vehicleClass
                            )
                        )
                    }
                    .filter {
                        !com.chris.mingalarpar.repository.ManageUsersSearchRepository.isShadowSuperAdminRole(it.account.role) &&
                            it.account.phone != "0999999999" &&
                            it.account.userId != currentUserAccount?.userId
                    }

                combined = when (sortBy) {
                    "ID" -> combined.sortedBy { it.account.userId }
                    "Balance" -> combined.sortedByDescending { it.account.balance }
                    "Role" -> combined.sortedBy { it.account.role.lowercase() }
                    "Name" -> combined.sortedBy { it.profile?.name?.lowercase().orEmpty() }
                    else -> combined
                }

                users = combined
                currentPage = 1
                hasMore = false
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                com.taxi.core.core.logging.AppLog.w("AdminManageUsersScreen", "Handled exception: " + error.javaClass.simpleName, error)
                users = emptyList()
                hasMore = false
            } finally {
                isLoading = false
            }
            return
        }

        isLoading = true
        try {
            val (fetchedHasMore, combined) = withContext(Dispatchers.IO) {
                val queries = mutableListOf<String>()
                val skip = (page - 1) * PAGE_LIMIT
                queries.add(Query.limit(PAGE_LIMIT))
                queries.add(Query.offset(skip))
                when (sortBy) {
                    "ID" -> queries.add(Query.orderAsc("userId"))
                    "Balance" -> queries.add(Query.orderDesc("balance"))
                    "Role" -> queries.add(Query.orderAsc("role"))
                    else -> queries.add(Query.orderDesc("\$createdAt"))
                }

                if (queryStr.isNotEmpty()) {
                    queries.add(Query.search("phone", queryStr))
                }

                val results = AppwriteClient.databases.listDocuments(
                    databaseId = AppwriteClient.DATABASE_ID,
                    collectionId = AppwriteClient.COL_USERS,
                    queries = queries
                )

                val pageHasMore = results.documents.size == PAGE_LIMIT

                val accounts = results.documents.map { obj ->
                    val data = obj.data
                    UserAccount(
                        objectId = obj.id,
                        phone = data["phone"] as? String ?: "",
                        role = data["role"] as? String ?: "Driver",
                        userId = data["userId"] as? String ?: "",
                        firstLogin = data["firstLogin"] as? Boolean ?: false,
                        balance = (data["balance"] as? Number)?.toInt() ?: 0,
                        cashWallet = (data["balance"] as? Number)?.toInt() ?: 0,
                        driverName = (data["name"] as? String).orEmpty().ifBlank {
                            (data["driverName"] as? String).orEmpty()
                        },
                        passcode = "",
                        bannedUntil = (data["bannedUntil"] as? Number)?.toLong() ?: 0L,
                        vehicleClass = data["vehicleClass"] as? String ?: ""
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

                var rows = accounts.map { acc ->
                    val pObj = profileMap[acc.phone]
                    val profile = if (pObj != null) {
                        val pData = pObj.data
                        DriverProfile(
                            phone = acc.phone,
                            name = pData["name"] as? String ?: "",
                            carNo = pData["carNo"] as? String ?: "",
                            profilePicBase64 = "",
                            vehicleClass = pData["vehicleClass"] as? String ?: ""
                        )
                    } else null
                    UserWithProfile(acc, profile)
                }.filter {
                    !com.chris.mingalarpar.repository.ManageUsersSearchRepository.isShadowSuperAdminRole(it.account.role) &&
                        it.account.phone != "0999999999" &&
                        it.account.userId != currentUserAccount?.userId
                }

                if (sortBy == "Name") {
                    rows = rows.sortedBy { it.profile?.name?.lowercase() ?: "z" }
                }

                if (queryStr.isNotEmpty() && rows.isEmpty()) {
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
                                cashWallet = (data["balance"] as? Number)?.toInt() ?: 0,
                                driverName = (data["name"] as? String).orEmpty().ifBlank {
                                    (data["driverName"] as? String).orEmpty()
                                },
                                passcode = "",
                                bannedUntil = (data["bannedUntil"] as? Number)?.toLong() ?: 0L,
                                vehicleClass = data["vehicleClass"] as? String ?: ""
                            )
                        }
                        val profileMapByName = profSearchRes.documents.associateBy { it.data["phone"] as? String ?: "" }
                        rows = accountsByName.map { acc ->
                            val pObj = profileMapByName[acc.phone]
                            val profile = if (pObj != null) {
                                val pData = pObj.data
                                DriverProfile(
                                    phone = acc.phone,
                                    name = pData["name"] as? String ?: "",
                                    carNo = pData["carNo"] as? String ?: "",
                                    profilePicBase64 = "",
                                    vehicleClass = pData["vehicleClass"] as? String ?: ""
                                )
                            } else null
                            UserWithProfile(acc, profile)
                        }.filter {
                            !com.chris.mingalarpar.repository.ManageUsersSearchRepository.isShadowSuperAdminRole(it.account.role) &&
                                it.account.phone != "0999999999" &&
                                it.account.userId != currentUserAccount?.userId
                        }
                    }
                }

                pageHasMore to rows
            }
            hasMore = fetchedHasMore
            users = combined
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            com.taxi.core.core.logging.AppLog.w("AdminManageUsersScreen", "Handled exception: " + e.javaClass.simpleName, e)
        } finally {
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
                AccountManagementRepository.setBan(phone, banUntil)
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, "$days ရက် ဒဏ်ရိုက်လိုက်ပါပြီ။", Toast.LENGTH_SHORT).show()
                    users = users.map { if (it.account.phone == phone) it.copy(account = it.account.copy(bannedUntil = banUntil)) else it }
                }
            } catch (error: Exception) {
                withContext(Dispatchers.Main) { Toast.makeText(context, error.message ?: "Ban failed", Toast.LENGTH_LONG).show() }
            }
        }
    }

    val resetVehicleClass = { target: UserWithProfile ->
        scope.launch(Dispatchers.IO) {
            try {
                AccountManagementRepository.resetVehicleClass(target.account.phone)

                com.chris.mingalarpar.repository.ManageUsersSearchRepository.invalidateMemoryCache()
                withContext(Dispatchers.Main) {
                    users = users.map { row ->
                        if (row.account.phone == target.account.phone) {
                            row.copy(
                                account = row.account.copy(vehicleClass = ""),
                                profile = row.profile?.copy(vehicleClass = "")
                            )
                        } else row
                    }
                    showVehicleClassResetFor = null
                    Toast.makeText(
                        context,
                        com.chris.mingalarpar.utils.AppText.t(
                            "Vehicle Class reset. The Driver must select EV or Fielder at the next login.",
                            "Vehicle Class ကို Reset ချပြီးပါပြီ။ နောက် Login တွင် Driver က EV သို့မဟုတ် Fielder ပြန်ရွေးရပါမည်။"
                        ),
                        Toast.LENGTH_LONG
                    ).show()
                }
            } catch (error: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(
                        context,
                        "Vehicle Class Reset မအောင်မြင်ပါ: ${error.message ?: "Unknown error"}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if(isEnglishMode) "Manage Accounts" else "အကောင့်များ စီမံရန်", fontWeight = FontWeight.Bold, color = com.chris.mingalarpar.ui.theme.MPBrand.White) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "", tint = com.chris.mingalarpar.ui.theme.MPBrand.White) } },
                colors = com.chris.mingalarpar.ui.components.brand.mpPremiumTopAppBarColors()
            )
        },
        containerColor = com.chris.mingalarpar.ui.theme.BackgroundColor
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().background(BackgroundColor).padding(padding)) {
            // This screen is shared by Admin and Monitor routes.
            PendingRegistrationSection(
                currentReviewer = currentUserAccount,
                onApproved = {
                    scope.launch {
                        currentPage = 1
                        fetchUsers(searchQuery, 1, sortOption)
                    }
                }
            )
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = {
                        searchQuery = it
                        currentPage = 1
                        searchJob?.cancel()
                        searchJob = scope.launch {
                            delay(500)
                            fetchUsers(it, 1, sortOption)
                        }
                    },
                    placeholder = { Text(if(isEnglishMode) "Search User ID, Phone or Name..." else "User ID၊ အမည်၊ ဖုန်းဖြင့် ရှာရန်...", fontSize = 14.sp) },
                    leadingIcon = { Icon(Icons.Default.Search, "") },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = ""; currentPage = 1; scope.launch { fetchUsers("", 1, sortOption) } }) {
                                Icon(Icons.Default.Close, "")
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth().height(56.dp),
                    shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape,
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = PrimaryColor, unfocusedBorderColor = Color.LightGray,
                        focusedContainerColor = SurfaceColor, unfocusedContainerColor = SurfaceColor
                    )
                    )

                Spacer(modifier = Modifier.height(8.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        com.chris.mingalarpar.utils.AppText.t("Total: 50/page", "စုစုပေါင်း: တစ်မျက်နှာ ၅၀"),
                        fontSize = 12.sp,
                        color = Color.Gray,
                        fontWeight = FontWeight.Medium
                    )
                    Box {
                        OutlinedButton(
                            onClick = { sortExpanded = true },
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                            modifier = Modifier.height(36.dp)
                        ) {
                            Icon(Icons.Default.Sort, "", modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(sortOption, fontSize = 13.sp)
                        }
                        DropdownMenu(
                            expanded = sortExpanded,
                            onDismissRequest = { sortExpanded = false }
                        ) {
                            listOf("Newest", "ID", "Name", "Role", "Balance").forEach { option ->
                                DropdownMenuItem(
                                    text = { Text(option, fontSize = 14.sp) },
                                    onClick = {
                                        sortOption = option
                                        currentPage = 1
                                        sortExpanded = false
                                    }
                                )
                            }
                        }
                    }
                }
            }

            Box(
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentAlignment = Alignment.Center
            ) {
                if (isLoading) {
                    CircularProgressIndicator(
                        color = PrimaryColor
                    )
                } else if (users.isEmpty()) {
                    Text(
                        "No users found.",
                        color = Color.Gray
                    )
                } else {
                    LazyColumn(modifier = Modifier.fillMaxSize()) {
                        itemsIndexed(
                            items = users,
                            key = { index, item ->
                                item.account.objectId.ifBlank {
                                    item.account.phone.ifBlank { "${item.account.userId}_$index" }
                                }
                            }
                        ) { _, userObj ->
                            val acc = userObj.account
                            val prof = userObj.profile
                            val isBanned = acc.bannedUntil > System.currentTimeMillis()

                            val roleColor = when (acc.role) {
                                "SuperAdmin" -> com.chris.mingalarpar.ui.theme.MPBrand.Danger
                                "Admin" -> Color(0xFFE65100)
                                "Monitor" -> MPBrand.Red
                                "Customer" -> MPBrand.Gold
                                else -> com.chris.mingalarpar.ui.theme.MPBrand.Success
                            }

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { selectedUser = userObj }
                                    .background(if (acc.role == "Customer") MPBrand.Gold.copy(alpha = 0.10f) else SurfaceColor)
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(46.dp)
                                        .clip(CircleShape)
                                        .background(roleColor.copy(alpha = 0.1f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        (acc.role.trim().firstOrNull()?.toString() ?: "?"),
                                        fontSize = 20.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = roleColor
                                    )
                                }
                                Spacer(Modifier.width(12.dp))

                                Column(modifier = Modifier.weight(1f)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            prof?.name?.takeIf { it.isNotBlank() }
                                                ?: acc.driverName.ifBlank {
                                                    if (isEnglishMode) "Unknown" else "အမည်မသိ"
                                                },
                                            modifier = Modifier.weight(1f, fill = false),
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 15.sp,
                                            color = TextPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        Box(
                                            modifier = Modifier
                                                .background(roleColor, RoundedCornerShape(8.dp))
                                                .padding(horizontal = 6.dp, vertical = 2.dp)
                                        ) {
                                            Text(
                                                acc.role,
                                                color = Color.White,
                                                fontSize = 9.sp,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    }
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        "${acc.userId.ifEmpty { "N/A" }}  |  ${acc.phone}",
                                        fontSize = 12.sp,
                                        color = Color.Gray
                                    )

                                    if (operatorRole == com.taxi.core.core.domain.AccountRole.ADMIN) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.padding(top = 2.dp)
                                        ) {
                                            Text(
                                                "${acc.balance} Ks",
                                                fontSize = 13.sp,
                                                color = PrimaryColor,
                                                fontWeight = FontWeight.Bold
                                            )
                                            if (isBanned) {
                                                Spacer(Modifier.width(8.dp))
                                                Text(
                                                    "• Banned",
                                                    color = com.chris.mingalarpar.ui.theme.MPBrand.Danger,
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.Bold
                                                )
                                            }
                                        }
                                    } else if (isBanned) {
                                        Text(
                                            "• Banned",
                                            color = com.chris.mingalarpar.ui.theme.MPBrand.Danger,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }

                                Icon(Icons.Default.ChevronRight, "", tint = Color.LightGray)
                            }
                            HorizontalDivider(color = Color.LightGray.copy(alpha = 0.3f))
                        }
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(SurfaceColor)
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = { if (currentPage > 1) currentPage-- },
                    enabled = currentPage > 1 && !isLoading,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.height(40.dp)
                ) {
                    Icon(Icons.Default.ArrowBack, "", modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(com.chris.mingalarpar.utils.AppText.t("Previous", "နောက်ပြန်"), fontSize = 14.sp)
                }

                Text(
                    "Page $currentPage",
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    color = PrimaryColor
                )

                Button(
                    onClick = { if (hasMore) currentPage++ },
                    enabled = hasMore && !isLoading,
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = PrimaryColor),
                    modifier = Modifier.height(40.dp)
                ) {
                    Text(com.chris.mingalarpar.utils.AppText.t("Next", "ရှေ့ဆက်"), fontSize = 14.sp)
                    Spacer(Modifier.width(4.dp))
                    Icon(Icons.Default.ArrowForward, "", modifier = Modifier.size(16.dp))
                }
            }

        }

        if (showBanDialogFor != null) {
            BackHandler { showBanDialogFor = null }
            AlertDialog(
                onDismissRequest = { showBanDialogFor = null },
                shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape,
                title = { Text(if(isEnglishMode) "Ban Account" else "ဒဏ်ရိုက်ရန်", fontWeight = FontWeight.Bold) },
                text = { Text(if(isEnglishMode) "How long to ban?" else "မည်မျှကြာအောင် ဒဏ်ရိုက်မည်နည်း။ ဤကာလအတွင်း ယာဉ်မောင်းသည် Order လက်ခံနိုင်မည် မဟုတ်ပါ။") },
                confirmButton = {
                    Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        Button(onClick = { showBanDialogFor?.let { applyBan(it.account.phone, 1) }; showBanDialogFor = null }, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = com.chris.mingalarpar.ui.theme.MPBrand.Danger),
    shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape) { Text(if(isEnglishMode) "1 Day" else "၁ ရက်") }
                        Button(onClick = { showBanDialogFor?.let { applyBan(it.account.phone, 3) }; showBanDialogFor = null }, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = com.chris.mingalarpar.ui.theme.MPBrand.Danger),
    shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape) { Text(if(isEnglishMode) "3 Days" else "၃ ရက်") }
                        Button(onClick = { showBanDialogFor?.let { applyBan(it.account.phone, 7) }; showBanDialogFor = null }, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = com.chris.mingalarpar.ui.theme.MPBrand.Danger),
    shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape) { Text(if(isEnglishMode) "7 Days" else "၇ ရက်") }
                        Spacer(Modifier.height(12.dp))
                        TextButton(onClick = { showBanDialogFor = null }) { Text(if(isEnglishMode) "Cancel" else "ပိတ်မည်", color = Color.Gray) }
                    }
                },
                containerColor = com.chris.mingalarpar.ui.theme.MPBrand.SurfaceSoft
            )
        }

        showVehicleClassResetFor?.let { target ->
            BackHandler { showVehicleClassResetFor = null }
            AlertDialog(
                onDismissRequest = { showVehicleClassResetFor = null },
                shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape,
                title = {
                    Text(
                        com.chris.mingalarpar.utils.AppText.t(
                            "Reset Vehicle Class?",
                            "Vehicle Class ကို Reset ချမည်လား။"
                        ),
                        fontWeight = FontWeight.Bold
                    )
                },
                text = {
                    Text(
                        com.chris.mingalarpar.utils.AppText.t(
                            "The current EV/Fielder assignment will be cleared. The Driver must choose again at the next login.",
                            "လက်ရှိ EV/Fielder သတ်မှတ်ချက်ကို ဖယ်ရှားမည်။ နောက် Login တွင် Driver က ပြန်ရွေးရပါမည်။"
                        )
                    )
                },
                confirmButton = {
                    Button(
                        onClick = { resetVehicleClass(target) },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = com.chris.mingalarpar.ui.theme.MPBrand.Danger
                        ),
                        shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape
                    ) {
                        Text(com.chris.mingalarpar.utils.AppText.t("Reset", "Reset ချမည်"))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showVehicleClassResetFor = null }) {
                        Text(com.chris.mingalarpar.utils.AppText.t("Cancel", "မလုပ်တော့ပါ"))
                    }
                },
                containerColor = com.chris.mingalarpar.ui.theme.MPBrand.SurfaceSoft
            )
        }

        if (selectedUser != null) {
            BackHandler { selectedUser = null }
            val targetAcc = selectedUser!!.account
            val isTargetBanned = targetAcc.bannedUntil > System.currentTimeMillis()
            val actions = ManageAccountActionPolicy.actionsFor(
                operatorRole = currentUserAccount?.role,
                targetRole = targetAcc.role
            )

            AlertDialog(
                onDismissRequest = { selectedUser = null },
                shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape,
                title = { Text(com.chris.mingalarpar.utils.AppText.t("Manage: ${selectedUser!!.profile?.name ?: targetAcc.userId}", "စီမံရန်: ${selectedUser!!.profile?.name ?: targetAcc.userId}"), fontWeight = FontWeight.Bold) },
                text = {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                    ) {
                        if (currentUserAccount?.role.equals("SuperAdmin", ignoreCase = true) &&
                            !targetAcc.role.equals("SuperAdmin", ignoreCase = true) && targetAcc.objectId.isNotBlank()) {
                            com.taxi.core.ui.components.PermanentPhoneBanAction(
                                accountId = targetAcc.objectId, label = targetAcc.userId,
                                onChanged = { until ->
                                    users = users.map { if (it.account.objectId == targetAcc.objectId) it.copy(account = it.account.copy(bannedUntil = until)) else it }
                                    selectedUser = null
                                }
                            )
                        }
                        if (actions.canViewProfile) {
                            OutlinedButton(
                                onClick = {
                                    profileUser = selectedUser
                                    selectedUser = null
                                },
                                modifier = Modifier.fillMaxWidth(),
                                shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape
                            ) {
                                Icon(Icons.Default.Person, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                                Text(com.chris.mingalarpar.utils.AppText.t("View profile", "ကိုယ်ရေးအချက်အလက် ကြည့်ရန်"))
                            }
                            Spacer(Modifier.height(10.dp))
                        }

                        if (com.chris.mingalarpar.repository.ManageUsersSearchRepository
                                .isShadowSuperAdminRole(targetAcc.role)
                        ) {
                            Text("⚠️ ဤအကောင့်သည် SuperAdmin ဖြစ်သောကြောင့် ပြုပြင်၍မရပါ။", color = com.chris.mingalarpar.ui.theme.MPBrand.Danger, fontWeight = FontWeight.Bold)
                        } else {
                            if (actions.canChangeRole) {
                                if (targetAcc.role.equals("Customer", ignoreCase = true)) {
                                    Text(
                                        com.chris.mingalarpar.utils.AppText.t(
                                            "Customer and operator roles are separate; account history and identity cannot be reassigned.",
                                            "Customer နှင့် Operator သီးခြားဖြစ်သည်။ Account ID နှင့် မှတ်တမ်းကို အခြားအကောင့်သို့ ပြန်မသုံးနိုင်ပါ။"
                                        ),
                                        color = MPBrand.Gold,
                                        fontWeight = FontWeight.Bold
                                    )
                                } else {
                                    Text(com.chris.mingalarpar.utils.AppText.t("Change operator role:", "Operator ရာထူးပြောင်းရန်:"), fontWeight = FontWeight.Bold)
                                    Spacer(Modifier.height(8.dp))
                                    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        val setRole = { newRole: String ->
                                            scope.launch(Dispatchers.IO) {
                                                try {
                                                    V39BusinessApi.financial(
                                                        "MANAGE_USER_ROLE",
                                                        JSONObject()
                                                            .put("targetUserId", targetAcc.userId)
                                                            .put("newRole", newRole),
                                                        "staff-role:${targetAcc.userId}:$newRole"
                                                    )
                                                    com.chris.mingalarpar.repository.ManageUsersSearchRepository.invalidateMemoryCache()
                                                    withContext(Dispatchers.Main) {
                                                        users = users.map {
                                                            if (it.account.userId == targetAcc.userId) {
                                                                it.copy(account = it.account.copy(role = newRole))
                                                            } else it
                                                        }
                                                        Toast.makeText(context, "$newRole ရာထူးသို့ ပြောင်းလိုက်ပါပြီ", Toast.LENGTH_SHORT).show()
                                                        selectedUser = null
                                                    }
                                                } catch (error: Exception) {
                                                    withContext(Dispatchers.Main) {
                                                        Toast.makeText(
                                                            context,
                                                            "Role ပြောင်းမရပါ: ${error.message ?: "Unknown error"}",
                                                            Toast.LENGTH_LONG
                                                        ).show()
                                                    }
                                                }
                                            }
                                        }
                                        if (com.chris.mingalarpar.repository.ManageUsersSearchRepository.isShadowSuperAdminRole(currentUserAccount?.role)) {
                                            Button(onClick = { setRole("Admin") }, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = Color.DarkGray),
                                                shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape) { Text(com.chris.mingalarpar.utils.AppText.t("Admin", "အက်ဒမင်")) }
                                        }
                                        Button(onClick = { setRole("Monitor") }, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = MPBrand.Red),
    shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape) { Text("Monitor") }
                                        Button(onClick = { setRole("Driver") }, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = com.chris.mingalarpar.ui.theme.MPBrand.Success),
    shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape) { Text(com.chris.mingalarpar.utils.AppText.t("Driver", "ယာဉ်မောင်း")) }
                                    }
                                }
                                Spacer(Modifier.height(16.dp))
                            }

                            // Direct EV/Fielder reassignment is intentionally absent.
                            // Registration owns the fixed value; this reset only unlocks
                            // the Driver's next-login selection flow.
                            if (
                                actions.canResetVehicleClass &&
                                com.taxi.core.core.domain.AccountRole.fromWire(targetAcc.role) ==
                                    com.taxi.core.core.domain.AccountRole.DRIVER
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        showVehicleClassResetFor = selectedUser
                                        selectedUser = null
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape
                                ) {
                                    Text(
                                        com.chris.mingalarpar.utils.AppText.t(
                                            "Reset Vehicle Class",
                                            "EV / Fielder ပြန်ရွေးရန် Reset ချမည်"
                                        ),
                                        color = com.chris.mingalarpar.ui.theme.MPBrand.Danger
                                    )
                                }
                                Spacer(Modifier.height(8.dp))
                            }

                            if (actions.canResetPasscode) {
                                Button(
                                    enabled = !accountCommandBusy,
                                    onClick = {
                                        accountCommandBusy = true
                                        scope.launch {
                                            try {
                                                val pin = AccountManagementRepository.resetPasscode(targetAcc.phone)
                                                resetPasscodeResult = targetAcc.phone to pin
                                                selectedUser = null
                                            } catch (error: Exception) {
                                                Toast.makeText(context, error.message ?: "Passcode reset failed", Toast.LENGTH_LONG).show()
                                            } finally {
                                                accountCommandBusy = false
                                            }
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = PrimaryColor),
                                    shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape
                                ) { Text(com.chris.mingalarpar.utils.AppText.t("Reset Passcode to 1234", "Passcode 1234 သို့ ပြောင်းမည်"), color = SecondaryColor) }

                                Spacer(Modifier.height(8.dp))

                            }

                            if (actions.canBan) {
                                if (isTargetBanned) {
                                    OutlinedButton(
                                        onClick = {
                                            scope.launch(Dispatchers.IO) {
                                                try {
                                                    AccountManagementRepository.setBan(targetAcc.phone, 0L)
                                                    withContext(Dispatchers.Main) { Toast.makeText(context, com.chris.mingalarpar.utils.AppText.t("Ban removed", "ဒဏ်ရိုက်ထားခြင်းမှ ပယ်ဖျက်ပြီးပါပြီ"), Toast.LENGTH_SHORT).show(); users = users.map { if (it.account.phone == targetAcc.phone) it.copy(account = it.account.copy(bannedUntil = 0L)) else it }; selectedUser = null }
                                                } catch (error: Exception) {
                                                    withContext(Dispatchers.Main) { Toast.makeText(context, error.message ?: "Unban failed", Toast.LENGTH_LONG).show() }
                                                }
                                            }
                                        },
                                        modifier = Modifier.fillMaxWidth(),
                                        shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape
                                    ) { Text(com.chris.mingalarpar.utils.AppText.t("Remove ban", "ဒဏ်ရိုက်ထားခြင်းမှ ဖြုတ်မည်"), color = com.chris.mingalarpar.ui.theme.MPBrand.Success) }
                                } else {
                                    OutlinedButton(onClick = { showBanDialogFor = selectedUser; selectedUser = null }, modifier = Modifier.fillMaxWidth(),
    shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape) { Text(com.chris.mingalarpar.utils.AppText.t("Ban order acceptance", "Order လက်ခံခွင့် ပိတ်မည်"), color = com.chris.mingalarpar.ui.theme.MPBrand.Danger) }
                                }

                                Spacer(Modifier.height(8.dp))

                            }

                            if (actions.canDeleteAccount) {
                                    Button(
                                        onClick = {
                                            scope.launch(Dispatchers.IO) {
                                                try {
                                                    AccountManagementRepository.archive(targetAcc.phone)
                                                    withContext(Dispatchers.Main) { Toast.makeText(context, "အကောင့်ကို အပြီးဖျက်သိမ်းလိုက်ပါပြီ", Toast.LENGTH_SHORT).show(); users = users.filter { it.account.phone != targetAcc.phone }; selectedUser = null }
                                                } catch (error: Exception) {
                                                    withContext(Dispatchers.Main) { Toast.makeText(context, error.message ?: "Delete failed", Toast.LENGTH_LONG).show() }
                                                }
                                            }
                                        },
                                        modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = com.chris.mingalarpar.ui.theme.MPBrand.Danger),
                                        shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape
                                    ) { Text("အကောင့် အပြီးဖျက်သိမ်းမည် (Delete)", color = Color.White) }
                            }
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { selectedUser = null }) { Text(if(isEnglishMode) "Close" else "ပိတ်မည်") } },
                containerColor = com.chris.mingalarpar.ui.theme.MPBrand.SurfaceSoft
            )
        }

    resetPasscodeResult?.let { (phone, pin) ->
        AlertDialog(
            properties = androidx.compose.ui.window.DialogProperties(securePolicy = androidx.compose.ui.window.SecureFlagPolicy.SecureOn),
            onDismissRequest = {},
            title = { Text(com.chris.mingalarpar.utils.AppText.t("Passcode reset to 1234", "Passcode 1234 သို့ ပြောင်းပြီးပါပြီ")) },
            text = { Text("$phone\nDefault Passcode: $pin\n\n" + com.chris.mingalarpar.utils.AppText.t(
                "When the user signs in with 1234, the app goes directly to the Change Password screen to set a new 6-digit passcode.",
                "နောက်တစ်ကြိမ် 1234 ဖြင့် Login ဝင်သည်နှင့် Passcode အသစ် (အနည်းဆုံး ၆ လုံး) ပြောင်းရန် Form ဆီ တန်းရောက်ပါမည်။")) },
            confirmButton = { TextButton(onClick = { resetPasscodeResult = null }) { Text("OK") } }
        )
    }

    profileUser?.let { target ->
            com.chris.mingalarpar.ui.screens.sharedscreen.ManagedUserProfileDialog(
                account = target.account,
                initialProfile = target.profile,
                onDismiss = { profileUser = null }
            )
        }
    }
}
