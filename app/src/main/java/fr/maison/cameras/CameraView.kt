package fr.maison.cameras

import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView

private enum class Status { Connecting, Live, Error, AuthError }

// Reconnexion progressive : 5 s, 10 s, 20 s, 40 s, puis 1 min. Les caméras EZVIZ
// bloquent les connexions après trop d'échecs : il ne faut pas insister.
private const val RETRY_MIN_MS = 5_000L
private const val RETRY_MAX_MS = 60_000L

/**
 * Affiche le flux RTSP en direct. Le lecteur est arrêté quand l'app passe en
 * arrière-plan, relancé au retour, et se reconnecte tout seul en cas de coupure.
 */
@OptIn(UnstableApi::class)
@Composable
fun CameraView(
    camera: Camera,
    sub: Boolean,
    label: String,
    modifier: Modifier = Modifier,
    muted: Boolean = true,
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var status by remember(camera, sub) { mutableStateOf(Status.Connecting) }
    var player by remember(camera, sub) { mutableStateOf<ExoPlayer?>(null) }

    DisposableEffect(camera, sub, lifecycle) {
        val handler = Handler(Looper.getMainLooper())
        var current: ExoPlayer? = null
        var proxy: java.io.Closeable? = null

        var retryDelay = RETRY_MIN_MS

        fun scheduleRetry(exo: ExoPlayer, delay: Long = retryDelay) {
            handler.removeCallbacksAndMessages(null)
            retryDelay = (retryDelay * 2).coerceAtMost(RETRY_MAX_MS)
            handler.postDelayed({
                // Ne relance que si ce lecteur est toujours celui affiché (pas libéré).
                if (current === exo) {
                    exo.prepare()
                    exo.play()
                }
            }, delay)
        }

        fun start() {
            if (current != null) return
            // Interphone HiIpcam : traducteur vidéo local qui se présente comme une caméra RTSP.
            val bridge = if (camera.kind == CameraKind.HIIPCAM) HiIpcamBridge(
                camera.host, camera.port, if (sub) camera.subPath else camera.mainPath, camera.user, camera.code,
            ) else null
            val relay = if (bridge == null) RtspAuthProxy(camera.host, camera.port, camera.user, camera.code) else null
            proxy = bridge ?: relay
            // L'URL garde la vraie adresse de la caméra (elle sert au calcul de
            // l'authentification Digest) ; seule la connexion passe par le relais.
            val url = bridge?.url ?: camera.url(sub)
            // Petits tampons : on privilégie le direct plutôt que la fluidité.
            val loadControl = DefaultLoadControl.Builder()
                .setBufferDurationsMs(500, 2_000, 250, 250)
                .build()
            val exo = ExoPlayer.Builder(context).setLoadControl(loadControl).build()
            exo.volume = if (muted) 0f else 1f
            if (muted) {
                // Mosaïque sans son : on ne demande même pas la piste audio (plus léger, et
                // évite de bloquer sur un son mal décrit par la caméra, ex. EZVIZ).
                exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_AUDIO, true)
                    .build()
            }
            val factory = RtspMediaSource.Factory()
                .setForceUseRtpTcp(true) // plus fiable en Wi-Fi que l'UDP
                .setTimeoutMs(8_000)
            relay?.let { factory.setSocketFactory(it.socketFactory) }
            exo.setMediaSource(factory.createMediaSource(MediaItem.fromUri(url)))
            exo.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(state: Int) {
                    status = when (state) {
                        Player.STATE_READY -> Status.Live.also { retryDelay = RETRY_MIN_MS }
                        Player.STATE_ENDED -> Status.Error
                        else -> if (status == Status.Live) Status.Connecting else status
                    }
                    if (state == Player.STATE_ENDED) scheduleRetry(exo)
                }

                override fun onPlayerError(error: PlaybackException) {
                    // Code refusé (401) : on attend 1 min pour ne pas faire bloquer la caméra.
                    val auth = generateSequence<Throwable>(error) { it.cause }
                        .any { it.message?.contains("401") == true }
                    status = if (auth) Status.AuthError else Status.Error
                    scheduleRetry(exo, if (auth) RETRY_MAX_MS else retryDelay)
                }
            })
            exo.playWhenReady = true
            exo.prepare()
            current = exo
            player = exo
        }

        fun stop() {
            handler.removeCallbacksAndMessages(null)
            current?.release()
            current = null
            proxy?.close()
            proxy = null
            player = null
        }

        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> start()
                Lifecycle.Event.ON_STOP -> stop()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            stop()
        }
    }

    Box(modifier.background(Color.Black)) {
        AndroidView(
            factory = { ctx ->
                // TextureView (fichier player_texture.xml) : zoom et coins arrondis possibles.
                android.view.LayoutInflater.from(ctx).inflate(R.layout.player_texture, null) as PlayerView
            },
            update = { it.player = player },
            modifier = Modifier.fillMaxSize(),
        )
        TileBadge(
            label = label,
            state = when (status) {
                Status.Live -> TileState.Live
                Status.Connecting -> TileState.Connecting
                else -> TileState.Error
            },
            detail = if (status == Status.Live) "direct" else null,
            modifier = Modifier.align(Alignment.BottomStart).padding(10.dp),
        )
        when (status) {
            Status.Connecting -> CircularProgressIndicator(
                color = Color.White.copy(alpha = 0.8f),
                strokeWidth = 2.dp,
                modifier = Modifier.align(Alignment.Center).size(32.dp),
            )
            Status.Error, Status.AuthError -> TileMessage(
                text = if (status == Status.AuthError) "Mot de passe refusé · nouvel essai dans 1 min"
                else "Connexion impossible · nouvel essai…",
                modifier = Modifier.align(Alignment.Center),
            )
            Status.Live -> Unit
        }
    }
}

