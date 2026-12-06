package com.chris.mingalarpar.ui.screens.customer

import android.content.Context
import com.chris.mingalarpar.utils.AppwriteClient
import com.chris.mingalarpar.utils.SessionEventGate
import io.appwrite.ID
import io.appwrite.models.InputFile
import java.io.File

/** Legacy name retained for callers; VPS voice uploads always require a signed-in owner. */
internal object CustomerAnonymousOrderAudioUploader {
    suspend fun upload(context: Context, file: File): String {
        val owner = SessionEventGate.snapshot() ?: error("Login ပြန်ဝင်ပါ။")
        require(file.exists() && file.isFile && file.length() in 1..30_000_000) { "Order voice file မမှန်ပါ။" }
        val uploaded = AppwriteClient.storage.createFile(AppwriteClient.BUCKET_ID, ID.unique(), InputFile.fromFile(file))
        SessionEventGate.requireCurrent(owner.epoch)
        return "${AppwriteClient.ENDPOINT}/storage/buckets/${AppwriteClient.BUCKET_ID}/files/${uploaded.id}/view?project=${AppwriteClient.PROJECT_ID}"
    }
}
