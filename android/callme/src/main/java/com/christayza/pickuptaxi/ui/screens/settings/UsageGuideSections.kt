package com.christayza.pickuptaxi.ui.screens.settings

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.taxi.core.feature.content.GuideImageMode
import com.christayza.pickuptaxi.feature.content.GuideImageProcessor
import com.taxi.core.feature.content.GuideTermsRepository
import com.taxi.core.feature.content.GuideUsageSection
import com.christayza.pickuptaxi.ui.theme.BackgroundColor
import com.christayza.pickuptaxi.ui.theme.PrimaryColor
import com.christayza.pickuptaxi.ui.theme.SecondaryColor
import com.christayza.pickuptaxi.ui.theme.SurfaceColor
import com.christayza.pickuptaxi.ui.theme.SurfaceVariantColor
import com.christayza.pickuptaxi.ui.theme.TextMuted
import com.christayza.pickuptaxi.ui.theme.TextPrimary
import kotlinx.coroutines.launch
import com.taxi.core.ui.screens.settings.GuideLinkifiedText

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UsageGuideSections(canEdit: Boolean, refreshKey: Int) {
    val context = LocalContext.current
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    var sections by remember { mutableStateOf<List<GuideUsageSection>>(emptyList()) }
    var cursor by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(true) }
    var loadingMore by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var actionError by remember { mutableStateOf("") }
    var workingId by remember { mutableStateOf("") }

    var editorOpen by remember { mutableStateOf(false) }
    var editingSection by remember { mutableStateOf<GuideUsageSection?>(null) }
    var draftTitle by remember { mutableStateOf("") }
    var draftBody by remember { mutableStateOf("") }
    var pickedImage by remember { mutableStateOf<Uri?>(null) }
    var removeExistingImage by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var editorError by remember { mutableStateOf("") }
    var deleteTarget by remember { mutableStateOf<GuideUsageSection?>(null) }
    var expandedImage by remember { mutableStateOf("") }

    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            pickedImage = uri
            removeExistingImage = false
            editorError = ""
        }
    }

    fun openEditor(section: GuideUsageSection?) {
        editingSection = section
        draftTitle = section?.title.orEmpty()
        draftBody = section?.body.orEmpty()
        pickedImage = null
        removeExistingImage = false
        editorError = ""
        editorOpen = true
    }

    suspend fun reload() {
        loading = true
        error = ""
        GuideTermsRepository.loadUsagePage()
            .onSuccess {
                sections = it.sections
                cursor = it.nextCursor
            }
            .onFailure {
                error = it.message.orEmpty().ifBlank { "အသုံးပြုပုံများကို မရရှိပါ။" }
            }
        loading = false
    }

    LaunchedEffect(refreshKey) { reload() }

    when {
        loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = PrimaryColor)
        }
        error.isNotBlank() -> Box(
            Modifier.fillMaxSize().padding(24.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(error, color = Color(0xFFB00020), textAlign = TextAlign.Center)
                Spacer(Modifier.height(12.dp))
                Button(onClick = { scope.launch { reload() } }) { Text("ပြန်စမ်းမည်") }
            }
        }
        else -> LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (canEdit) {
                item(key = "create") {
                    Button(
                        onClick = { openEditor(null) },
                        modifier = Modifier.fillMaxWidth().height(52.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = PrimaryColor)
                    ) {
                        Icon(Icons.Default.Add, null)
                        Text(" Section အသစ်ဖန်တီးမည်", fontWeight = FontWeight.ExtraBold)
                    }
                }
            }
            if (actionError.isNotBlank()) {
                item(key = "action-error") {
                    Text(
                        actionError,
                        modifier = Modifier.fillMaxWidth(),
                        color = Color(0xFFB00020),
                        textAlign = TextAlign.Center
                    )
                }
            }
            if (sections.isEmpty()) {
                item(key = "empty") {
                    Card(colors = CardDefaults.cardColors(containerColor = SurfaceVariantColor)) {
                        Text(
                            if (canEdit) "အသုံးပြုပုံ Section မရှိသေးပါ။ အပေါ်မှ အသစ်ဖန်တီးနိုင်ပါသည်။"
                            else "အသုံးပြုပုံများကို မကြာမီ ထည့်သွင်းပေးပါမည်။",
                            modifier = Modifier.fillMaxWidth().padding(24.dp),
                            color = TextPrimary,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
            itemsIndexed(sections, key = { _, section -> section.id }) { index, section ->
                UsageSectionCard(
                    section = section,
                    number = index + 1,
                    canEdit = canEdit,
                    working = workingId == section.id,
                    canMoveUp = index > 0,
                    canMoveDown = index < sections.lastIndex || cursor.isNotBlank(),
                    onOpenImage = { expandedImage = section.imageUrl },
                    onEdit = { openEditor(section) },
                    onDelete = { deleteTarget = section },
                    onMove = { direction ->
                        scope.launch {
                            workingId = section.id
                            actionError = ""
                            GuideTermsRepository.moveUsageSection(section, direction)
                                .onSuccess { reload() }
                                .onFailure {
                                    actionError = it.message.orEmpty().ifBlank { "Section ရွှေ့မရပါ။" }
                                }
                            workingId = ""
                        }
                    }
                )
            }
            if (cursor.isNotBlank()) {
                item(key = "load-more-$cursor") {
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                loadingMore = true
                                actionError = ""
                                GuideTermsRepository.loadUsagePage(cursor)
                                    .onSuccess { page ->
                                        sections = (sections + page.sections).distinctBy { it.id }
                                        cursor = page.nextCursor
                                    }
                                    .onFailure {
                                        actionError = it.message.orEmpty().ifBlank { "နောက်ထပ် Section များ မရရှိပါ။" }
                                    }
                                loadingMore = false
                            }
                        },
                        enabled = !loadingMore,
                        modifier = Modifier.fillMaxWidth().height(50.dp)
                    ) {
                        if (loadingMore) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        else Text("နောက်ထပ်ဖော်ပြရန်")
                    }
                }
            }
        }
    }

    if (editorOpen) {
        GuideSectionEditor(
            existing = editingSection,
            title = draftTitle,
            body = draftBody,
            pickedImage = pickedImage,
            removeExistingImage = removeExistingImage,
            saving = saving,
            error = editorError,
            onTitleChange = { if (it.length <= GuideTermsRepository.MAX_USAGE_TITLE_CHARS) draftTitle = it },
            onBodyChange = { if (it.length <= GuideTermsRepository.MAX_USAGE_BODY_CHARS) draftBody = it },
            onPickImage = { imagePicker.launch("image/*") },
            onRemoveImage = {
                pickedImage = null
                removeExistingImage = true
            },
            onDismiss = { if (!saving) editorOpen = false },
            onSave = {
                scope.launch {
                    saving = true
                    editorError = ""
                    runCatching {
                        val image = pickedImage?.let { GuideImageProcessor.prepare(context.contentResolver, it) }
                        val current = editingSection
                        if (current == null) {
                            GuideTermsRepository.createUsageSection(draftTitle, draftBody, image).getOrThrow()
                        } else {
                            val mode = when {
                                image != null -> GuideImageMode.Replace
                                removeExistingImage -> GuideImageMode.Remove
                                else -> GuideImageMode.Keep
                            }
                            GuideTermsRepository.updateUsageSection(
                                section = current,
                                title = draftTitle,
                                body = draftBody,
                                imageMode = mode,
                                image = image
                            ).getOrThrow()
                        }
                    }.onSuccess {
                        editorOpen = false
                        reload()
                    }.onFailure {
                        editorError = it.message.orEmpty().ifBlank { "Section ကို မသိမ်းနိုင်ပါ။" }
                    }
                    saving = false
                }
            }
        )
    }

    deleteTarget?.let { section ->
        AlertDialog(
            onDismissRequest = { if (workingId.isBlank()) deleteTarget = null },
            title = { Text("Section ကို အပြီးဖျက်မည်") },
            text = { Text("“${section.title}” နှင့် တွဲထားသော Image ကို ပြန်ယူမရအောင် အပြီးဖျက်ပါမည်။") },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch {
                        workingId = section.id
                        actionError = ""
                        GuideTermsRepository.deleteUsageSection(section)
                            .onSuccess {
                                deleteTarget = null
                                reload()
                            }
                            .onFailure {
                                actionError = it.message.orEmpty().ifBlank { "Section ကို ဖျက်မရပါ။" }
                            }
                        workingId = ""
                    }
                }) { Text("အပြီးဖျက်မည်", color = Color(0xFFB00020)) }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("မဖျက်တော့ပါ") }
            }
        )
    }

    if (expandedImage.isNotBlank()) {
        var imageScale by remember(expandedImage) { mutableFloatStateOf(1f) }
        var imageOffset by remember(expandedImage) { mutableStateOf(Offset.Zero) }
        val transformState = rememberTransformableState { zoomChange, panChange, _ ->
            val nextScale = (imageScale * zoomChange).coerceIn(1f, 5f)
            imageOffset = if (nextScale == 1f) Offset.Zero else imageOffset + panChange
            imageScale = nextScale
        }
        Dialog(onDismissRequest = { expandedImage = "" }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Box(
                modifier = Modifier.fillMaxSize().background(Color.Black),
                contentAlignment = Alignment.Center
            ) {
                AsyncImage(
                    model = expandedImage,
                    contentDescription = "အသုံးပြုပုံ Image အပြည့်အစုံ",
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(12.dp)
                        .graphicsLayer {
                            scaleX = imageScale
                            scaleY = imageScale
                            translationX = imageOffset.x
                            translationY = imageOffset.y
                        }
                        .transformable(transformState),
                    contentScale = ContentScale.Fit
                )
                IconButton(
                    onClick = { expandedImage = "" },
                    modifier = Modifier.align(Alignment.TopEnd).padding(18.dp)
                        .background(Color.Black.copy(alpha = 0.65f), RoundedCornerShape(50))
                ) {
                    Icon(Icons.Default.Close, "Image ပိတ်ရန်", tint = Color.White)
                }
                Text(
                    "လက်နှစ်ချောင်းဖြင့် Zoom / ရွှေ့နိုင်ပါသည်",
                    modifier = Modifier.align(Alignment.BottomCenter).padding(24.dp)
                        .background(Color.Black.copy(alpha = 0.65f), RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    color = Color.White,
                    fontSize = 12.sp
                )
            }
        }
    }
}

