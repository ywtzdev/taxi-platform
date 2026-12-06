package com.christayza.pickuptaxi.utils

import android.content.Context
import android.media.MediaPlayer
import com.christayza.pickuptaxi.R
import java.util.concurrent.ConcurrentHashMap

/**
 *
 * T30 -> kyotin30 ONLY
 * T20 -> kyotin20 ONLY
 * all other actions -> silent
 */
object ScheduledReminderAudio {
    private const val PREFS = "CallMeTaxiScheduledReminderAudio"
    private const val CANCELLED_PREFIX = "cancelled:"

    private val playedKeys = ConcurrentHashMap.newKeySet<String>()
    private val cancelledOrderIds = ConcurrentHashMap.newKeySet<String>()
    private val activePlayers = ConcurrentHashMap<String, MediaPlayer>()

    @JvmStatic
    fun playOnce(context: Context, action: String, orderId: String) {
        if (!SessionEventGate.isActive()) return
        val resId = when (action) {
            "SCHEDULED_ORDER_T30" -> R.raw.kyotin30
            "SCHEDULED_ORDER_T20" -> R.raw.kyotin20
            else -> return
        }

        val exactOrderId = orderId.trim()
        if (exactOrderId.isEmpty()) return
        if (isCancelled(context, exactOrderId)) return

        val key = "$action:$exactOrderId"
        if (!playedKeys.add(key)) return

        val player = runCatching {
            MediaPlayer.create(context.applicationContext, resId)
        }.getOrNull()

        if (player == null) {
            playedKeys.remove(key)
            return
        }

        activePlayers[key] = player
        OrderAutoAudioPolicy.bindRecordedPlayer(context, player)
        player.setOnCompletionListener { completed ->
            activePlayers.remove(key, completed)
            runCatching { completed.release() }
        }
        player.setOnErrorListener { failed, _, _ ->
            activePlayers.remove(key, failed)
            runCatching { failed.release() }
            true
        }

        runCatching { OrderAutoAudioPolicy.startIfCurrent(context, player) }.onFailure {
            activePlayers.remove(key, player)
            playedKeys.remove(key)
            runCatching { player.release() }
        }
    }

    @JvmStatic
    fun cancelOrder(orderId: String) {
        val exactOrderId = orderId.trim()
        if (exactOrderId.isEmpty()) return
        cancelledOrderIds.add(exactOrderId)
        stopActivePlayers(exactOrderId)
    }

    @JvmStatic
    fun cancelOrder(context: Context, orderId: String) {
        val exactOrderId = orderId.trim()
        if (exactOrderId.isEmpty()) return
        cancelledOrderIds.add(exactOrderId)
        runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(CANCELLED_PREFIX + exactOrderId, true)
                .apply()
        }
        stopActivePlayers(exactOrderId)
    }

    private fun isCancelled(context: Context, orderId: String): Boolean {
        if (orderId in cancelledOrderIds) return true
        val persisted = runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(CANCELLED_PREFIX + orderId, false)
        }.getOrDefault(false)
        if (persisted) cancelledOrderIds.add(orderId)
        return persisted
    }

    fun stopAll() {
        activePlayers.values.toList().forEach { player ->
            OrderAutoAudioPolicy.unbindRecordedPlayer(player)
            runCatching { if (player.isPlaying) player.stop() }
            runCatching { player.release() }
        }
        activePlayers.clear()
        playedKeys.clear()
    }

    private fun stopActivePlayers(orderId: String) {
        val suffix = ":$orderId"
        activePlayers.entries.toList().forEach { (key, player) ->
            if (key.endsWith(suffix) && activePlayers.remove(key, player)) {
                runCatching { if (player.isPlaying) player.stop() }
                runCatching { player.release() }
            }
        }
    }
}
