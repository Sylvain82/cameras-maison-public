package fr.maison.cameras

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date
import java.util.Locale

private enum class ClimateStep { Setup, Login, Units }

/** Écran « Climatisation » : configuration, connexion Daikin, puis commandes. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ClimateScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val client = remember { DaikinClient(context) }
    var step by remember {
        mutableStateOf(if (client.hasCredentials && client.isConnected) ClimateStep.Units else ClimateStep.Setup)
    }
    BackHandler { if (step == ClimateStep.Login) step = ClimateStep.Setup else onBack() }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                title = { Text("Climatisation") },
                navigationIcon = {
                    IconButton(onClick = { if (step == ClimateStep.Login) step = ClimateStep.Setup else onBack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Retour")
                    }
                },
            )
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when (step) {
                ClimateStep.Setup -> SetupPanel(
                    client,
                    onLogin = { step = ClimateStep.Login },
                    onConnected = { step = ClimateStep.Units },
                )
                ClimateStep.Login -> LoginPanel(
                    client,
                    onDone = { step = ClimateStep.Units },
                    onFail = { step = ClimateStep.Setup },
                )
                ClimateStep.Units -> UnitsPanel(client, onDisconnect = {
                    client.disconnect()
                    step = ClimateStep.Setup
                })
            }
        }
    }
}

// ---------- 1. Configuration ----------

@Composable
private fun SetupPanel(client: DaikinClient, onLogin: () -> Unit, onConnected: () -> Unit) {
    val context = LocalContext.current
    var id by remember { mutableStateOf(client.clientId) }
    var secret by remember { mutableStateOf(client.clientSecret) }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Connexion à Daikin Onecta", style = MaterialTheme.typography.titleMedium)
        Text(
            "1. Sur developer.cloud.daikineurope.com, connectez-vous avec le même compte que l'app Onecta " +
                "et créez une application.\n" +
                "2. Comme « Redirect URI », indiquez exactement l'adresse ci-dessous.\n" +
                "3. Recopiez ici le Client ID et le Client Secret fournis.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            shape = RoundedCornerShape(14.dp),
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Redirect URI", style = MaterialTheme.typography.labelMedium)
                Text(Daikin.REDIRECT_URI, style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("Redirect URI", Daikin.REDIRECT_URI))
                    Toast.makeText(context, "Adresse copiée", Toast.LENGTH_SHORT).show()
                }) { Text("Copier l'adresse") }
            }
        }
        OutlinedTextField(id, { id = it }, label = { Text("Client ID") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(
            secret, { secret = it },
            label = { Text("Client Secret") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            "4. Touchez « Se connecter à Daikin » : la page Daikin s'ouvre dans votre navigateur. " +
                "Connectez-vous avec votre compte Onecta.\n" +
                "5. À la fin, le navigateur affiche une page « Example Domain ». Copiez son adresse complète " +
                "(elle commence par https://example.com/…), revenez ici et collez-la ci-dessous.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Button(
            enabled = id.isNotBlank() && secret.isNotBlank(),
            onClick = {
                client.clientId = id
                client.clientSecret = secret
                context.startActivity(
                    android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(client.authorizeUrl()))
                )
            },
        ) { Text("Se connecter à Daikin") }
        var pasted by remember { mutableStateOf("") }
        var busy by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()
        OutlinedTextField(
            pasted, { pasted = it },
            label = { Text("Adresse finale (https://example.com/…)") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
            modifier = Modifier.fillMaxWidth(),
        )
        Button(
            enabled = !busy && pasted.trim().startsWith(Daikin.REDIRECT_URI),
            onClick = {
                busy = true
                scope.launch {
                    val error = withContext(Dispatchers.IO) {
                        runCatching { client.completeLogin(pasted.trim()) }.exceptionOrNull()
                    }
                    busy = false
                    if (error == null) {
                        Toast.makeText(context, "Connecté à Daikin", Toast.LENGTH_SHORT).show()
                        onConnected()
                    } else {
                        Toast.makeText(context, error.message, Toast.LENGTH_LONG).show()
                    }
                }
            },
        ) { Text("Valider l'adresse") }
    }
}

// ---------- 2. Page de connexion Daikin ----------

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun LoginPanel(client: DaikinClient, onDone: () -> Unit, onFail: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var working by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize()) {
        AndroidView(
            factory = { ctx ->
                WebView(ctx).apply webView@{
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.javaScriptCanOpenWindowsAutomatically = true
                    // Le module de connexion Daikin (Gigya) a besoin des cookies tiers,
                    // et certains refusent l'identifiant « WebView » du navigateur intégré.
                    android.webkit.CookieManager.getInstance().apply {
                        setAcceptCookie(true)
                        setAcceptThirdPartyCookies(this@webView, true)
                    }
                    settings.userAgentString = settings.userAgentString.replace("; wv", "")
                    webViewClient = object : WebViewClient() {
                        private fun intercept(url: String): Boolean {
                            if (!url.startsWith(Daikin.REDIRECT_URI)) return false
                            // Retour de Daikin : on lit le code ici, la page n'est jamais chargée.
                            working = true
                            scope.launch {
                                val error = withContext(Dispatchers.IO) {
                                    runCatching { client.completeLogin(url) }.exceptionOrNull()
                                }
                                if (error == null) {
                                    Toast.makeText(context, "Connecté à Daikin", Toast.LENGTH_SHORT).show()
                                    onDone()
                                } else {
                                    Toast.makeText(context, error.message, Toast.LENGTH_LONG).show()
                                    onFail()
                                }
                            }
                            return true
                        }

                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                            intercept(request.url.toString())

                        override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                            if (intercept(url)) view.stopLoading()
                        }
                    }
                    loadUrl(client.authorizeUrl())
                }
            },
            modifier = Modifier.fillMaxSize(),
        )
        if (working) {
            CircularProgressIndicator(Modifier.align(Alignment.Center))
        }
    }
}

// ---------- 3. Climatiseurs ----------

@Composable
private fun UnitsPanel(client: DaikinClient, onDisconnect: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var units by remember { mutableStateOf(client.cachedUnits()) }
    var loading by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var updatedAt by remember { mutableStateOf(client.cachedAt) }

    fun describe(e: Throwable): String = when (e) {
        is RateLimitException -> "Limite de 200 requêtes Daikin atteinte pour aujourd'hui. Réessayez plus tard."
        is NotConnectedException -> "Non connecté à Daikin"
        else -> e.message ?: "Erreur Daikin"
    }

    fun refresh(force: Boolean) {
        if (loading) return
        loading = true
        scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { client.units(force) } }
            loading = false
            r.onSuccess { units = it; updatedAt = client.cachedAt; message = null }
                .onFailure { message = describe(it) }
        }
    }

    /** Envoie une commande, et met l'affichage à jour sans relire l'état (économise le quota). */
    fun command(u: AcUnit, updated: AcUnit, call: (DaikinClient) -> Unit) {
        val before = units
        units = units.map { if (it.pointId == u.pointId && it.deviceId == u.deviceId) updated else it }
        scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { call(client) } }
            r.onFailure {
                units = before
                Toast.makeText(context, describe(it), Toast.LENGTH_LONG).show()
            }
        }
    }

    LaunchedEffect(Unit) { refresh(force = false) }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val time = if (updatedAt > 0)
                DateFormat.getTimeInstance(DateFormat.SHORT, Locale.FRANCE).format(Date(updatedAt)) else "—"
            Column(Modifier.weight(1f)) {
                Text("Mis à jour à $time", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                client.remainingToday?.let {
                    Text("Requêtes Daikin restantes aujourd'hui : $it", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (loading) {
                CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(24.dp))
            } else {
                IconButton(onClick = { refresh(force = true) }) {
                    Icon(Icons.Default.Refresh, contentDescription = "Actualiser")
                }
            }
        }
        message?.let { Text(it, color = ErrorRed, style = MaterialTheme.typography.bodyMedium) }
        if (units.isEmpty() && !loading && message == null) {
            Text("Aucun climatiseur trouvé sur ce compte Daikin.", style = MaterialTheme.typography.bodyMedium)
        }
        units.forEach { u ->
            AcCard(
                u,
                onPower = { on -> command(u, u.copy(on = on)) { it.setPower(u, on) } },
                onMode = { m -> command(u, u.copy(mode = m)) { it.setMode(u, m) } },
                onTemp = { t -> command(u, u.copy(setpoint = t)) { it.setTemperature(u, t) } },
                onFanMode = { m -> command(u, u.copy(fanMode = m)) { it.setFanMode(u, m) } },
                onFanSpeed = { n ->
                    command(u, u.copy(fanMode = "fixed", fanSpeed = n)) {
                        if (u.fanMode != "fixed") it.setFanMode(u, "fixed")
                        it.setFanSpeed(u, n)
                    }
                },
                onPowerful = { on -> command(u, u.copy(powerful = on)) { it.setPowerful(u, on) } },
                onEcono = { on -> command(u, u.copy(econo = on)) { it.setEcono(u, on) } },
            )
        }
        Text(
            "Daikin limite l'accès à 200 requêtes par jour : l'état n'est relu qu'à la demande " +
                "(au plus toutes les 2 minutes) et l'appareil peut mettre une minute à appliquer une commande.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedButton(onClick = onDisconnect) { Text("Se déconnecter de Daikin") }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun AcCard(
    u: AcUnit,
    onPower: (Boolean) -> Unit,
    onMode: (String) -> Unit,
    onTemp: (Double) -> Unit,
    onFanMode: (String) -> Unit,
    onFanSpeed: (Int) -> Unit,
    onPowerful: (Boolean) -> Unit,
    onEcono: (Boolean) -> Unit,
) {
    // La consigne est envoyée 1,5 s après le dernier appui sur − / + (une seule requête).
    var target by remember(u.deviceId, u.pointId, u.mode) { mutableStateOf(u.setpoint) }
    LaunchedEffect(target) {
        val t = target ?: return@LaunchedEffect
        if (t == u.setpoint) return@LaunchedEffect
        delay(1_500)
        onTemp(t)
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = Color.Transparent),
        shape = RoundedCornerShape(24.dp),
        modifier = Modifier.clip(RoundedCornerShape(24.dp)).background(if (!u.on) GradOff else when (u.mode) {
            "heating" -> GradHeat
            "cooling" -> GradCool
            "dry" -> GradDry
            "fanOnly" -> GradClimate
            else -> GradAuto
        }),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(if (u.on) LiveGreen else MaterialTheme.colorScheme.outline),
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(u.name, style = MaterialTheme.typography.titleMedium)
                    val temps = listOfNotNull(
                        u.roomTemp?.let { "Pièce ${fmt(it)}" },
                        u.outdoorTemp?.let { "Dehors ${fmt(it)}" },
                    ).joinToString(" · ")
                    if (temps.isNotEmpty()) {
                        Text(temps, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Switch(checked = u.on, onCheckedChange = onPower)
            }

            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(u.modes) { m ->
                    FilterChip(
                        selected = u.mode == m,
                        onClick = { if (u.mode != m) onMode(m) },
                        label = { Text(Daikin.MODE_LABELS[m] ?: m) },
                        shape = RoundedCornerShape(50),
                    )
                }
            }

            val t = target
            if (t != null) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FilledTonalIconButton(
                        onClick = { target = (t - u.step).coerceAtLeast(u.minTemp) },
                        enabled = t > u.minTemp,
                        shape = CircleShape,
                        modifier = Modifier.size(52.dp),
                    ) { Text("−", fontSize = 26.sp) }
                    Text(fmt(t), fontSize = 40.sp, fontWeight = FontWeight.Light)
                    FilledTonalIconButton(
                        onClick = { target = (t + u.step).coerceAtMost(u.maxTemp) },
                        enabled = t < u.maxTemp,
                        shape = CircleShape,
                        modifier = Modifier.size(52.dp),
                    ) { Icon(Icons.Default.Add, contentDescription = "Plus chaud") }
                }
            }

            // Ventilation
            if (u.fanModes.isNotEmpty()) {
                Text("Ventilation", style = MaterialTheme.typography.labelLarge)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(u.fanModes.filter { it != "fixed" }) { m ->
                        FilterChip(
                            selected = u.fanMode == m,
                            onClick = { if (u.fanMode != m) onFanMode(m) },
                            label = { Text(FAN_LABELS[m] ?: m) },
                            shape = RoundedCornerShape(50),
                        )
                    }
                    if ("fixed" in u.fanModes) {
                        items((u.fanMin..u.fanMax).toList()) { n ->
                            FilterChip(
                                selected = u.fanMode == "fixed" && u.fanSpeed == n,
                                onClick = { onFanSpeed(n) },
                                label = { Text("$n") },
                                shape = RoundedCornerShape(50),
                            )
                        }
                    }
                }
            }

            // Modes spéciaux
            if (u.powerful != null || u.econo != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    u.powerful?.let { p ->
                        FilterChip(selected = p, onClick = { onPowerful(!p) }, label = { Text("🚀 Puissant") }, shape = RoundedCornerShape(50))
                    }
                    u.econo?.let { e ->
                        FilterChip(selected = e, onClick = { onEcono(!e) }, label = { Text("🌿 Éco") }, shape = RoundedCornerShape(50))
                    }
                }
            }

            ScheduleSection(u)
        }
    }
}

