package com.chris.mingalarpar.ui.screens.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.taxi.core.feature.content.GuideContentSection
import com.taxi.core.feature.content.GuideTermsBundle
import com.taxi.core.feature.content.GuideTermsRepository
import com.taxi.core.feature.content.PublishedGuideContent
import com.chris.mingalarpar.ui.theme.BackgroundColor
import com.chris.mingalarpar.ui.theme.OutlineColor
import com.chris.mingalarpar.ui.theme.PrimaryColor
import com.chris.mingalarpar.ui.theme.SecondaryColor
import com.chris.mingalarpar.ui.theme.SurfaceColor
import com.chris.mingalarpar.ui.theme.TextMuted
import com.chris.mingalarpar.ui.theme.TextPrimary
import kotlinx.coroutines.launch
import com.chris.mingalarpar.ui.screens.auth.SoftwareTermsScreen
import com.taxi.core.ui.screens.settings.GuideLinkifiedText

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GuideTermsScreen(
    requireAcceptance: Boolean,
    canEdit: Boolean,
    onAccept: () -> Unit = {},
    onDecline: () -> Unit = {},
    onBack: () -> Unit
) {
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    var bundle by remember { mutableStateOf<GuideTermsBundle?>(null) }
    var loading by remember { mutableStateOf(true) }
    var loadError by remember { mutableStateOf("") }
    var refreshKey by remember { mutableIntStateOf(0) }
    var selected by remember {
        mutableStateOf(if (requireAcceptance) GuideContentSection.Terms else GuideContentSection.Usage)
    }

    if (!requireAcceptance && selected == GuideContentSection.Terms) {
        SoftwareTermsScreen(
            requireAcceptance = false,
            canEdit = canEdit,
            onBack = onBack
        )
        return
    }

    var editing by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var saveError by remember { mutableStateOf("") }
    val scrollState = rememberScrollState()
    val current = bundle?.section(selected)
    // MINGALARPAR_TERMS_REACHED_END_V2: end counts within 48 dp and stays reached for this version.
    val endSlackPx = with(androidx.compose.ui.platform.LocalDensity.current) { 48.dp.roundToPx() }
    var reachedEnd by remember { mutableStateOf(false) }
    val canAccept = current != null && reachedEnd

    fun beginEdit() {
        val content = current ?: return
        draft = content.content
        saveError = ""
        editing = true
    }

    BackHandler {
        when {
            editing -> editing = false
            requireAcceptance -> onDecline()
            else -> onBack()
        }
    }

    LaunchedEffect(refreshKey) {
        loading = true
        loadError = ""
        GuideTermsRepository.loadPublished()
            .onSuccess { bundle = it }
            .onFailure {
                loadError = it.message.orEmpty().ifBlank {
                    "အသုံးပြုပုံနှင့် စည်းကမ်းချက်များကို မရရှိပါ။ Internet စစ်ပြီး ထပ်စမ်းပါ။"
                }
            }
        loading = false
    }

    LaunchedEffect(selected, current?.version) {
        reachedEnd = false
        scrollState.scrollTo(0)
        if (current != null) launch {
            androidx.compose.runtime.snapshotFlow {
                scrollState.maxValue != Int.MAX_VALUE && scrollState.value >= scrollState.maxValue - endSlackPx
            }.collect { atEnd -> if (atEnd) reachedEnd = true }
        }
        editing = false
        saveError = ""
    }

    Scaffold(
        containerColor = BackgroundColor,
        topBar = {
            CenterAlignedTopAppBar(
                title = {
                    Text(
                        if (requireAcceptance) "ဆော့ဖ်ဝဲ အသုံးပြုသူများအတွက် စည်းကမ်းချက်များ"
                        else "အသုံးပြုပုံ နှင့် စည်းကမ်းချက်များ",
                        fontWeight = FontWeight.ExtraBold,
                        color = SecondaryColor,
                        fontSize = if (requireAcceptance) 15.sp else 17.sp
                    )
                },
                navigationIcon = {
                    IconButton(
                        onClick = {
                            when {
                                editing -> editing = false
                                requireAcceptance -> onDecline()
                                else -> onBack()
                            }
                        }
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "နောက်သို့", tint = SecondaryColor)
                    }
                },
                actions = {
                    if (!editing && !loading) {
                        IconButton(onClick = { refreshKey += 1 }) {
                            Icon(Icons.Default.Refresh, "ပြန်တင်ရန်", tint = SecondaryColor)
                        }
                    }
                    if (
                        !requireAcceptance && canEdit && current != null && !editing &&
                        selected == GuideContentSection.Terms
                    ) {
                        IconButton(onClick = ::beginEdit) {
                            Icon(Icons.Default.Edit, "ပြင်ဆင်ရန်", tint = SecondaryColor)
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = PrimaryColor)
            )
        },
        bottomBar = {
            when {
                editing -> EditActions(
                    saving = saving,
                    saveError = saveError,
                    onCancel = { editing = false },
                    onSave = {
                        current?.let { content ->
                            scope.launch {
                                saving = true
                                saveError = ""
                                GuideTermsRepository.update(
                                    section = selected,
                                    content = draft,
                                    expectedVersion = content.version
                                ).onSuccess { updated ->
                                    bundle = bundle?.replacing(updated)
                                    editing = false
                                }.onFailure {
                                    saveError = it.message.orEmpty().ifBlank {
                                        "သိမ်းဆည်းမှု မအောင်မြင်ပါ။ ပြန်စမ်းပါ။"
                                    }
                                }
                                saving = false
                            }
                        }
                    }
                )
                requireAcceptance && current != null -> if (requireAcceptance) { AcceptanceActions(
                    enabled = canAccept,
                    showConsentControls = requireAcceptance,
                    onAccept = onAccept,
                    onDecline = onDecline
                ) }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            if (!requireAcceptance) {
                TabRow(
                    selectedTabIndex = if (selected == GuideContentSection.Usage) 0 else 1,
                    containerColor = SurfaceColor,
                    contentColor = PrimaryColor
                ) {
                    Tab(
                        selected = selected == GuideContentSection.Usage,
                        onClick = { selected = GuideContentSection.Usage },
                        text = { Text("အသုံးပြုပုံများ", fontWeight = FontWeight.Bold) }
                    )
                    Tab(
                        selected = selected == GuideContentSection.Terms,
                        onClick = { selected = GuideContentSection.Terms },
                        text = { Text("စည်းကမ်းချက်များ (Terms & Conditions)", fontWeight = FontWeight.Bold) }
                    )
                }
            }

            when {
                !requireAcceptance && selected == GuideContentSection.Usage -> UsageGuideSections(
                    canEdit = canEdit,
                    refreshKey = refreshKey
                )
                loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = PrimaryColor)
                }
                loadError.isNotBlank() -> LoadError(
                    message = loadError,
                    onRetry = { refreshKey += 1 }
                )
                current == null -> LoadError(
                    message = "Content မရရှိပါ။",
                    onRetry = { refreshKey += 1 }
                )
                editing -> Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp)
                ) {
                    Text(
                        "${sectionTitle(selected)} ကို ပြင်ဆင်နေသည်",
                        color = PrimaryColor,
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 18.sp
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "# ခေါင်းစဉ်၊ ## အခန်းခေါင်းစဉ်၊ - အချက်စာရင်း ပုံစံကို အသုံးပြုနိုင်ပါသည်။",
                        color = TextMuted,
                        fontSize = 12.sp
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = draft,
                        onValueChange = {
                            if (it.length <= GuideTermsRepository.MAX_CONTENT_CHARS) draft = it
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        enabled = !saving,
                        label = { Text(sectionTitle(selected)) },
                        supportingText = {
                            Text("${draft.length} / ${GuideTermsRepository.MAX_CONTENT_CHARS}")
                        }
                    )
                }
                else -> PublishedContent(
                    value = current,
                    requireAcceptance = requireAcceptance,
                    scrollState = scrollState
                )
            }
        }
    }
}

