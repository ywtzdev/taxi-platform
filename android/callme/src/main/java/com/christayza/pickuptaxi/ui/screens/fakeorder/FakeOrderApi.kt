package com.christayza.pickuptaxi.ui.screens.fakeorder

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Base64
import com.christayza.pickuptaxi.core.backend.V39BusinessApi
import com.christayza.pickuptaxi.feature.locations.GoogleMapsSavedLocationResolver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.math.BigDecimal
import java.util.UUID

/**
 *
 * Sends one authenticated CREATE_TEST_ORDER_V1 command through the existing V39
 * client. V39 relays only this exact TEST action to Push; Push independently validates
 * the session, creator allowlist, presentation-only accepted User ID and
 * creator-entered Google Maps point before unrestricted global FCM fan-out.
 */
object FakeOrderApi {
    private const val MAX_AUDIO_BYTES = 420 * 1024
    private const val MAX_RECORDED_AUDIO_MS = 25_000L
    /** FAST 1-3 s, MEDIUM 3-10 s, SLOW 10-30 s after the countdown; NONE = nobody takes it. */
    val TAKE_MODES = listOf("FAST", "MEDIUM", "SLOW", "NONE")

    data class CreateResult(
        val eventId: String,
        val displayId: String,
        val acceptedUserId: String,
        val acceptedName: String,
        val recipientCount: Int,
        val acceptAt: Long,
        val status: String,
        val normalizedLocationLink: String
    )

    suspend fun create(
        context: Context,
        creatorUserId: String,
        orderSuffix: String,
        acceptedUserId: String,
        locationLink: String,
        audioFile: File,
        introAudioDurationMs: Long,
        // CALLMETAXI_FAKE_ORDER_REALISM_V2
        pickupText: String = "",
        acceptMode: String = "FAST"
    ): CreateResult = withContext(Dispatchers.IO) {
        require(acceptMode in TAKE_MODES) { "ယူမည့်အချိန် မမှန်ပါ။" }
        val noTaker = acceptMode == "NONE"
        require(FakeOrderAccess.canCreate(creatorUserId)) { "App Order access မရှိပါ။" }
        require(orderSuffix.matches(Regex("""\d{3}"""))) {
            "Order ID နောက်ဆုံး ဂဏန်း ၃ လုံး ပြည့်ရပါမည်။"
        }
        require(noTaker && acceptedUserId.isEmpty() || acceptedUserId.matches(Regex("""\d{4}"""))) {
            "Accept User ID ဂဏန်း ၄ လုံး ပြည့်ရပါမည်။"
        }
        require(audioFile.isFile && audioFile.length() in 1..MAX_AUDIO_BYTES.toLong()) {
            "Audio Record သည် 1 byte မှ 420 KiB အတွင်း ဖြစ်ရပါမည်။"
        }

        val resolvedLocation = GoogleMapsSavedLocationResolver.resolve(
            context = context.applicationContext,
            rawLink = locationLink,
            // Fake Order stores the coordinate, not this resolver-only fallback name.
            manualNameFallback = "Selected Location"
        ).getOrNull()
        val point = resolvedLocation?.point?.takeIf {
            it.latitude in -90.0..90.0 &&
                it.longitude in -180.0..180.0 &&
                (it.latitude != 0.0 || it.longitude != 0.0)
        }
        val normalizedLocationLink = if (point != null) {
            canonicalGoogleMapsLink(
                latitude = point.latitude,
                longitude = point.longitude
            )
        } else {
            // Some valid Google Maps share links identify a place/address but expose no
            // latitude/longitude in redirects or HTML. Keep the exact creator-form link;
            // recipients can still open the same location directly in Google Maps.
            validatedDirectGoogleMapsLink(locationLink)
        }
        val recordedDuration = audioDurationMs(audioFile)
        require(recordedDuration in 250L..MAX_RECORDED_AUDIO_MS) {
            "Audio Record သည် 0.25–25 seconds အတွင်း ဖြစ်ရပါမည်။"
        }
        require(introAudioDurationMs in 0L..15_000L) {
            "Order intro audio duration မမှန်ပါ။"
        }

        val payload = JSONObject()
            .put("operationKey", "test-order:${System.currentTimeMillis()}:${UUID.randomUUID()}")
            .put("orderSuffix", orderSuffix)
            .put("acceptedUserId", acceptedUserId)
            .put("locationLink", normalizedLocationLink)
            .put("recordedAudioDurationMs", recordedDuration)
            .put("introAudioDurationMs", introAudioDurationMs.coerceAtLeast(0L))
            .put("audioBase64", Base64.encodeToString(audioFile.readBytes(), Base64.NO_WRAP))
            .put("testDisclosure", "TEST")
            .put("acceptMode", acceptMode)
            .put("pickupText", pickupText.trim().take(120))
        if (point != null) {
            payload
                .put("latitude", point.latitude)
                .put("longitude", point.longitude)
        }

        // Uses the already-authenticated V39 client. V39 only relays this exact TEST
        // action to the Push Function; the Push Function revalidates the same session.
        val result = V39BusinessApi.call(
            action = "CREATE_TEST_ORDER_V1",
            payload = payload
        )
        CreateResult(
            eventId = result.optString("eventId"),
            displayId = result.optString("displayId"),
            acceptedUserId = result.optString("acceptedUserId"),
            acceptedName = result.optString("acceptedName"),
            recipientCount = result.optInt("recipientCount", 0),
            acceptAt = result.optLong("acceptAt", 0L),
            status = result.optString("status", "QUEUED"),
            normalizedLocationLink = normalizedLocationLink
        )
    }

    fun audioDurationMs(file: File): Long {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
                ?.coerceAtLeast(0L)
                ?: 0L
        } finally {
            retriever.release()
        }
    }

    private fun canonicalGoogleMapsLink(
        latitude: Double,
        longitude: Double
    ): String {
        val latitudeText = BigDecimal.valueOf(latitude).stripTrailingZeros().toPlainString()
        val longitudeText = BigDecimal.valueOf(longitude).stripTrailingZeros().toPlainString()
        return "https://www.google.com/maps/search/?api=1&query=$latitudeText,$longitudeText"
    }

    private fun validatedDirectGoogleMapsLink(rawLink: String): String {
        val link = rawLink.trim()
        require(link.length in 8..1_000) {
            "Google Maps Link မမှန်ပါ။"
        }
        val uri = runCatching { Uri.parse(link) }.getOrNull()
            ?: throw IllegalArgumentException("Google Maps Link format မမှန်ပါ။")
        require(uri.scheme.equals("https", ignoreCase = true)) {
            "HTTPS Google Maps Link သာ အသုံးပြုနိုင်ပါသည်။"
        }
        val host = uri.host.orEmpty().lowercase().trimEnd('.')
        val path = uri.path.orEmpty()
        val allowed =
            host == "maps.app.goo.gl" ||
                (host == "goo.gl" && path.startsWith("/maps")) ||
                host == "maps.google.com" ||
                ((host == "google.com" || host.endsWith(".google.com")) &&
                    path.startsWith("/maps")) ||
                (Regex("""(?:^|\.)google\.[a-z]{2,3}(?:\.[a-z]{2})?$""").matches(host) &&
                    path.startsWith("/maps"))
        require(allowed) {
            "Google Maps link domain မဟုတ်ပါ။"
        }
        return link
    }
}
