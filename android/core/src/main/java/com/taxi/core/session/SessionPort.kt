package com.taxi.core.session

import android.content.Context
import com.taxi.core.brand.Brand
import kotlinx.coroutines.flow.StateFlow

/** Process-local active session identity stamp. */
data class SessionStamp(
    val epoch: String,
    val phone: String,
    val userId: String,
    val startedAt: Long,
    val role: String = ""
)

/** Narrow port to the host app's SessionEventGate. */
interface SessionPort {
    fun snapshot(): SessionStamp?
    fun isCurrent(expected: String?): Boolean
    fun runIfCurrent(expected: String?, block: () -> Unit): Boolean
    fun requireCurrent(expected: String?)
    val sessionEpoch: StateFlow<String>
    fun appContext(): Context?
}

/** Process-wide delegate to the host app's installed [SessionPort]. */
object Session {
    val sessionEpoch: StateFlow<String> get() = Brand.ports.session.sessionEpoch
    fun snapshot(): SessionStamp? = Brand.ports.session.snapshot()
    fun isCurrent(expected: String?): Boolean = Brand.ports.session.isCurrent(expected)
    fun runIfCurrent(expected: String?, block: () -> Unit): Boolean = Brand.ports.session.runIfCurrent(expected, block)
    fun requireCurrent(expected: String?) = Brand.ports.session.requireCurrent(expected)
    fun appContext(): Context? = Brand.ports.session.appContext()
}
