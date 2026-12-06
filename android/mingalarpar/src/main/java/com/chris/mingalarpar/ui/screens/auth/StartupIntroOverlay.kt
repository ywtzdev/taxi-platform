package com.chris.mingalarpar.ui.screens.auth

import android.media.MediaPlayer
import android.net.Uri
import android.util.Log
import android.widget.VideoView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.chris.mingalarpar.R
import com.chris.mingalarpar.ui.theme.MPBrand
import kotlinx.coroutines.delay

private const val INTRO_LOG_TAG = "MingalarParIntro"
private const val INTRO_REVISION = "mingalarpar_fhd_l42_v4_6s2_balanced"
private const val INTRO_WATCHDOG_MS = 8_000L
private const val INTRO_SKIP_DELAY_MS = 1_000L
private const val INTRO_VIDEO_ASPECT = 1080f / 2048f

private const val STAGE_VIDEO = "video"
private const val STAGE_STATIC = "static"
private const val STAGE_BRIDGE = "bridge"
private const val STAGE_DONE = "done"

/** Prevents an unfinished overlay being mounted twice in one process. */
private object StartupIntroProcessGate {
    private var claimedRevision: String? = null

    @Synchronized
    fun claim(revision: String): Boolean {
        if (claimedRevision == revision) return false
        claimedRevision = revision
        return true
    }
}

/**
 * Presentation-only cold-start overlay.
 *
 * AppNavigator and all existing backend/session startup effects keep running
 * underneath this layer. Eligibility is stored separately from auth prefs so
 * logout and passcode changes never replay the branded intro.
 */
@Composable
fun StartupIntroOverlay(
    skipIntro: Boolean = false,
    onVisibilityChanged: (Boolean) -> Unit = {}
) {
    val initialStage = remember(skipIntro) {
        if (skipIntro) {
            StartupIntroProcessGate.claim(INTRO_REVISION)
            STAGE_DONE
        } else if (!StartupIntroProcessGate.claim(INTRO_REVISION)) {
            STAGE_DONE
        } else {
            STAGE_VIDEO
        }
    }
    var stage by rememberSaveable { mutableStateOf(initialStage) }
    var skipVisible by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(skipIntro) {
        if (skipIntro && stage != STAGE_DONE) {
            stage = STAGE_DONE
            skipVisible = false
        }
    }

    fun enterBridge(reason: String) {
        if (stage == STAGE_VIDEO || stage == STAGE_STATIC) {
            Log.i(INTRO_LOG_TAG, "presentation-finished reason=$reason")
            stage = STAGE_BRIDGE
            skipVisible = false
        }
    }

    LaunchedEffect(stage) {
        onVisibilityChanged(stage != STAGE_DONE)
        when (stage) {
            STAGE_VIDEO, STAGE_STATIC -> {
                skipVisible = false
                delay(INTRO_SKIP_DELAY_MS)
                skipVisible = true
            }

            STAGE_BRIDGE -> {
                delay(300L)
stage = STAGE_DONE
            }
        }
    }

    if (stage == STAGE_DONE) return

    DisposableEffect(Unit) {
        onDispose { onVisibilityChanged(false) }
    }

    BackHandler(enabled = true) { /* Startup presentation is skipped with its own control. */ }

    Box(modifier = Modifier.fillMaxSize().background(MPBrand.Navy)) {
        when (stage) {
            STAGE_VIDEO -> IntroVideo(
                onComplete = { enterBridge("complete") },
                onFallback = {
                    if (stage == STAGE_VIDEO) {
                        Log.w(INTRO_LOG_TAG, "video-fallback-to-poster")
                        stage = STAGE_STATIC
                    }
                }
            )

            STAGE_STATIC -> ReducedMotionIntro(
                onComplete = { enterBridge("reduced-motion") }
            )

            STAGE_BRIDGE -> IntroConnectionBridge()
        }

        // Modal input shield. The NavHost continues loading underneath, but
        // cannot receive taps or gestures through the presentation. Skip is
        // composed after this layer and remains the top-most interactive child.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            awaitPointerEvent().changes.forEach { it.consume() }
                        }
                    }
                }
        )

        if (skipVisible && (stage == STAGE_VIDEO || stage == STAGE_STATIC)) {
            TextButton(
                onClick = { enterBridge("skip") },
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(top = 8.dp, end = 12.dp),
                colors = ButtonDefaults.textButtonColors(contentColor = MPBrand.White)
            ) {
                Text(
                    text = "Skip",
                    fontWeight = FontWeight.Bold,
                    letterSpacing = .4.sp
                )
            }
        }
    }
}

