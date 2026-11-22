package fr.maison.cameras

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
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket

/** Applications mises en avant (si présentes sur la télé). */
private val FAVORITE_APPS = listOf(
    "netflix", "youtube.leanback.v4", "amazon", "com.ligueun.app", "dazn",
    "spotify-beehive", "com.canalplus.mycanal", "molotov",
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TvScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val tv = remember { LgTvClient(context) }
    var paired by remember { mutableStateOf(tv.isPaired) }
    BackHandler(onBack = onBack)

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                title = { Text("Télé") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Retour") }
                },
            )
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            if (paired) RemotePanel(tv, onForget = { tv.forget(); paired = false })
            else PairTvPanel(tv, onPaired = { paired = true })
        }
    }
}

// ---------- Association ----------

@Composable
private fun PairTvPanel(tv: LgTvClient, onPaired: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var host by remember { mutableStateOf(tv.host) }
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Associer la télé LG", style = MaterialTheme.typography.titleMedium)
        Text(
            "La télé doit être allumée. Après « Associer », acceptez la demande qui s'affiche à l'écran de la télé " +
                "avec la télécommande (une seule fois).",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
            host, { host = it }, label = { Text("Adresse de la télé") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth(),
        )
        OutlinedButton(enabled = !busy, onClick = {
            busy = true; status = "Recherche des télés LG sur le réseau…"
            scope.launch {
                val found = withContext(Dispatchers.IO) { findTvs() }
                busy = false
                if (found.isEmpty()) status = "Aucune télé LG trouvée (est-elle allumée ?)"
                else { host = found.first(); status = "Télé trouvée : ${found.joinToString()}" }
            }
        }) { Text("Rechercher la télé") }
        Button(enabled = !busy && host.isNotBlank(), onClick = {
            tv.host = host
            busy = true; status = "Acceptez la demande sur la télé…"
            scope.launch {
                val r = withContext(Dispatchers.IO) { runCatching { tv.connect(allowPrompt = true).use { it.toast("Caméras Maison est connectée 👋") } } }
                busy = false
                r.onSuccess {
                    Toast.makeText(context, "Télé associée", Toast.LENGTH_SHORT).show()
                    onPaired()
                }.onFailure { status = it.message }
            }
        }) {
            if (busy) CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp)) else Text("Associer")
        }
        status?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
    }
}

/** Cherche les télés webOS (port 3001 ouvert) sur le réseau du téléphone. */
private suspend fun findTvs(): List<String> = withContext(Dispatchers.IO) {
    val prefix = NetworkInterface.getNetworkInterfaces().toList()
        .flatMap { it.inetAddresses.toList() }
        .filterIsInstance<Inet4Address>()
        .map { it.hostAddress ?: "" }
        .firstOrNull { it.startsWith("192.168.") || it.startsWith("10.") }
        ?.substringBeforeLast('.') ?: return@withContext emptyList()
    (1..254).chunked(64).flatMap { chunk ->
        chunk.map { i ->
            async {
                val ip = "$prefix.$i"
                runCatching { Socket().use { it.connect(InetSocketAddress(ip, 3001), 400) }; ip }.getOrNull()
            }
        }.awaitAll().filterNotNull()
    }
}

// ---------- Télécommande ----------

