package com.christayza.pickuptaxi.utils

internal object RecordingSilenceRules {
    fun hardBlockReason(recordingAlreadyActive: Boolean, communicationActive: Boolean): String? = when {
        recordingAlreadyActive -> "RECORDING_ALREADY_ACTIVE"
        communicationActive -> "CALL_OR_COMMUNICATION_ACTIVE"
        else -> null
    }

    fun shouldRestore(currentVolume: Int?, originalVolume: Int): Boolean =
        originalVolume >= 0 && (currentVolume == null || currentVolume == 0)
}
