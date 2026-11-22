package fr.maison.cameras

import androidx.compose.material3.AssistChip
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.net.URL
import kotlin.math.roundToInt

private val LampYellow = Color(0xFFFFD166)

/** Écran « Lumières » : appairage du pont Philips Hue, puis pièces et lampes. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LightsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val hue = remember { HueClient(context) }
    var paired by remember { mutableStateOf(hue.isPaired || hue.hasRemote) }
    BackHandler(onBack = onBack)

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                title = { Text("Lumières") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Retour")
                    }
                },
            )
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            if (paired) {
                RoomsPanel(hue, onUnpaired = { paired = false })
            } else {
                PairPanel(hue, onPaired = { paired = true })
            }
        }
    }
}

// ---------- Appairage ----------

@Composable
private fun PairPanel(hue: HueClient, onPaired: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var ip by remember { mutableStateOf(hue.bridgeIp) }
    var busy by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf<String?>(null) }

    // Recherche automatique du pont (service officiel Philips), si l'adresse n'est pas connue.
    LaunchedEffect(Unit) {
        if (ip.isBlank()) {
            ip = withContext(Dispatchers.IO) {
                runCatching {
                    val arr = JSONArray(URL("https://discovery.meethue.com").readText())
                    arr.getJSONObject(0).getString("internalipaddress")
                }.getOrDefault("")
            }
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Associer le pont Philips Hue", style = MaterialTheme.typography.titleMedium)
        Text(
            "1. Appuyez sur le gros bouton rond au centre du pont Hue.\n" +
                "2. Dans les 30 secondes, touchez « Associer ».",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
            ip, { ip = it },
            label = { Text("Adresse du pont") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth(),
        )
        Button(
            enabled = !busy && ip.isNotBlank(),
            onClick = {
                hue.bridgeIp = ip
                busy = true
                scope.launch {
                    val r = withContext(Dispatchers.IO) { runCatching { hue.pair() } }
                    busy = false
                    r.onSuccess {
                        Toast.makeText(context, "Pont Hue associé", Toast.LENGTH_SHORT).show()
                        onPaired()
                    }.onFailure {
                        info = if (it is LinkButtonException)
                            "Le bouton du pont n'a pas été pressé. Appuyez dessus puis réessayez dans les 30 s."
                        else it.message
                    }
                }
            },
        ) {
            if (busy) CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
            else Text("Associer")
        }
        info?.let { Text(it, color = ErrorRed, style = MaterialTheme.typography.bodyMedium) }
    }
}

// ---------- Pièces et lampes ----------

@Composable
private fun RoomsPanel(hue: HueClient, onUnpaired: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var rooms by remember { mutableStateOf<List<HueRoom>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var tick by remember { mutableStateOf(0) }
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val visible = lifecycleState.isAtLeast(Lifecycle.State.STARTED)

    suspend fun reload() {
        val r = withContext(Dispatchers.IO) { runCatching { hue.rooms() } }
        loading = false
        r.onSuccess { rooms = it; error = null }
            .onFailure {
                error = it.message
                if (!hue.isPaired && !hue.hasRemote) onUnpaired()
            }
    }

    // Rafraîchit toutes les 5 s tant que l'écran est visible (réseau local, sans quota).
    LaunchedEffect(visible, tick) {
        if (!visible) return@LaunchedEffect
        while (true) {
            reload()
            // Cloud Philips : on interroge moins souvent pour ne pas dépasser ses limites.
            delay(if (hue.lastViaCloud) 30_000 else 5_000)
        }
    }

    fun send(block: (HueClient) -> Unit) {
        scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { block(hue) } }
            r.onFailure { Toast.makeText(context, it.message, Toast.LENGTH_LONG).show() }
            reload()
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    "${rooms.sumOf { r -> r.lights.count { it.on } }} lampe(s) allumée(s)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (rooms.isNotEmpty()) {
                    Text(
                        if (hue.lastViaCloud) "☁ Via le cloud Philips (à distance)" else "🏠 Via le pont, à la maison",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (hue.lastViaCloud) LampYellow else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            IconButton(onClick = { tick++ }) { Icon(Icons.Default.Refresh, contentDescription = "Actualiser") }
        }
        error?.let { Text(it, color = ErrorRed, style = MaterialTheme.typography.bodyMedium) }
        if (loading) CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally))

        rooms.forEach { room ->
            RoomCard(
                room,
                onRoomPower = { on -> rooms = rooms.map { if (it.id == room.id) it.copy(anyOn = on) else it }; send { it.setRoom(room, on = on) } },
                onRoomBrightness = { b -> send { it.setRoom(room, brightness = b) } },
                onLightPower = { l, on -> send { it.setLight(l, on = on) } },
                onLightBrightness = { l, b -> send { it.setLight(l, brightness = b) } },
                onRoomColor = { p -> send { it.setRoomColor(room, p) } },
                onLightColor = { l, p -> send { it.setLightColor(l, p) } },
                onScene = { sc -> send { it.recallScene(room, sc) } },
            )
        }
        RemoteCard(hue)
        if (hue.isPaired) {
            OutlinedButton(onClick = { hue.forget(); if (!hue.hasRemote) onUnpaired() }) { Text("Dissocier le pont Hue") }
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun RoomCard(
    room: HueRoom,
    onRoomPower: (Boolean) -> Unit,
    onRoomBrightness: (Int) -> Unit,
    onLightPower: (HueLight, Boolean) -> Unit,
    onLightBrightness: (HueLight, Int) -> Unit,
    onRoomColor: (ColorPreset) -> Unit,
    onLightColor: (HueLight, ColorPreset) -> Unit,
    onScene: (HueScene) -> Unit,
) {
    var bri by remember(room.id, room.brightness) { mutableStateOf(room.brightness.toFloat()) }
    Card(
        colors = CardDefaults.cardColors(containerColor = Color.Transparent),
        shape = RoundedCornerShape(24.dp),
        modifier = Modifier.clip(RoundedCornerShape(24.dp)).background(if (room.anyOn) GradLights else GradOff),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(12.dp).clip(CircleShape)
                        .background(if (room.anyOn) LampYellow else MaterialTheme.colorScheme.outline),
                )
                Spacer(Modifier.width(10.dp))
                Text(room.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Switch(checked = room.anyOn, onCheckedChange = onRoomPower)
            }
            if (room.id != "0") {
                Slider(
                    value = bri,
                    onValueChange = { bri = it },
                    onValueChangeFinished = { onRoomBrightness(bri.roundToInt()) },
                    valueRange = 1f..254f,
                )
            }
            if (room.scenes.isNotEmpty()) {
                // Scènes créées dans l'app Philips Hue
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(room.scenes, key = { it.id }) { sc ->
                        AssistChip(onClick = { onScene(sc) }, label = { Text("✨ " + sc.name) })
                    }
                }
            }
            if (room.lights.any { it.color || it.whites }) {
                Swatches(room.lights.any { it.color }, room.lights.any { it.whites }) { onRoomColor(it) }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            room.lights.forEach { l -> LightRow(l, onLightPower, onLightBrightness, onLightColor) }
        }
    }
}

@Composable
private fun LightRow(
    l: HueLight,
    onPower: (HueLight, Boolean) -> Unit,
    onBrightness: (HueLight, Int) -> Unit,
    onColor: (HueLight, ColorPreset) -> Unit,
) {
    var bri by remember(l.id, l.brightness) { mutableStateOf((l.brightness ?: 254).toFloat()) }
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                l.name + if (!l.reachable) " · injoignable" else "",
                style = MaterialTheme.typography.bodyMedium,
                color = if (l.reachable) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            Text(
                if (l.on && l.brightness != null) "${(l.brightness * 100 / 254)} %" else "",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(8.dp))
            Switch(checked = l.on, enabled = l.reachable, onCheckedChange = { onPower(l, it) })
        }
        if (l.on && l.brightness != null) {
            Slider(
                value = bri,
                onValueChange = { bri = it },
                onValueChangeFinished = { onBrightness(l, bri.roundToInt()) },
                valueRange = 1f..254f,
            )
        }
        if (l.on && (l.color || l.whites)) {
            Swatches(l.color, l.whites, small = true) { onColor(l, it) }
        }
    }
}


// ---------- Accès à distance (cloud Philips) ----------

@Composable
private fun RemoteCard(hue: HueClient) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var enabled by remember { mutableStateOf(hue.hasRemote) }
    var open by remember { mutableStateOf(false) }
    var clientId by remember { mutableStateOf(hue.clientId) }
    var secret by remember { mutableStateOf(hue.clientSecret) }
    var appId by remember { mutableStateOf(hue.appId) }
    var pasted by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        shape = RoundedCornerShape(20.dp),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Accès à distance", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Text(
                    if (enabled) "✅ activé" else "désactivé",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (enabled) {
                Text(
                    "Hors de chez vous, les lumières passent par le cloud Philips (actualisation toutes les 30 s).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedButton(onClick = { hue.forgetRemote(); enabled = false }) { Text("Désactiver l'accès à distance") }
                return@Column
            }
            if (!open) {
                OutlinedButton(onClick = { open = true }) { Text("Configurer l'accès à distance") }
                return@Column
            }
            Text(
                "1. Sur developers.meethue.com, connectez-vous et créez une application « Remote Hue API ».\n" +
                    "2. Comme « Callback URL », indiquez : ${HueClient.REDIRECT_URI}\n" +
                    "3. Recopiez ici le Client ID, le Client Secret et l'App ID fournis.\n" +
                    "4. Touchez « Se connecter à Philips » et connectez-vous avec votre compte Hue.\n" +
                    "5. À la fin, copiez l'adresse complète de la page « Example Domain » et collez-la ci-dessous.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(onClick = {
                val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("Callback URL", HueClient.REDIRECT_URI))
                Toast.makeText(context, "Adresse copiée", Toast.LENGTH_SHORT).show()
            }) { Text("Copier la Callback URL") }
            OutlinedTextField(clientId, { clientId = it }, label = { Text("Client ID") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(
                secret, { secret = it }, label = { Text("Client Secret") }, singleLine = true,
                visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(appId, { appId = it }, label = { Text("App ID") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Button(
                enabled = clientId.isNotBlank() && secret.isNotBlank() && appId.isNotBlank(),
                onClick = {
                    hue.clientId = clientId; hue.clientSecret = secret; hue.appId = appId
                    context.startActivity(
                        android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(hue.remoteAuthorizeUrl()))
                    )
                },
            ) { Text("Se connecter à Philips") }
            OutlinedTextField(
                pasted, { pasted = it },
                label = { Text("Adresse finale (https://example.com/…)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Button(
                enabled = !busy && pasted.trim().startsWith(HueClient.REDIRECT_URI),
                onClick = {
                    busy = true
                    scope.launch {
                        val err = withContext(Dispatchers.IO) {
                            runCatching { hue.completeRemoteLogin(pasted) }.exceptionOrNull()
                        }
                        busy = false
                        if (err == null) {
                            enabled = true
                            Toast.makeText(context, "Accès à distance activé", Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(context, err.message, Toast.LENGTH_LONG).show()
                        }
                    }
                },
            ) {
                if (busy) CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                else Text("Valider l'adresse")
            }
        }
    }
}


/** Pastilles de couleur : blancs (si la lampe sait les faire) puis couleurs. */
@Composable
private fun Swatches(color: Boolean, whites: Boolean, small: Boolean = false, onPick: (ColorPreset) -> Unit) {
    val presets = COLOR_PRESETS.filter { if (it.ct != null) whites else color }
    val d = if (small) 26.dp else 32.dp
    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(vertical = 4.dp)) {
        items(presets, key = { it.label }) { p ->
            Box(
                Modifier
                    .size(d)
                    .clip(CircleShape)
                    .background(Color(p.argb))
                    .border(1.5.dp, Color.White.copy(alpha = 0.7f), CircleShape)
                    .clickable { onPick(p) },
            )
        }
    }
}