@Composable
private fun RemotePanel(tv: LgTvClient, onForget: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lock = remember { Mutex() }
    var session by remember { mutableStateOf<LgTvClient.Session?>(null) }
    var state by remember { mutableStateOf<TvState?>(null) }
    var loading by remember { mutableStateOf(true) }
    var offline by remember { mutableStateOf(false) }
    var tick by remember { mutableStateOf(0) }
    var showAllApps by remember { mutableStateOf(false) }

    DisposableEffect(Unit) { onDispose { session?.close() } }

    LaunchedEffect(tick) {
        loading = true
        val r = withContext(Dispatchers.IO) {
            lock.withLock {
                runCatching {
                    val s = session ?: tv.connect().also { session = it }
                    s.state()
                }
            }
        }
        loading = false
        r.onSuccess { state = it; offline = false }.onFailure {
            session?.close(); session = null; state = null; offline = true
        }
    }

    /** Envoie une commande puis relit l'état. */
    fun send(refresh: Boolean = true, block: (LgTvClient.Session) -> Unit) {
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                lock.withLock {
                    runCatching {
                        val s = session ?: tv.connect().also { session = it }
                        block(s)
                    }
                }
            }
            r.onFailure {
                session?.close(); session = null
                Toast.makeText(context, it.message ?: "Télé injoignable", Toast.LENGTH_SHORT).show()
            }
            if (refresh) { delay(400); tick++ }
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                when {
                    loading && state == null -> "Connexion à la télé…"
                    offline -> "Télé éteinte ou injoignable"
                    else -> "Allumée" + (state?.foregroundApp?.let { app ->
                        " · " + (state?.apps?.firstOrNull { it.id == app }?.title
                            ?: state?.inputs?.firstOrNull { app.endsWith(it.id.lowercase().replace("_", "")) }?.label ?: app)
                    } ?: "")
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            if (loading) CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(22.dp))
            else IconButton(onClick = { tick++ }) { Icon(Icons.Default.Refresh, contentDescription = "Actualiser") }
        }

        // Marche / arrêt
        Card(
            colors = CardDefaults.cardColors(containerColor = Color.Transparent),
            shape = RoundedCornerShape(24.dp),
            modifier = Modifier.clip(RoundedCornerShape(24.dp)).background(if (offline) GradOff else GradTv),
        ) {
            Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Button(
                    onClick = {
                        if (offline) {
                            scope.launch {
                                val r = withContext(Dispatchers.IO) { runCatching { tv.wake() } }
                                r.onSuccess {
                                    Toast.makeText(context, "Allumage demandé…", Toast.LENGTH_SHORT).show()
                                    delay(6_000); tick++
                                }.onFailure { Toast.makeText(context, it.message, Toast.LENGTH_LONG).show() }
                            }
                        } else {
                            send { it.turnOff() }
                            offline = true
                        }
                    },
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black),
                    modifier = Modifier.size(84.dp),
                ) { Text("⏻", fontSize = 32.sp) }
                Text(if (offline) "Allumer" else "Éteindre", color = Color.White, fontWeight = FontWeight.SemiBold)

                if (!offline) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        FilledTonalIconButton(onClick = { send { it.volumeDown() } }, shape = CircleShape, modifier = Modifier.size(52.dp)) {
                            Text("−", fontSize = 26.sp)
                        }
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(state?.volume?.toString() ?: "—", fontSize = 30.sp, color = Color.White, fontWeight = FontWeight.Light)
                            Text("volume", style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.8f))
                        }
                        FilledTonalIconButton(onClick = { send { it.volumeUp() } }, shape = CircleShape, modifier = Modifier.size(52.dp)) {
                            Icon(Icons.Default.Add, contentDescription = "Plus fort")
                        }
                    }
                    val muted = state?.muted == true
                    FilterChip(
                        selected = muted,
                        onClick = { send { it.setMute(!muted) } },
                        label = { Text(if (muted) "🔇 Son coupé" else "🔈 Couper le son") },
                        shape = RoundedCornerShape(50),
                    )
                }
            }
        }

        val st = state
        if (!offline && st != null) {
            if (st.inputs.isNotEmpty()) {
                Text("Sources", style = MaterialTheme.typography.titleSmall)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(st.inputs, key = { it.id }) { inp ->
                        FilterChip(
                            selected = st.foregroundApp?.contains(inp.id.lowercase().replace("_", "")) == true,
                            onClick = { send { it.switchInput(inp.id) } },
                            label = { Text(inp.label) },
                            shape = RoundedCornerShape(50),
                        )
                    }
                }
            }
            if (st.apps.isNotEmpty()) {
                Text("Applications", style = MaterialTheme.typography.titleSmall)
                val favorites = FAVORITE_APPS.mapNotNull { f -> st.apps.firstOrNull { it.id == f } }
                val list = if (showAllApps || favorites.isEmpty()) st.apps else favorites
                list.chunked(3).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { app ->
                            OutlinedButton(
                                onClick = { send { it.launch(app.id) } },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(14.dp),
                            ) { Text(app.title, maxLines = 1) }
                        }
                        repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
                if (favorites.isNotEmpty()) {
                    TextButton(onClick = { showAllApps = !showAllApps }) {
                        Text(if (showAllApps) "Afficher moins" else "Toutes les applications (${st.apps.size})")
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = onForget) { Text("Dissocier la télé") }
        Spacer(Modifier.height(16.dp))
    }
}
