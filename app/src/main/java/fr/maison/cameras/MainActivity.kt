package fr.maison.cameras

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.runtime.rememberCoroutineScope
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.content.res.Configuration
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp

private sealed interface Screen {
    data object Mosaic : Screen
    data class Full(val camera: Camera) : Screen
    data object Settings : Screen
    data object Climate : Screen
    data object Lights : Screen
    data object Tv : Screen
    data class Edit(val camera: Camera?) : Screen
}

class MainActivity : FragmentActivity() {
    private lateinit var ui: UiPrefs
    private var unlocked by mutableStateOf(false)
    private var prompting = false
    private var backgroundAt = 0L

    /** Délai en arrière-plan au-delà duquel l'app se reverrouille. */
    private val relockAfterMs = 60_000L

    private val authenticators = BiometricManager.Authenticators.BIOMETRIC_WEAK or
        BiometricManager.Authenticators.DEVICE_CREDENTIAL

    private fun canLock() = BiometricManager.from(this).canAuthenticate(authenticators) ==
        BiometricManager.BIOMETRIC_SUCCESS

    private fun lockActive() = ui.lockEnabled && canLock()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val store = CameraStore(this)
        ui = UiPrefs(this)
        setContent {
            CamerasTheme {
                Box(Modifier.fillMaxSize().background(AppBackground)) {
                    // L'app reste en place sous l'écran de verrouillage : un sélecteur de fichiers ouvert
                    // (sauvegarde) ne perd pas son résultat si l'app se reverrouille entre-temps.
                    App(store, ui, canLock = canLock())
                    if (lockActive() && !unlocked) {
                        Box(Modifier.fillMaxSize().background(AppBackground).pointerInput(Unit) {}) {
                            LockScreen(onUnlock = { authenticate() })
                        }
                    }
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        backgroundAt = android.os.SystemClock.elapsedRealtime()
    }

    override fun onStart() {
        super.onStart()
        if (backgroundAt > 0 && android.os.SystemClock.elapsedRealtime() - backgroundAt > relockAfterMs) {
            unlocked = false
        }
    }

    override fun onResume() {
        super.onResume()
        if (lockActive() && !unlocked) authenticate()
    }

    private fun authenticate() {
        if (prompting) return
        prompting = true
        val prompt = BiometricPrompt(
            this,
            ContextCompat.getMainExecutor(this),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    prompting = false
                    unlocked = true
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    prompting = false
                }
            },
        )
        prompt.authenticate(
            BiometricPrompt.PromptInfo.Builder()
                .setTitle("Caméras Maison")
                .setSubtitle("Déverrouillez pour accéder à vos caméras")
                .setAllowedAuthenticators(authenticators)
                .build(),
        )
    }
}

/** Écran affiché tant que l'application est verrouillée. */
@Composable
private fun LockScreen(onUnlock: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("🔒", fontSize = 56.sp)
        Text("Caméras Maison est verrouillée", style = MaterialTheme.typography.titleMedium)
        Button(onClick = onUnlock) { Text("Déverrouiller") }
    }
}

