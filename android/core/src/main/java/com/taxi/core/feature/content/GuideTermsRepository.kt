package com.taxi.core.feature.content

import com.taxi.core.backend.Backend
import org.json.JSONObject

enum class GuideContentSection(val wireValue: String) {
    Usage("usage"),
    Terms("terms")
}

data class PublishedGuideContent(
    val section: GuideContentSection,
    val content: String,
    val version: Int,
    val updatedAt: Long,
    val updatedBy: String,
    val updatedByRole: String
)

data class GuideTermsBundle(
    val usage: PublishedGuideContent,
    val terms: PublishedGuideContent
) {
    fun section(value: GuideContentSection): PublishedGuideContent = when (value) {
        GuideContentSection.Usage -> usage
        GuideContentSection.Terms -> terms
    }

    fun replacing(value: PublishedGuideContent): GuideTermsBundle = when (value.section) {
        GuideContentSection.Usage -> copy(usage = value)
        GuideContentSection.Terms -> copy(terms = value)
    }
}

data class GuideUsageSection(
    val id: String,
    val title: String,
    val body: String,
    val imageFileId: String,
    val imageUrl: String,
    val imageWidth: Int,
    val imageHeight: Int,
    val sortOrder: Long,
    val version: Int
)

data class GuideUsagePage(
    val sections: List<GuideUsageSection>,
    val nextCursor: String
)

data class GuideImagePayload(
    val base64: String,
    val mime: String,
    val width: Int,
    val height: Int
)

enum class GuideImageMode(val wireValue: String) {
    Keep("KEEP"),
    Remove("REMOVE"),
    Replace("REPLACE")
}

object GuideTermsRepository {
    const val MAX_CONTENT_CHARS = 50_000
    const val MAX_USAGE_TITLE_CHARS = 160
    const val MAX_USAGE_BODY_CHARS = 20_000
    const val USAGE_PAGE_SIZE = 25

    suspend fun loadPublished(): Result<GuideTermsBundle> = runCatching {
        val response = Backend.call(
            action = "PUBLIC_GUIDE_TERMS_GET",
            attachSession = false
        )
        require(response.optInt("schemaVersion") == 1) {
            "အသုံးပြုပုံနှင့် စည်းကမ်းချက်များ data version မကိုက်ညီပါ။"
        }
        GuideTermsBundle(
            usage = parse(GuideContentSection.Usage, response.optJSONObject("usage")),
            terms = parse(GuideContentSection.Terms, response.optJSONObject("terms"))
        )
    }

    suspend fun update(
        section: GuideContentSection,
        content: String,
        expectedVersion: Int
    ): Result<PublishedGuideContent> = runCatching {
        val normalized = content.replace("\r\n", "\n").trim()
        require(normalized.isNotEmpty()) { "စာသား အလွတ်မထားရပါ။" }
        require(normalized.length <= MAX_CONTENT_CHARS) {
            "စာသားအရှည် ${MAX_CONTENT_CHARS} လုံးထက် မကျော်ရပါ။"
        }
        require(expectedVersion > 0) { "Content version မမှန်ပါ။ ပြန်ဖွင့်ပြီး ထပ်စမ်းပါ။" }

        val response = Backend.call(
            action = "GUIDE_TERMS_UPDATE",
            payload = JSONObject()
                .put("section", section.wireValue)
                .put("content", normalized)
                .put("expectedVersion", expectedVersion)
        )
        parse(section, response)
    }

    suspend fun loadUsagePage(cursor: String = ""): Result<GuideUsagePage> = runCatching {
        val payload = JSONObject().put("limit", USAGE_PAGE_SIZE)
        if (cursor.isNotBlank()) payload.put("cursor", cursor)
        val response = Backend.call(
            action = "PUBLIC_GUIDE_USAGE_LIST",
            payload = payload,
            attachSession = false
        )
        require(response.optInt("schemaVersion") == 2) {
            "အသုံးပြုပုံများ data version မကိုက်ညီပါ။"
        }
        val values = response.optJSONArray("sections")
            ?: throw IllegalStateException("အသုံးပြုပုံ Section မရရှိပါ။")
        GuideUsagePage(
            sections = buildList {
                for (index in 0 until values.length()) add(parseUsage(values.getJSONObject(index)))
            },
            nextCursor = response.optString("nextCursor")
        )
    }

