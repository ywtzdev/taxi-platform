package com.chris.mingalarpar.utils

import android.content.Context

/** Raw-only Customer lifecycle playback using Mingalarpar's recording and silence guards. */
internal object CustomerLifecycleAudio {
    fun play(context: Context, rawId: Int, expectedEpoch: String): Boolean {
        if (!SessionEventGate.isCurrent(expectedEpoch) || OrderRecordingAudioFocus.isActive() ||
            OrderAutoAudioPolicy.isSilent(context)) return false
        // Retry the same bundled asset once; never fabricate a replacement ringtone.
        return AppAudioRegistry.playRawOnly(context, rawId, expectedEpoch) ||
            AppAudioRegistry.playRawOnly(context, rawId, expectedEpoch)
    }
}