@Composable
private fun UsageSectionCard(
    section: GuideUsageSection,
    number: Int,
    canEdit: Boolean,
    working: Boolean,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onOpenImage: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onMove: (String) -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = SurfaceColor),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "$number. ${section.title}",
                    modifier = Modifier.weight(1f),
                    color = PrimaryColor,
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 18.sp,
                    lineHeight = 27.sp
                )
                if (canEdit) {
                    IconButton(onClick = { onMove("UP") }, enabled = canMoveUp && !working) {
                        Icon(Icons.Default.ArrowUpward, "အပေါ်ရွှေ့ရန်")
                    }
                    IconButton(onClick = { onMove("DOWN") }, enabled = canMoveDown && !working) {
                        Icon(Icons.Default.ArrowDownward, "အောက်ရွှေ့ရန်")
                    }
                    IconButton(onClick = onEdit, enabled = !working) {
                        Icon(Icons.Default.Edit, "ပြင်ဆင်ရန်")
                    }
                    IconButton(onClick = onDelete, enabled = !working) {
                        Icon(Icons.Default.Delete, "အပြီးဖျက်ရန်", tint = Color(0xFFB00020))
                    }
                }
            }
            if (section.imageUrl.isNotBlank()) {
                Spacer(Modifier.height(12.dp))
                val ratio = if (section.imageWidth > 0 && section.imageHeight > 0) {
                    section.imageWidth.toFloat() / section.imageHeight.toFloat()
                } else 1.5f
                AsyncImage(
                    model = section.imageUrl,
                    contentDescription = section.title,
                    modifier = Modifier.fillMaxWidth().aspectRatio(ratio.coerceIn(0.65f, 2.2f))
                        .clip(RoundedCornerShape(12.dp)).clickable(onClick = onOpenImage),
                    contentScale = ContentScale.Fit
                )
            }
            Spacer(Modifier.height(12.dp))
            GuideLinkifiedText(
                text = section.body,
                color = TextPrimary,
                fontSize = 15.sp,
                lineHeight = 25.sp
            )
            if (working) {
                Spacer(Modifier.height(10.dp))
                CircularProgressIndicator(Modifier.size(20.dp).align(Alignment.CenterHorizontally), strokeWidth = 2.dp)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GuideSectionEditor(
    existing: GuideUsageSection?,
    title: String,
    body: String,
    pickedImage: Uri?,
    removeExistingImage: Boolean,
    saving: Boolean,
    error: String,
    onTitleChange: (String) -> Unit,
    onBodyChange: (String) -> Unit,
    onPickImage: () -> Unit,
    onRemoveImage: () -> Unit,
    onDismiss: () -> Unit,
    onSave: () -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnBackPress = !saving)
    ) {
        Surface(modifier = Modifier.fillMaxSize(), color = BackgroundColor) {
            Scaffold(
                containerColor = BackgroundColor,
                topBar = {
                    TopAppBar(
                        title = { Text(if (existing == null) "Section အသစ်" else "Section ပြင်ဆင်ရန်", color = SecondaryColor) },
                        navigationIcon = {
                            IconButton(onClick = onDismiss, enabled = !saving) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, "ပြန်ရန်", tint = SecondaryColor)
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(containerColor = PrimaryColor)
                    )
                },
                bottomBar = {
                    Row(
                        modifier = Modifier.fillMaxWidth().background(SurfaceColor).navigationBarsPadding().padding(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedButton(onClick = onDismiss, enabled = !saving, modifier = Modifier.weight(1f)) {
                            Text("မသိမ်းတော့ပါ")
                        }
                        Button(onClick = onSave, enabled = !saving, modifier = Modifier.weight(1f)) {
                            if (saving) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                            else Text("သိမ်းမည်", fontWeight = FontWeight.ExtraBold)
                        }
                    }
                }
            ) { padding ->
                LazyColumn(
                    modifier = Modifier.fillMaxSize().padding(padding),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    item {
                        OutlinedTextField(
                            value = title,
                            onValueChange = onTitleChange,
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("ခေါင်းစဉ် — မဖြစ်မနေ") },
                            supportingText = { Text("${title.length} / ${GuideTermsRepository.MAX_USAGE_TITLE_CHARS}") },
                            enabled = !saving,
                            singleLine = true
                        )
                    }
                    item {
                        OutlinedTextField(
                            value = body,
                            onValueChange = onBodyChange,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 220.dp),
                            label = { Text("စာသား — မဖြစ်မနေ") },
                            supportingText = { Text("${body.length} / ${GuideTermsRepository.MAX_USAGE_BODY_CHARS}") },
                            enabled = !saving
                        )
                    }
                    item {
                        Text("Image — Optional (Section တစ်ခုလျှင် တစ်ပုံ)", fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(8.dp))
                        val preview: Any? = pickedImage ?: existing?.imageUrl?.takeIf { !removeExistingImage && it.isNotBlank() }
                        if (preview != null) {
                            AsyncImage(
                                model = preview,
                                contentDescription = "ရွေးထားသော Image",
                                modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp).clip(RoundedCornerShape(12.dp)),
                                contentScale = ContentScale.Fit
                            )
                            Spacer(Modifier.height(8.dp))
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            OutlinedButton(onClick = onPickImage, enabled = !saving, modifier = Modifier.weight(1f)) {
                                Icon(Icons.Default.Image, null)
                                Text(if (preview == null) " ပုံရွေးမည်" else " ပုံပြောင်းမည်")
                            }
                            if (preview != null) {
                                OutlinedButton(onClick = onRemoveImage, enabled = !saving, modifier = Modifier.weight(1f)) {
                                    Icon(Icons.Default.RemoveCircleOutline, null)
                                    Text(" ပုံဖြုတ်မည်")
                                }
                            }
                        }
                    }
                    if (error.isNotBlank()) {
                        item { Text(error, color = Color(0xFFB00020), textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()) }
                    }
                    item {
                        Text(
                            "ရွေးထားသောပုံကို App က အချိုးမပျက်စေဘဲ 1600px / 420 KiB အောက် အလိုအလျောက် ပြင်ဆင်ပေးပါမည်။",
                            color = TextMuted,
                            fontSize = 12.sp,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }
    }
}
