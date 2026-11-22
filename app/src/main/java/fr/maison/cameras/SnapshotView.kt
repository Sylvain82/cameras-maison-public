package fr.maison.cameras

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Intervalles prudents : certains interphones gardent chaque photo en mémoire. */
private const val INTERVAL_FULL_MS = 1_000L
private const val INTERVAL_MOSAIC_MS = 5_000L
private const val ERROR_MIN_MS = 5_000L
private const val ERROR_MAX_MS = 60_000L

private class AuthException : IOException("401")

/**
 * Affiche une caméra en « mode photo » : une image demandée en HTTP, rafraîchie
 * régulièrement, uniquement quand l'app est à l'écran.
 */
@Composable
fun SnapshotView(
    camera: Camera,
    label: String,
    fullScreen: Boolean,
    modifier: Modifier = Modifier,
) {
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val visible = lifecycleState.isAtLeast(Lifecycle.State.STARTED)
    var bitmap by remember(camera) { mutableStateOf<Bitmap?>(null) }
    var error by remember(camera) { mutableStateOf<String?>(null) }

    LaunchedEffect(camera, fullScreen, visible) {
        if (!visible) return@LaunchedEffect
        var errorDelay = ERROR_MIN_MS
        while (true) {
            val wait = try {
                bitmap = withContext(Dispatchers.IO) { fetchSnapshot(camera) }
                error = null
                errorDelay = ERROR_MIN_MS
                if (fullScreen) INTERVAL_FULL_MS else INTERVAL_MOSAIC_MS
            } catch (e: AuthException) {
                error = "Mot de passe refusé — nouvel essai dans 1 min"
                ERROR_MAX_MS
            } catch (e: Exception) {
                error = "Connexion impossible — nouvel essai…"
                errorDelay.also { errorDelay = (errorDelay * 2).coerceAtMost(ERROR_MAX_MS) }
            }
            delay(wait)
        }
    }

    Box(modifier.background(Color.Black)) {
        bitmap?.let {
            Image(
                bitmap = it.asImageBitmap(),
                contentDescription = label,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        }
        TileBadge(
            label = label,
            state = when {
                error != null -> TileState.Error
                bitmap != null -> TileState.Live
                else -> TileState.Connecting
            },
            detail = "photo",
            modifier = Modifier.align(Alignment.BottomStart).padding(10.dp),
        )
        when {
            error != null -> TileMessage(error!!, Modifier.align(Alignment.Center))
            bitmap == null -> CircularProgressIndicator(
                color = Color.White.copy(alpha = 0.8f),
                strokeWidth = 2.dp,
                modifier = Modifier.align(Alignment.Center).size(32.dp),
            )
        }
    }
}

/**
 * Récupère une photo. L'adresse peut renvoyer directement un JPEG, ou (interphones
 * « hi3510 », ex. TMEZON) une page contenant `path="…jpg"` qu'il faut ensuite télécharger.
 */
private fun fetchSnapshot(camera: Camera): Bitmap {
    val auth = "Basic " + Base64.encodeToString(
        "${camera.user}:${camera.code}".toByteArray(), Base64.NO_WRAP,
    )

    fun get(url: String): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 5_000
        c.readTimeout = 5_000
        c.setRequestProperty("Authorization", auth)
        try {
            val code = c.responseCode
            if (code == 401) throw AuthException()
            if (code !in 200..299) throw IOException("HTTP $code")
            return c.inputStream.use { it.readBytes() }
        } finally {
            c.disconnect()
        }
    }

    fun isJpeg(b: ByteArray) = b.size > 2 && b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte()

    var data = get(camera.snapshotUrl())
    if (!isJpeg(data)) {
        val text = String(data, Charsets.ISO_8859_1)
        val path = Regex("(?:path=\"|src=\"[./]*)(/?tmpfs/[^\"]+\\.jpg)").find(text)?.groupValues?.get(1)
            ?: throw IOException("Réponse inattendue")
        data = get("http://${camera.host}:${camera.port}/${path.trimStart('/')}")
    }
    return BitmapFactory.decodeByteArray(data, 0, data.size) ?: throw IOException("Image illisible")
}