    suspend fun createUsageSection(
        title: String,
        body: String,
        image: GuideImagePayload?
    ): Result<GuideUsageSection> = runCatching {
        val payload = usageTextPayload(title, body)
        image?.let {
            payload.put("imageBase64", it.base64)
                .put("imageMime", it.mime)
                .put("imageWidth", it.width)
                .put("imageHeight", it.height)
        }
        parseUsage(Backend.call("GUIDE_USAGE_SECTION_CREATE", payload))
    }

    suspend fun updateUsageSection(
        section: GuideUsageSection,
        title: String,
        body: String,
        imageMode: GuideImageMode,
        image: GuideImagePayload? = null
    ): Result<GuideUsageSection> = runCatching {
        val payload = usageTextPayload(title, body)
            .put("sectionId", section.id)
            .put("expectedVersion", section.version)
            .put("imageMode", imageMode.wireValue)
        if (imageMode == GuideImageMode.Replace) {
            val replacement = requireNotNull(image) { "အစားထိုးမည့်ပုံ မရရှိပါ။" }
            payload.put("imageBase64", replacement.base64)
                .put("imageMime", replacement.mime)
                .put("imageWidth", replacement.width)
                .put("imageHeight", replacement.height)
        }
        parseUsage(Backend.call("GUIDE_USAGE_SECTION_UPDATE", payload))
    }

    suspend fun moveUsageSection(section: GuideUsageSection, direction: String): Result<Unit> =
        runCatching {
            require(direction == "UP" || direction == "DOWN") { "ရွှေ့မည့်ဦးတည်ချက် မမှန်ပါ။" }
            Backend.call(
                action = "GUIDE_USAGE_SECTION_MOVE",
                payload = JSONObject()
                    .put("sectionId", section.id)
                    .put("expectedVersion", section.version)
                    .put("direction", direction)
            )
            Unit
        }

    suspend fun deleteUsageSection(section: GuideUsageSection): Result<Unit> = runCatching {
        Backend.call(
            action = "GUIDE_USAGE_SECTION_DELETE",
            payload = JSONObject()
                .put("sectionId", section.id)
                .put("expectedVersion", section.version)
        )
        Unit
    }

    private fun usageTextPayload(title: String, body: String): JSONObject {
        val normalizedTitle = title.trim()
        val normalizedBody = body.replace("\r\n", "\n").trim()
        require(normalizedTitle.isNotEmpty()) { "Section ခေါင်းစဉ် မဖြစ်မနေထည့်ပါ။" }
        require(normalizedTitle.length <= MAX_USAGE_TITLE_CHARS) {
            "ခေါင်းစဉ် ${MAX_USAGE_TITLE_CHARS} လုံးထက် မကျော်ရပါ။"
        }
        require(normalizedBody.isNotEmpty()) { "Section စာသား မဖြစ်မနေထည့်ပါ။" }
        require(normalizedBody.length <= MAX_USAGE_BODY_CHARS) {
            "စာသား ${MAX_USAGE_BODY_CHARS} လုံးထက် မကျော်ရပါ။"
        }
        return JSONObject().put("title", normalizedTitle).put("body", normalizedBody)
    }

    private fun parseUsage(value: JSONObject): GuideUsageSection {
        val id = value.optString("id")
        val title = value.optString("title")
        val body = value.optString("body")
        val version = value.optInt("version")
        require(id.isNotBlank() && title.isNotBlank() && body.isNotBlank() && version > 0) {
            "အသုံးပြုပုံ Section data မမှန်ပါ။"
        }
        return GuideUsageSection(
            id = id,
            title = title,
            body = body,
            imageFileId = value.optString("imageFileId"),
            imageUrl = value.optString("imageUrl"),
            imageWidth = value.optInt("imageWidth"),
            imageHeight = value.optInt("imageHeight"),
            sortOrder = value.optLong("sortOrder"),
            version = version
        )
    }

    private fun parse(expected: GuideContentSection, value: JSONObject?): PublishedGuideContent {
        requireNotNull(value) { "${expected.wireValue} content မရရှိပါ။" }
        require(value.optString("section") == expected.wireValue) {
            "${expected.wireValue} content section မကိုက်ညီပါ။"
        }
        val content = value.optString("content")
        val version = value.optInt("version")
        require(content.isNotBlank() && content.length <= MAX_CONTENT_CHARS) {
            "${expected.wireValue} content မမှန်ပါ။"
        }
        require(version > 0) { "${expected.wireValue} content version မမှန်ပါ။" }
        return PublishedGuideContent(
            section = expected,
            content = content,
            version = version,
            updatedAt = value.optLong("updatedAt"),
            updatedBy = value.optString("updatedBy"),
            updatedByRole = value.optString("updatedByRole")
        )
    }
}