@Composable
private fun PublishedContent(
    value: PublishedGuideContent,
    requireAcceptance: Boolean,
    scrollState: androidx.compose.foundation.ScrollState
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .padding(horizontal = 16.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        value.content.lineSequence().forEach { raw ->
            val line = raw.trim()
            when {
                line.isEmpty() -> Spacer(Modifier.height(2.dp))
                line.startsWith("# ") -> Text(
                    line.removePrefix("# "),
                    modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                    color = PrimaryColor,
                    fontSize = 23.sp,
                    lineHeight = 34.sp,
                    fontWeight = FontWeight.ExtraBold,
                    textAlign = TextAlign.Center
                )
                line.startsWith("## ") -> Text(
                    line.removePrefix("## "),
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(PrimaryColor, RoundedCornerShape(12.dp))
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    color = SecondaryColor,
                    fontSize = 17.sp,
                    lineHeight = 26.sp,
                    fontWeight = FontWeight.ExtraBold
                )
                line.startsWith("### ") -> Text(
                    line.removePrefix("### "),
                    modifier = Modifier.padding(top = 6.dp),
                    color = PrimaryColor,
                    fontSize = 16.sp,
                    lineHeight = 25.sp,
                    fontWeight = FontWeight.ExtraBold
                )
                line.startsWith("- ") -> RuleCard(line.removePrefix("- "))
                else -> GuideLinkifiedText(
                    text = line,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                    color = TextPrimary,
                    fontSize = 15.sp,
                    lineHeight = 25.sp
                )
            }
        }

        if (requireAcceptance) {
            HorizontalDivider(color = OutlineColor.copy(alpha = 0.4f))
            Text(
                "“လက်ခံပြီး ဆက်သွားမည်” ကို နှိပ်ခြင်းဖြင့် အထက်ပါ စည်းကမ်းချက်များကို ဖတ်ရှုနားလည်ပြီး လိုက်နာရန် သဘောတူပါသည်။",
                modifier = Modifier.fillMaxWidth().padding(8.dp),
                color = TextMuted,
                fontSize = 14.sp,
                lineHeight = 23.sp,
                textAlign = TextAlign.Center
            )
        }

        Text(
            "ထုတ်ပြန်မှု Version ${value.version}",
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            color = TextMuted,
            fontSize = 11.sp,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(6.dp))
    }
}