private val FAN_LABELS = mapOf("auto" to "Auto", "quiet" to "Silencieux")

/** Programmation quotidienne : allumer / éteindre à heure fixe. */
@Composable
private fun ScheduleSection(u: AcUnit) {
    val context = LocalContext.current
    var sched by remember(u.deviceId, u.pointId) { mutableStateOf(ClimateSchedule.get(context, u)) }
    var open by remember { mutableStateOf(sched.onEnabled || sched.offEnabled) }
    fun save(s: AcSchedule) { sched = s; ClimateSchedule.set(context, u, s) }
    fun hhmm(m: Int) = "%02d:%02d".format(m / 60, m % 60)
    fun pick(current: Int, onPicked: (Int) -> Unit) {
        android.app.TimePickerDialog(context, { _, h, min -> onPicked(h * 60 + min) }, current / 60, current % 60, true).show()
    }

    TextButton(onClick = { open = !open }) {
        val summary = listOfNotNull(
            if (sched.onEnabled) "allumage ${hhmm(sched.onMinutes)}" else null,
            if (sched.offEnabled) "extinction ${hhmm(sched.offMinutes)}" else null,
        ).joinToString(", ").ifEmpty { "aucune" }
        Text("⏰ Programmation : $summary")
    }
    if (!open) return
    listOf(true, false).forEach { isOn ->
        val enabled = if (isOn) sched.onEnabled else sched.offEnabled
        val minutes = if (isOn) sched.onMinutes else sched.offMinutes
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (isOn) "Allumer chaque jour à" else "Éteindre chaque jour à", modifier = Modifier.weight(1f))
            OutlinedButton(onClick = {
                pick(minutes) { m -> save(if (isOn) sched.copy(onMinutes = m, onEnabled = true) else sched.copy(offMinutes = m, offEnabled = true)) }
            }) { Text(hhmm(minutes)) }
            Spacer(Modifier.width(8.dp))
            Switch(checked = enabled, onCheckedChange = { v ->
                save(if (isOn) sched.copy(onEnabled = v) else sched.copy(offEnabled = v))
            })
        }
    }
    Text(
        "Exécutée par ce téléphone (même app fermée) ; il doit être allumé et connecté à Internet à l'heure prévue.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

private fun fmt(t: Double): String =
    (if (t % 1.0 == 0.0) "%.0f °C" else "%.1f °C").format(Locale.FRANCE, t)