@Composable
private fun IntroVideo(
    onComplete: () -> Unit,
    onFallback: () -> Unit
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val latestOnComplete by rememberUpdatedState(onComplete)
    val latestOnFallback by rememberUpdatedState(onFallback)
    var videoView by remember { mutableStateOf<VideoView?>(null) }
    var finished by remember { mutableStateOf(false) }

    fun finishOnce(reason: String) {
        if (finished) return
        finished = true
        Log.i(INTRO_LOG_TAG, "video-finish reason=$reason")
        latestOnComplete()
    }

    fun fallbackOnce(reason: String) {
        if (finished) return
        finished = true
        Log.w(INTRO_LOG_TAG, "video-fallback reason=$reason")
        latestOnFallback()
    }

    LaunchedEffect(Unit) {
        delay(INTRO_WATCHDOG_MS)
        if (!finished) {
            Log.w(INTRO_LOG_TAG, "video-watchdog")
            fallbackOnce("watchdog")
        }
    }

    BoxWithConstraints(
        modifier = Modifier.fillMaxSize().background(Color.Black),
        contentAlignment = Alignment.Center
    ) {
        val viewportAspect = if (maxHeight.value > 0f) {
            maxWidth.value / maxHeight.value
        } else {
            INTRO_VIDEO_ASPECT
        }
        val fittedVideoModifier = if (viewportAspect >= INTRO_VIDEO_ASPECT) {
            Modifier.fillMaxHeight().aspectRatio(INTRO_VIDEO_ASPECT)
        } else {
            Modifier.fillMaxWidth().aspectRatio(INTRO_VIDEO_ASPECT)
        }

        AndroidView(
            modifier = fittedVideoModifier,
            factory = { viewContext ->
                VideoView(viewContext).apply {
                    setZOrderOnTop(false)
                    val uri = Uri.parse(
                        "android.resource://${viewContext.packageName}/${R.raw.mingalarpar_intro_fhd_portrait}"
                    )
                    setOnPreparedListener { player ->
                        runCatching {
                            Log.i(
                                INTRO_LOG_TAG,
                                "prepared duration=${player.duration} video=${player.videoWidth}x${player.videoHeight}"
                            )
                            player.isLooping = false
                            player.setVolume(1f, 1f)
                            runCatching {
                                player.setVideoScalingMode(
                                    MediaPlayer.VIDEO_SCALING_MODE_SCALE_TO_FIT
                                )
                            }
                            if (!finished) start() else stopPlayback()
                        }.onFailure { err ->
                            Log.e(INTRO_LOG_TAG, "VideoView prepare/start failed", err)
                            fallbackOnce("prepare-failed")
                        }
                    }
                    setOnCompletionListener { finishOnce("completion") }
                    setOnErrorListener { _, what, extra ->
                        Log.e(INTRO_LOG_TAG, "VideoView error what=$what extra=$extra")
                        fallbackOnce("error-$what-$extra")
                        true
                    }
                    runCatching { setVideoURI(uri) }
                        .onFailure { err ->
                            Log.e(INTRO_LOG_TAG, "VideoView setVideoURI failed", err)
                            fallbackOnce("uri-failed")
                        }
                    videoView = this
                }
            }
        )
    }

    // Stop hardware video decoding immediately if backgrounded so Mali/MediaCodec
    // surfaces are never torn down mid-frame.
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> {
                    runCatching { videoView?.stopPlayback() }
                    finishOnce("lifecycle-${event.name.lowercase()}")
                }
                Lifecycle.Event.ON_DESTROY -> runCatching { videoView?.stopPlayback() }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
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
private fun ReducedMotionIntro(onComplete: () -> Unit) {
    LaunchedEffect(Unit) {
        delay(1_250L)
        onComplete()
    }

    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        Image(
            painter = painterResource(R.drawable.mingalarpar_intro_poster),
            contentDescription = null,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        listOf(
                            MPBrand.Navy.copy(alpha = .08f),
                            Color.Transparent,
                            MPBrand.Navy.copy(alpha = .62f)
                        )
                    )
                )
        )
        Text(
            text = "Safe Ride  •  Fair Fare  •  Together",
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 26.dp, start = 24.dp, end = 24.dp),
            color = MPBrand.White,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            letterSpacing = .5.sp
        )
    }
}

@Composable
private fun IntroConnectionBridge() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(MPBrand.Navy, MPBrand.Navy, MPBrand.Blue.copy(alpha = .82f))
                )
            )
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 28.dp)
    ) {
        Column(
            modifier = Modifier.align(Alignment.Center),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Image(
                painter = painterResource(R.drawable.mingalarpar_logo_master),
                contentDescription = "Mingalar Par Taxi Group",
                modifier = Modifier.size(224.dp),
                contentScale = ContentScale.Fit
            )
            Spacer(Modifier.height(20.dp))
            Text(
                text = "MINGALAR PAR",
                color = MPBrand.White,
                fontSize = 28.sp,
                fontWeight = FontWeight.Black,
                letterSpacing = 1.6.sp
            )
            Text(
                text = "Taxi Group",
                color = MPBrand.Gold,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(24.dp))
            LinearProgressIndicator(
                modifier = Modifier.width(132.dp).height(4.dp),
                color = MPBrand.Gold,
                trackColor = MPBrand.White.copy(alpha = .18f)
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = "ဆာဗာချိတ်ဆက်နေပါသည်…",
                color = MPBrand.White.copy(alpha = .78f),
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

