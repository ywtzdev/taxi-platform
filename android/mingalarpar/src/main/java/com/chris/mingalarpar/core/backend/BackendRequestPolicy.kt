package com.chris.mingalarpar.core.backend

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request

/** Pure request policy: account/test credentials must never follow arbitrary media URLs. */
object BackendRequestPolicy {
    private val sensitive = listOf("x-callme-session", "x-mingalar-staging", "x-appwrite-key", "authorization", "cookie")
    fun isBackend(url: String, endpoint: String): Boolean {
        val target = url.toHttpUrlOrNull() ?: return false
        val base = endpoint.toHttpUrlOrNull() ?: return false
        val prefix = base.encodedPath.trimEnd('/')
        return target.scheme == "https" && base.scheme == "https" && target.host == base.host && target.port == base.port &&
            (target.encodedPath == prefix || target.encodedPath.startsWith("$prefix/"))
    }
    fun authorize(request: Request, endpoint: String, token: String, legacyAccess: String): Request {
        val builder = request.newBuilder()
        sensitive.forEach(builder::removeHeader)
        if (isBackend(request.url.toString(), endpoint)) {
            builder.header("x-mingalar-transport", "explicit")
            if (token.isNotBlank()) builder.header("x-callme-session", token)
        }
        return builder.build()
    }
}