@Composable
private fun RuleCard(text: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(SurfaceColor, RoundedCornerShape(14.dp))
            .border(1.dp, OutlineColor.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
            .padding(14.dp),
        verticalAlignment = Alignment.Top
    ) {
        Box(
            modifier = Modifier
                .padding(top = 6.dp)
                .size(8.dp)
                .background(PrimaryColor, CircleShape)
        )
        GuideLinkifiedText(
            text = text,
            modifier = Modifier.padding(start = 12.dp).weight(1f),
            color = TextPrimary,
            fontSize = 15.sp,
            lineHeight = 25.sp
        )
    }
}

@Composable
private fun LoadError(message: String, onRetry: () -> Unit) {
    Box(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Card(colors = CardDefaults.cardColors(containerColor = SurfaceColor)) {
            Column(
                modifier = Modifier.padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(message, color = Color(0xFFB00020), textAlign = TextAlign.Center)
                Button(onClick = onRetry, colors = ButtonDefaults.buttonColors(containerColor = PrimaryColor)) {
                    Icon(Icons.Default.Refresh, null)
                    Text(" ပြန်စမ်းမည်")
                }
            }
        }
    }
}

@Composable
private fun AcceptanceActions(enabled: Boolean, onAccept: () -> Unit, onDecline: () -> Unit,
    showConsentControls: Boolean,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(SurfaceColor)
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (!enabled) {
            Text(
                "စည်းကမ်းချက်များကို အောက်ဆုံးအထိ ဖတ်ရှုပြီးမှ ဆက်သွားနိုင်ပါမည်။",
                modifier = Modifier.fillMaxWidth(),
                color = TextMuted,
                fontSize = 12.sp,
                textAlign = TextAlign.Center
            )
        }
        if (showConsentControls) {
Button(
            onClick = onAccept,
            enabled = enabled,
            modifier = Modifier.fillMaxWidth().height(52.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = PrimaryColor,
                contentColor = SecondaryColor
            )
        ) {
            Text("လက်ခံပြီး ဆက်သွားမည်", fontWeight = FontWeight.ExtraBold)
        }
        }
        if (showConsentControls) {
OutlinedButton(
            onClick = onDecline,
            modifier = Modifier.fillMaxWidth().height(52.dp)
        ) {
            Text("လက်မခံပါ", color = Color(0xFFB00020), fontWeight = FontWeight.Bold)
        }
        }
    }
}

@Composable
private fun EditActions(
    saving: Boolean,
    saveError: String,
    onCancel: () -> Unit,
    onSave: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(SurfaceColor)
            .navigationBarsPadding()
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (saveError.isNotBlank()) {
            Text(
                saveError,
                modifier = Modifier.fillMaxWidth(),
                color = Color(0xFFB00020),
                fontSize = 12.sp,
                textAlign = TextAlign.Center
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(
                onClick = onCancel,
                enabled = !saving,
                modifier = Modifier.weight(1f).height(50.dp)
            ) { Text("မသိမ်းတော့ပါ") }
            Button(
                onClick = onSave,
                enabled = !saving,
                modifier = Modifier.weight(1f).height(50.dp),
                colors = ButtonDefaults.buttonColors(containerColor = PrimaryColor)
            ) {
                if (saving) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                else Text("သိမ်းမည်", fontWeight = FontWeight.ExtraBold)
            }
        }
    }
}

private fun sectionTitle(section: GuideContentSection): String = when (section) {
    GuideContentSection.Usage -> "အသုံးပြုပုံများ"
    GuideContentSection.Terms -> "စည်းကမ်းချက်များ"
}