@Composable
private fun App(store: CameraStore, ui: UiPrefs, canLock: Boolean) {
    var cameras by remember { mutableStateOf(store.load()) }
    var screen by remember {
        mutableStateOf<Screen>(if (cameras.isEmpty()) Screen.Edit(null) else Screen.Mosaic)
    }
    fun update(list: List<Camera>) {
        cameras = list
        store.save(list)
    }

    when (val s = screen) {
        Screen.Mosaic -> MosaicScreen(
            cameras = cameras,
            columns = ui.columns,
            onToggle = { cam, on ->
                update(cameras.map { if (it.id == cam.id) it.copy(enabled = on) else it })
            },
            onOpen = { screen = Screen.Full(it) },
            onSettings = { screen = Screen.Settings },
            onAdd = { screen = Screen.Edit(null) },
            onClimate = { screen = Screen.Climate },
            onLights = { screen = Screen.Lights },
            onTv = { screen = Screen.Tv },
        )
        Screen.Climate -> ClimateScreen(onBack = { screen = Screen.Mosaic })
        Screen.Lights -> LightsScreen(onBack = { screen = Screen.Mosaic })
        Screen.Tv -> TvScreen(onBack = { screen = Screen.Mosaic })
        is Screen.Full -> {
            BackHandler { screen = Screen.Mosaic }
            FullScreen(s.camera, cameras.filter { it.enabled }, onBack = { screen = Screen.Mosaic })
        }
        Screen.Settings -> {
            BackHandler { screen = Screen.Mosaic }
            SettingsScreen(
                cameras = cameras,
                onBack = { screen = Screen.Mosaic },
                onEdit = { screen = Screen.Edit(it) },
                onDelete = { cam -> update(cameras.filterNot { it.id == cam.id }) },
                onToggle = { cam, on ->
                    update(cameras.map { if (it.id == cam.id) it.copy(enabled = on) else it })
                },
                onMove = { cam, delta ->
                    val i = cameras.indexOfFirst { it.id == cam.id }
                    val j = (i + delta).coerceIn(0, cameras.lastIndex)
                    if (i >= 0 && i != j) {
                        val list = cameras.toMutableList()
                        list.add(j, list.removeAt(i))
                        update(list)
                    }
                },
                ui = ui,
                canLock = canLock,
                store = store,
                onImported = { cameras = it },
            )
        }
        is Screen.Edit -> {
            val back = { screen = if (cameras.isEmpty()) Screen.Mosaic else Screen.Settings }
            BackHandler { back() }
            EditScreen(
                initial = s.camera,
                onCancel = back,
                onSave = { cam ->
                    val exists = cameras.any { it.id == cam.id }
                    update(if (exists) cameras.map { if (it.id == cam.id) cam else it } else cameras + cam)
                    screen = Screen.Mosaic
                },
            )
        }
    }
}

