package com.christayza.pickuptaxi.utils

import android.content.Context
import android.media.MediaPlayer

/** Completion speech owns a strong player until native completion, across UI changes. */
internal object CustomerCompletionAudio {
    private val lock=Any()
    private var ownedPlayer: MediaPlayer?=null
    private var ownerEpoch=""

    fun play(context: Context,rawId: Int,expectedEpoch: String): Boolean=synchronized(lock){
        val app=context.applicationContext
        if(!SessionEventGate.isCurrent(expectedEpoch)||OrderAutoAudioPolicy.isSilent(app))return@synchronized false
        val previous=ownedPlayer
        // A paused announcement-coordinated player must also finish instead of restarting.
        if(previous!=null&&ownerEpoch==expectedEpoch&&runCatching{previous.duration>0}.getOrDefault(false))return@synchronized true
        previous?.let{release(it)}
        var candidate: MediaPlayer?=null
        val started=runCatching {
            val player=MediaPlayer.create(app,rawId)?:return@runCatching false
            candidate=player;ownedPlayer=player;ownerEpoch=expectedEpoch
            player.isLooping=false
            player.setOnCompletionListener{finished->synchronized(lock){release(finished)}}
            player.setOnErrorListener{failed,_,_->synchronized(lock){release(failed)};true}
            // Still obeys explicit logout/mute and announcement pause/resume policy.
            // It is deliberately not a short notification in AppAudioRegistry.
            OrderAutoAudioPolicy.bindRecordedPlayer(app,player)
            if(!SessionEventGate.isCurrent(expectedEpoch)||OrderAutoAudioPolicy.isSilent(app))return@runCatching false
            OrderAutoAudioPolicy.startIfCurrent(app,player)
        }.getOrDefault(false)
        if(!started)candidate?.let{release(it)}
        started
    }
    private fun release(player: MediaPlayer){
        if(ownedPlayer===player){ownedPlayer=null;ownerEpoch=""}
        OrderAutoAudioPolicy.unbindRecordedPlayer(player)
        runCatching{player.setOnCompletionListener(null);player.setOnErrorListener(null)}
        runCatching{player.release()}
    }
}
