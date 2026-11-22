package fr.maison.cameras

import android.util.Base64
import android.widget.Toast
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

private val DoorOrange = Color(0xFFFF9F43)

/** Le portail s'ouvre par le protocole YouCare (TMEZON), directement depuis l'app. */
val Camera.isTmezonGate: Boolean get() = doorPath == TmezonGate.PROTOCOL

/** Ouverture déléguée à une autre application (raccourci). */
private val Camera.opensApp: Boolean get() = !isTmezonGate && doorApp.isNotBlank()

/** État d'une action d'ouverture : appeler [request] montre la confirmation, puis ouvre. */
class DoorOpener internal constructor(val request: () -> Unit, val busy: Boolean)

/**
 * Prépare l'ouverture de la porte ou du portail de [camera] : confirmation obligatoire
 * (pas d'ouverture par appui involontaire), puis commande et message de résultat.
 * Pour un raccourci vers une application, l'appli est simplement lancée.
 */
@Composable
fun rememberDoorOpener(camera: Camera?): DoorOpener {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var confirm by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }

    if (confirm && camera != null) {
        val gate = camera.isTmezonGate
        AlertDialog(
            onDismissRequest = { confirm = false },
            icon = { Icon(if (gate) Icons.Default.Home else Icons.Default.Lock, contentDescription = null) },
            title = { Text(if (gate) "Ouvrir le portail ?" else "Ouvrir la porte ?") },
            text = {
                Text(
                    if (gate) "Le portail va s'ouvrir. Vérifiez que le passage est dégagé."
                    else "La gâche de « ${camera.name} » va s'ouvrir quelques secondes."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirm = false
                        busy = true
                        scope.launch {
                            val message = withContext(Dispatchers.IO) { openDoor(camera, context) }
                            busy = false
                            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = DoorOrange, contentColor = Color.Black),
                ) { Text("Ouvrir") }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Annuler") } },
        )
    }

    return DoorOpener(
        request = {
            when {
                camera == null || busy -> Unit
                camera.opensApp -> {
                    val intent = context.packageManager.getLaunchIntentForPackage(camera.doorApp)
                    if (intent != null) context.startActivity(intent)
                    else Toast.makeText(context, "Application ${camera.doorApp} introuvable", Toast.LENGTH_LONG).show()
                }
                else -> confirm = true
            }
        },
        busy = busy,
    )
}

/**
 * Bouton d'ouverture (porte ou portail) d'un interphone.
 * [compact] : petite icône ronde (sur une vignette) ; sinon bouton large (plein écran).
 */
@Composable
fun DoorButton(camera: Camera, compact: Boolean, modifier: Modifier = Modifier) {
    val opener = rememberDoorOpener(camera)
    val gate = camera.isTmezonGate || camera.opensApp
    val icon = if (gate) Icons.Default.Home else Icons.Default.Lock
    val label = when {
        camera.isTmezonGate -> "Ouvrir le portail"
        camera.opensApp -> "Portail · YouCare Home"
        else -> "Ouvrir la porte"
    }
    if (compact) {
        FilledIconButton(
            onClick = opener.request,
            enabled = !opener.busy,
            shape = CircleShape,
            colors = IconButtonDefaults.filledIconButtonColors(containerColor = DoorOrange, contentColor = Color.Black),
            modifier = modifier,
        ) { Icon(icon, contentDescription = label) }
    } else {
        Button(
            onClick = opener.request,
            enabled = !opener.busy,
            colors = ButtonDefaults.buttonColors(containerColor = DoorOrange, contentColor = Color.Black),
            modifier = modifier,
        ) {
            if (opener.busy) {
                CircularProgressIndicator(strokeWidth = 2.dp, color = Color.Black, modifier = Modifier.size(18.dp))
            } else {
                Icon(icon, contentDescription = null)
            }
            Spacer(Modifier.width(10.dp))
            Text(label)
        }
    }
}

/** Envoie la commande d'ouverture et renvoie un message lisible. */
private fun openDoor(camera: Camera, context: android.content.Context): String {
    if (camera.isTmezonGate) {
        return try {
            TmezonGate.open(camera.host, camera.code)
            // Prévient sur la télé si elle est associée et allumée (sans bloquer en cas d'échec).
            runCatching {
                val tv = LgTvClient(context)
                if (tv.isPaired) tv.oneShot { it.toast("🏠 Ouverture du portail") }
            }
            "Portail : ouverture confirmée par l'interphone"
        } catch (e: Exception) {
            e.message ?: "Échec de l'ouverture du portail"
        }
    }
    return try {
        val c = URL(camera.doorUrl() + "?&-time=" + System.currentTimeMillis())
            .openConnection() as HttpURLConnection
        c.connectTimeout = 5_000
        c.readTimeout = 5_000
        val auth = Base64.encodeToString("${camera.user}:${camera.code}".toByteArray(), Base64.NO_WRAP)
        c.setRequestProperty("Authorization", "Basic $auth")
        try {
            when (val code = c.responseCode) {
                in 200..299 -> "Commande d'ouverture envoyée"
                401 -> "Mot de passe refusé par l'interphone"
                404 -> "Commande introuvable sur l'interphone"
                else -> "L'interphone a répondu une erreur ($code)"
            }
        } finally {
            c.disconnect()
        }
    } catch (e: Exception) {
        "Interphone injoignable"
    }
}