// ---------- Mosaïque ----------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MosaicScreen(
    cameras: List<Camera>,
    columns: Int,
    onToggle: (Camera, Boolean) -> Unit,
    onOpen: (Camera) -> Unit,
    onSettings: () -> Unit,
    onAdd: () -> Unit,
    onClimate: () -> Unit,
    onLights: () -> Unit,
    onTv: () -> Unit,
) {
    val shown = cameras.filter { it.enabled }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
                title = {
                    Column {
                        Text(
                            greeting(),
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            if (cameras.isEmpty()) "Ma maison"
                            else "Ma maison · ${shown.size} caméra" + (if (shown.size > 1) "s" else "") + " en direct",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                actions = {
                    IconButton(onClick = onSettings) {
                        Icon(Icons.Default.Settings, contentDescription = "Réglages")
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            val context = LocalContext.current
            val gate = cameras.firstOrNull { it.hasDoor }
            val gateOpener = rememberDoorOpener(gate)
            Row(
                Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ShortcutCard("💡", "Lumières", "Philips Hue", GradLights, onLights, Modifier.weight(1f))
                ShortcutCard("❄", "Clim", "Daikin", GradClimate, onClimate, Modifier.weight(1f))
                ShortcutCard("📺", "Télé", "LG", GradTv, onTv, Modifier.weight(1f))
                if (gate != null) {
                    ShortcutCard(
                        "🏠", "Portail",
                        if (gate.isTmezonGate) "Ouvrir" else "YouCare",
                        GradGate, gateOpener.request, Modifier.weight(1f),
                    )
                }
            }
            if (cameras.isNotEmpty()) {
                // Interrupteurs rapides : une puce par caméra, allumée = affichée.
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                ) {
                    items(cameras, key = { it.id }) { cam ->
                        FilterChip(
                            selected = cam.enabled,
                            onClick = { onToggle(cam, !cam.enabled) },
                            label = { Text(cam.name) },
                            leadingIcon = {
                                Box(
                                    Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (cam.enabled) LiveGreen
                                            else MaterialTheme.colorScheme.outline
                                        ),
                                )
                            },
                            shape = RoundedCornerShape(50),
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                selectedLabelColor = Color.White,
                            ),
                        )
                    }
                }
            }

            if (shown.isEmpty()) {
                EmptyState(
                    title = if (cameras.isEmpty()) "Aucune caméra" else "Toutes les caméras sont éteintes",
                    text = if (cameras.isEmpty()) "Ajoutez votre première caméra pour la voir ici."
                    else "Touchez une caméra ci-dessus pour l'afficher.",
                    action = if (cameras.isEmpty()) "Ajouter une caméra" else null,
                    onAction = onAdd,
                )
                return@Column
            }

            val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
            if (!landscape) {
                // Portrait : 1 ou 2 caméras par ligne (réglage), au format de l'image (16:9), avec défilement.
                Column(
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    shown.chunked(columns).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            row.forEach { cam ->
                                CameraTile(
                                    camera = cam,
                                    fullScreen = false,
                                    label = cam.name,
                                    modifier = Modifier
                                        .weight(1f)
                                        .aspectRatio(16f / 9f)
                                        .clip(RoundedCornerShape(if (columns == 1) 20.dp else 14.dp))
                                        .clickable { onOpen(cam) },
                                )
                            }
                            repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
                return@Column
            }
            val columns = when {
                shown.size == 1 -> 1
                landscape -> 2
                shown.size == 2 -> 1
                else -> 2
            }
            Column(
                Modifier.fillMaxSize().padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                shown.chunked(columns).forEach { row ->
                    Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        row.forEach { cam ->
                            CameraTile(
                                camera = cam,
                                fullScreen = false,
                                label = cam.name,
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxSize()
                                    .clip(RoundedCornerShape(20.dp))
                                    .clickable { onOpen(cam) },
                            )
                        }
                        // Case vide pour garder une grille régulière (ex. 3 caméras).
                        repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
}

/** Salutation selon l'heure. */
private fun greeting(): String {
    val h = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
    return if (h in 5..17) "Bonjour 👋" else "Bonsoir 🌙"
}

/** Grande tuile colorée de l'accueil (Lumières, Clim, Portail). */
@Composable
private fun ShortcutCard(
    emoji: String,
    label: String,
    sub: String,
    brush: Brush,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .clip(RoundedCornerShape(22.dp))
            .background(brush)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(emoji, fontSize = 26.sp)
        Spacer(Modifier.height(4.dp))
        Text(label, color = Color.White, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleSmall)
        Text(sub, color = Color.White.copy(alpha = 0.8f), style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun EmptyState(title: String, text: String, action: String?, onAction: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .size(72.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Default.PlayArrow,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(36.dp),
            )
        }
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (action != null) {
            Button(onClick = onAction) {
                Icon(Icons.Default.Add, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(action)
            }
        }
    }
}

/** Affiche une caméra selon son type : vidéo RTSP ou photos rafraîchies. */
@Composable
private fun CameraTile(camera: Camera, fullScreen: Boolean, label: String, modifier: Modifier = Modifier) {
    Box(modifier) {
        when (camera.kind) {
            CameraKind.RTSP, CameraKind.HIIPCAM -> CameraView(
                camera = camera,
                sub = !fullScreen,
                label = label,
                muted = !fullScreen,
                modifier = Modifier.fillMaxSize(),
            )
            CameraKind.SNAPSHOT -> SnapshotView(
                camera = camera,
                label = label,
                fullScreen = fullScreen,
                modifier = Modifier.fillMaxSize(),
            )
        }
        // Interphone : bouton d'ouverture directement sur la vignette.
        if (!fullScreen && camera.hasDoor) {
            DoorButton(camera, compact = true, modifier = Modifier.align(Alignment.TopEnd).padding(8.dp))
        }
    }
}

// ---------- Plein écran ----------

@Composable
private fun FullScreen(camera: Camera, cameras: List<Camera>, onBack: () -> Unit) {
    // On fait défiler les caméras affichées ; la caméra ouverte est la page de départ.
    val list = if (cameras.any { it.id == camera.id }) cameras else listOf(camera)
    val start = list.indexOfFirst { it.id == camera.id }.coerceAtLeast(0)
    val pager = rememberPagerState(initialPage = start) { list.size }
    var zoomed by remember { mutableStateOf(false) }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        HorizontalPager(
            state = pager,
            userScrollEnabled = !zoomed, // une fois zoomé, le doigt déplace l'image au lieu de changer de caméra
            key = { list[it].id },
            modifier = Modifier.fillMaxSize(),
        ) { page ->
            val cam = list[page]
            ZoomBox(
                onZoomChange = { if (page == pager.currentPage) zoomed = it },
                modifier = Modifier.fillMaxSize().safeDrawingPadding(),
            ) {
                CameraTile(camera = cam, fullScreen = true, label = cam.name, modifier = Modifier.fillMaxSize())
            }
        }
        IconButton(
            onClick = onBack,
            modifier = Modifier.align(Alignment.TopEnd).safeDrawingPadding().padding(8.dp),
        ) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Retour", tint = Color.White)
        }
        val current = list[pager.currentPage.coerceIn(0, list.lastIndex)]
        Column(
            Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(bottom = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (current.hasDoor) {
                DoorButton(current, compact = false, modifier = Modifier.height(56.dp))
            }
            if (list.size > 1) {
                // Points de pagination
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    list.indices.forEach { i ->
                        Box(
                            Modifier
                                .size(if (i == pager.currentPage) 9.dp else 7.dp)
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = if (i == pager.currentPage) 0.95f else 0.4f)),
                        )
                    }
                }
            }
        }
    }
}

/**
 * Zoom à deux doigts (jusqu'à x5), déplacement de l'image zoomée, double appui pour revenir.
 * À un seul doigt et sans zoom, les gestes sont laissés au défilement entre caméras.
 */
@Composable
private fun ZoomBox(onZoomChange: (Boolean) -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    Box(
        modifier
            .clipToBounds()
            .pointerInput(Unit) {
                detectTapGestures(onDoubleTap = {
                    scale = 1f; offset = Offset.Zero; onZoomChange(false)
                })
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        val fingers = event.changes.count { it.pressed }
                        if (fingers >= 2 || scale > 1f) {
                            val newScale = (scale * event.calculateZoom()).coerceIn(1f, 5f)
                            val maxX = size.width * (newScale - 1f) / 2f
                            val maxY = size.height * (newScale - 1f) / 2f
                            val moved = offset + event.calculatePan()
                            offset = if (newScale <= 1f) Offset.Zero
                            else Offset(moved.x.coerceIn(-maxX, maxX), moved.y.coerceIn(-maxY, maxY))
                            scale = newScale
                            onZoomChange(scale > 1.01f)
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                }
            },
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer(scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y),
        ) { content() }
    }
}

// ---------- Réglages ----------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsScreen(
    cameras: List<Camera>,
    onBack: () -> Unit,
    onEdit: (Camera?) -> Unit,
    onDelete: (Camera) -> Unit,
    onToggle: (Camera, Boolean) -> Unit,
    onMove: (Camera, Int) -> Unit,
    ui: UiPrefs,
    canLock: Boolean,
    store: CameraStore,
    onImported: (List<Camera>) -> Unit,
) {
    var toDelete by remember { mutableStateOf<Camera?>(null) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Réglages") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Retour")
                    }
                },
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { onEdit(null) }) {
                Icon(Icons.Default.Add, contentDescription = "Ajouter une caméra")
            }
        },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding)) {
            item { SectionTitle("Caméras") }
            items(cameras, key = { it.id }) { cam ->
                ListItem(
                    headlineContent = { Text(cam.name) },
                    supportingContent = {
                        Text("${cam.host}:${cam.port}" + if (cam.enabled) "" else " · désactivée")
                    },
                    trailingContent = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column {
                                IconButton(
                                    onClick = { onMove(cam, -1) },
                                    enabled = cameras.firstOrNull()?.id != cam.id,
                                    modifier = Modifier.size(32.dp),
                                ) { Icon(Icons.Default.KeyboardArrowUp, contentDescription = "Monter") }
                                IconButton(
                                    onClick = { onMove(cam, 1) },
                                    enabled = cameras.lastOrNull()?.id != cam.id,
                                    modifier = Modifier.size(32.dp),
                                ) { Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Descendre") }
                            }
                            Switch(
                                checked = cam.enabled,
                                onCheckedChange = { onToggle(cam, it) },
                            )
                            IconButton(onClick = { toDelete = cam }) {
                                Icon(Icons.Default.Delete, contentDescription = "Supprimer")
                            }
                        }
                    },
                    modifier = Modifier.clickable { onEdit(cam) },
                )
            }
            item { PreferencesSection(ui, canLock) }
            item { BackupSection(cameras, ui, store, onImported) }
            item { Spacer(Modifier.height(96.dp)) }
        }
    }
    toDelete?.let { cam ->
        AlertDialog(
            onDismissRequest = { toDelete = null },
            title = { Text("Supprimer « ${cam.name} » ?") },
            confirmButton = {
                TextButton(onClick = { onDelete(cam); toDelete = null }) { Text("Supprimer") }
            },
            dismissButton = { TextButton(onClick = { toDelete = null }) { Text("Annuler") } },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EditScreen(
    initial: Camera?,
    onCancel: () -> Unit,
    onSave: (Camera) -> Unit,
) {
    var name by remember { mutableStateOf(initial?.name ?: "") }
    var host by remember { mutableStateOf(initial?.host ?: "") }
    var code by remember { mutableStateOf(initial?.code ?: "") }
    var port by remember { mutableStateOf((initial?.port ?: 554).toString()) }
    var user by remember { mutableStateOf(initial?.user ?: "admin") }
    var mainPath by remember { mutableStateOf(initial?.mainPath ?: Camera.DEFAULT_MAIN_PATH) }
    var subPath by remember { mutableStateOf(initial?.subPath ?: Camera.DEFAULT_SUB_PATH) }
    var kind by remember { mutableStateOf(initial?.kind ?: CameraKind.RTSP) }
    var doorPath by remember { mutableStateOf(initial?.doorPath ?: "") }
    var doorApp by remember { mutableStateOf(initial?.doorApp ?: "") }
    var advanced by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf<Camera?>(null) }

    fun switchKind(k: CameraKind) {
        if (k == kind) return
        // Remplace les valeurs par défaut de l'autre type, sans toucher à une saisie personnalisée.
        val defaultsMain = setOf(Camera.DEFAULT_MAIN_PATH, Camera.DEFAULT_SNAPSHOT_PATH, Camera.HIIPCAM_MAIN_PATH)
        val defaultsSub = setOf(Camera.DEFAULT_SUB_PATH, Camera.HIIPCAM_SUB_PATH)
        when (k) {
            CameraKind.RTSP -> {
                if (port == "80") port = "554"
                if (mainPath in defaultsMain) mainPath = Camera.DEFAULT_MAIN_PATH
                if (subPath in defaultsSub) subPath = Camera.DEFAULT_SUB_PATH
            }
            CameraKind.SNAPSHOT -> {
                if (port == "554") port = "80"
                if (mainPath in defaultsMain) mainPath = Camera.DEFAULT_SNAPSHOT_PATH
            }
            CameraKind.HIIPCAM -> {
                if (port == "554") port = "80"
                // Les interphones HiIpcam n'ont que ces deux flux : on remplace tout autre chemin.
                if (!mainPath.startsWith("/livestream/")) mainPath = Camera.HIIPCAM_MAIN_PATH
                if (!subPath.startsWith("/livestream/")) subPath = Camera.HIIPCAM_SUB_PATH
            }
        }
        kind = k
        testing = null
    }

    fun build(): Camera? {
        val p = port.trim().toIntOrNull() ?: return null
        if (host.isBlank() || code.isBlank()) return null
        return Camera(
            id = initial?.id ?: java.util.UUID.randomUUID().toString(),
            name = name.trim().ifBlank { "Caméra" },
            host = host.trim(),
            port = p,
            user = user.trim().ifBlank { "admin" },
            code = code.trim(),
            mainPath = mainPath.trim().ifBlank { Camera.DEFAULT_MAIN_PATH },
            subPath = subPath.trim().ifBlank { Camera.DEFAULT_SUB_PATH },
            kind = kind,
            enabled = initial?.enabled ?: true,
            doorPath = if (kind != CameraKind.RTSP) doorPath.trim() else "",
            doorApp = if (kind != CameraKind.RTSP) doorApp.trim() else "",
        )
    }
    val valid = build() != null

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (initial == null) "Nouvelle caméra" else "Modifier") },
                navigationIcon = {
                    IconButton(onClick = onCancel) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Annuler")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedTextField(name, { name = it }, label = { Text("Nom (ex. Jardin)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.horizontalScroll(rememberScrollState()),
            ) {
                FilterChip(
                    selected = kind == CameraKind.RTSP,
                    onClick = { switchKind(CameraKind.RTSP) },
                    label = { Text("Vidéo (RTSP)") },
                )
                FilterChip(
                    selected = kind == CameraKind.HIIPCAM,
                    onClick = { switchKind(CameraKind.HIIPCAM) },
                    label = { Text("Vidéo interphone") },
                )
                FilterChip(
                    selected = kind == CameraKind.SNAPSHOT,
                    onClick = { switchKind(CameraKind.SNAPSHOT) },
                    label = { Text("Photos") },
                )
            }
            if (kind == CameraKind.HIIPCAM) {
                Text(
                    "Interphones TMEZON / HiIpcam : vidéo en direct par leur port web, traduite par l'application. Sans son.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (kind == CameraKind.SNAPSHOT) {
                Text(
                    "Pour les appareils sans vidéo RTSP : une photo par seconde en plein écran, " +
                        "une toutes les 5 s dans la mosaïque. Pas de son.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            OutlinedTextField(
                host, { host = it },
                label = { Text("Adresse IP (ex. 192.168.1.20)") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                code, { code = it },
                label = { Text(if (kind == CameraKind.RTSP) "Code de vérification / mot de passe" else "Mot de passe") },
                supportingText = {
                    Text(
                        if (kind == CameraKind.RTSP) "EZVIZ : 6 lettres majuscules, sur l'étiquette de la caméra"
                        else "Le mot de passe de l'appareil (utilisateur dans les options avancées)"
                    )
                },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth(),
            )
            TextButton(onClick = { advanced = !advanced }) {
                Text(if (advanced) "Masquer les options avancées" else "Options avancées")
            }
            if (advanced) {
                OutlinedTextField(port, { port = it }, label = { Text(if (kind == CameraKind.RTSP) "Port RTSP" else "Port HTTP") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
                OutlinedTextField(user, { user = it }, label = { Text("Utilisateur") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                if (kind != CameraKind.SNAPSHOT) {
                    OutlinedTextField(mainPath, { mainPath = it }, label = { Text("Chemin flux principal") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(subPath, { subPath = it }, label = { Text("Chemin flux secondaire (mosaïque)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                } else {
                    OutlinedTextField(mainPath, { mainPath = it }, label = { Text("Adresse de la photo") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
                if (kind != CameraKind.RTSP) {
                    OutlinedTextField(
                        doorPath, { doorPath = it },
                        label = { Text("Commande d'ouverture de porte") },
                        supportingText = { Text("Vide = pas de bouton. Portail TMEZON (protocole YouCare) : ${TmezonGate.PROTOCOL}") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        doorApp, { doorApp = it },
                        label = { Text("Application à ouvrir pour le portail") },
                        supportingText = { Text("Prioritaire sur la commande ci-dessus. YouCare Home : ${Camera.YOUCARE_APP}") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(enabled = valid, onClick = { testing = build() }) { Text("Tester") }
                Button(enabled = valid, onClick = { build()?.let(onSave) }) { Text("Enregistrer") }
            }

            testing?.let { cam ->
                Text("Aperçu :", style = MaterialTheme.typography.labelLarge)
                CameraTile(
                    camera = cam,
                    fullScreen = false,
                    label = cam.name,
                    modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f),
                )
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}


@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 4.dp),
    )
}

@Composable
private fun PreferencesSection(ui: UiPrefs, canLock: Boolean) {
    SectionTitle("Affichage et sécurité")
    ListItem(
        headlineContent = { Text("Colonnes dans la mosaïque") },
        supportingContent = { Text("En mode portrait") },
        trailingContent = {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(1, 2).forEach { n ->
                    FilterChip(
                        selected = ui.columns == n,
                        onClick = { ui.updateColumns(n) },
                        label = { Text("$n") },
                    )
                }
            }
        },
    )
    ListItem(
        headlineContent = { Text("Verrouillage par empreinte") },
        supportingContent = {
            Text(
                if (canLock) "Empreinte ou code du téléphone à l'ouverture, et après 1 min en arrière-plan"
                else "Aucune empreinte ni code configuré sur ce téléphone"
            )
        },
        trailingContent = {
            Switch(checked = ui.lockEnabled && canLock, enabled = canLock, onCheckedChange = { ui.updateLock(it) })
        },
    )
}

@Composable
private fun BackupSection(
    cameras: List<Camera>,
    ui: UiPrefs,
    store: CameraStore,
    onImported: (List<Camera>) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var askPassword by remember { mutableStateOf<String?>(null) } // "export" ou "import"
    var pendingImport by remember { mutableStateOf<ByteArray?>(null) }
    var exportPassword by remember { mutableStateOf("") }

    val createLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val pwd = exportPassword
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = Backup.export(context, cameras, ui, pwd)
                    context.contentResolver.openOutputStream(uri)!!.use { it.write(bytes) }
                }
            }
            Toast.makeText(
                context,
                if (r.isSuccess) "Sauvegarde enregistrée" else "Échec : ${r.exceptionOrNull()?.message}",
                Toast.LENGTH_LONG,
            ).show()
        }
    }
    val openLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        pendingImport = runCatching { context.contentResolver.openInputStream(uri)!!.use { it.readBytes() } }.getOrNull()
        if (pendingImport != null) askPassword = "import"
    }

    SectionTitle("Sauvegarde")
    ListItem(
        headlineContent = { Text("Exporter la configuration") },
        supportingContent = { Text("Caméras, accès Hue et Daikin, dans un fichier protégé par un mot de passe") },
        modifier = Modifier.clickable { askPassword = "export" },
    )
    ListItem(
        headlineContent = { Text("Importer une sauvegarde") },
        supportingContent = { Text("Remplace la configuration actuelle") },
        modifier = Modifier.clickable { openLauncher.launch(arrayOf("*/*")) },
    )

    askPassword?.let { mode ->
        var pwd by remember(mode) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { askPassword = null; pendingImport = null },
            title = { Text(if (mode == "export") "Mot de passe de la sauvegarde" else "Mot de passe de la sauvegarde") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        if (mode == "export") "Choisissez un mot de passe (8 caractères minimum). Il sera demandé pour restaurer : notez-le bien."
                        else "Entrez le mot de passe choisi lors de l'export.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedTextField(
                        pwd, { pwd = it },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        label = { Text("Mot de passe") },
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = if (mode == "export") pwd.length >= 8 else pwd.isNotEmpty(),
                    onClick = {
                        askPassword = null
                        if (mode == "export") {
                            exportPassword = pwd
                            createLauncher.launch("cameras-maison.sauvegarde")
                        } else {
                            val data = pendingImport ?: return@TextButton
                            pendingImport = null
                            scope.launch {
                                val r = withContext(Dispatchers.IO) {
                                    runCatching { Backup.import(context, data, pwd, store, ui) }
                                }
                                r.onSuccess {
                                    onImported(it)
                                    Toast.makeText(context, "Configuration restaurée", Toast.LENGTH_LONG).show()
                                }.onFailure {
                                    Toast.makeText(context, it.message ?: "Échec de la restauration", Toast.LENGTH_LONG).show()
                                }
                            }
                        }
                    },
                ) { Text(if (mode == "export") "Exporter" else "Restaurer") }
            },
            dismissButton = { TextButton(onClick = { askPassword = null; pendingImport = null }) { Text("Annuler") } },
        )
    }
}
