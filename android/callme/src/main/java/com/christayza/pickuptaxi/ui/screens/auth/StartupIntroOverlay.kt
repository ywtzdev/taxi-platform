package com.christayza.pickuptaxi.ui.screens.auth

import android.media.MediaPlayer
import android.net.Uri
import android.util.Log
import android.widget.VideoView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.christayza.pickuptaxi.R
import kotlinx.coroutines.delay

private const val INTRO_TAG = "CallMeTaxiIntro"

// Process-memory only. No DB / Appwrite / SharedPreferences write.
private object StartupIntroProcessGate {
    @Volatile
    var shown: Boolean = false
}

private enum class StartupIntroStage {
    VIDEO,
    SERVER_CONNECTING,
    DONE
}

@Composable
fun StartupIntroOverlay(skipIntro: Boolean = false) {
    val shouldShow = remember(skipIntro) {
        if (skipIntro) {
            StartupIntroProcessGate.shown = true
            false
        } else if (StartupIntroProcessGate.shown) {
            false
        } else {
            StartupIntroProcessGate.shown = true
            true
        }
    }

    var stage by remember {
        mutableStateOf(
            if (shouldShow) StartupIntroStage.VIDEO else StartupIntroStage.DONE
        )
    }

    if (stage == StartupIntroStage.DONE) return

    BackHandler(enabled = true) { }

    LaunchedEffect(stage) {
        if (stage == StartupIntroStage.SERVER_CONNECTING) {
            // Brief visual bridge; startup/session work is already running underneath.
            delay(850L)
            stage = StartupIntroStage.DONE
        }
    }

    when (stage) {
        StartupIntroStage.VIDEO -> {
            StableLocalIntroVideo(
                onComplete = {
                    stage = StartupIntroStage.SERVER_CONNECTING
                }
            )
        }

        StartupIntroStage.SERVER_CONNECTING -> ServerConnectingVisualBridge()
        StartupIntroStage.DONE -> Unit
    }
}

@Composable
private fun StableLocalIntroVideo(
    onComplete: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val latestOnComplete by rememberUpdatedState(onComplete)

    var videoView: VideoView? by remember { mutableStateOf(null) }
    var finished by remember { mutableStateOf(false) }

    fun finishOnce(reason: String) {
        if (!finished) {
            finished = true
            Log.i(INTRO_TAG, "finish=$reason")
            latestOnComplete()
        }
    }

    // Stop hardware video decoding immediately if backgrounded so Mali/MediaCodec
    // surfaces are never torn down mid-frame.
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                runCatching { videoView?.stopPlayback() }
                finishOnce("lifecycle-${event.name.lowercase()}")
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Decoder/resource failure must never trap startup.
    LaunchedEffect(Unit) {
        delay(6_000L)
        if (!finished) {
            Log.w(INTRO_TAG, "watchdog fallback")
            finishOnce("watchdog")
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { viewContext ->
                VideoView(viewContext).apply {
                    // Do NOT set a TextureView-style background API.
                    // Pure black is already provided by the Compose parent Box.
                    setZOrderOnTop(false)

                    val uri = Uri.parse(
                        "android.resource://${viewContext.packageName}/${R.raw.call_me_taxi_intro}"
                    )

                    setOnPreparedListener { player ->
                        runCatching {
                            Log.i(
                                INTRO_TAG,
                                "prepared duration=${player.duration}ms " +
                                    "video=${player.videoWidth}x${player.videoHeight}"
                            )

                            player.isLooping = false
                            player.setVolume(0f, 0f)

                            runCatching {
                                player.setVideoScalingMode(
                                    MediaPlayer.VIDEO_SCALING_MODE_SCALE_TO_FIT
                                )
                            }

                            start()
                            Log.i(INTRO_TAG, "playback-start")
                        }.onFailure { err ->
                            Log.e(INTRO_TAG, "VideoView prepare/start failed", err)
                            finishOnce("prepare-failed")
                        }
                    }

                    setOnCompletionListener {
                        Log.i(INTRO_TAG, "playback-complete")
                        finishOnce("completion")
                    }

                    setOnErrorListener { _, what, extra ->
                        Log.e(
                            INTRO_TAG,
                            "VideoView error what=$what extra=$extra"
                        )
                        finishOnce("error-$what-$extra")
                        true
                    }

                    runCatching { setVideoURI(uri) }
                        .onFailure { err ->
                            Log.e(INTRO_TAG, "VideoView setVideoURI failed", err)
                            finishOnce("uri-failed")
                        }

                    videoView = this
                }
            }
        )
    }

    DisposableEffect(Unit) {
        onDispose {
            Log.i(INTRO_TAG, "dispose")
            runCatching {
                videoView?.setOnPreparedListener(null)
                videoView?.setOnCompletionListener(null)
                videoView?.setOnErrorListener(null)
                videoView?.stopPlayback()
            }
            videoView = null
        }
    }
}

@Composable
private fun ServerConnectingVisualBridge() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 24.dp)
    ) {
        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Image(
                painter = painterResource(R.drawable.callmetaxi_mark),
                contentDescription = "Call Me Taxi",
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxWidth(0.48f)
            )

            Spacer(Modifier.height(10.dp))

            Text(
                text = "CALL ME TAXI",
                color = Color(0xFFF4F0E7),
                fontSize = 28.sp,
                fontWeight = FontWeight.Black,
                letterSpacing = 2.sp,
                textAlign = TextAlign.Center
            )

            Spacer(Modifier.height(22.dp))

            LinearProgressIndicator(
                modifier = Modifier
                    .width(126.dp)
                    .height(4.dp),
                color = Color(0xFFF4F0E7),
                trackColor = Color(0xFFF4F0E7).copy(alpha = 0.14f)
            )

            Spacer(Modifier.height(10.dp))

            Text(
                text = "ဆာဗာချိတ်ဆက်နေပါသည်…",
                color = Color(0xFFF4F0E7).copy(alpha = 0.72f),
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center
            )
        }

        Text(
            text = "FAST  •  SECURE",
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 22.dp),
            color = Color(0xFFF4F0E7).copy(alpha = 0.56f),
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            letterSpacing = 1.4.sp
        )
    }
}
