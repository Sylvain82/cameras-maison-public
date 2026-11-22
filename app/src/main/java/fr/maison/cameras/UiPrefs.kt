package fr.maison.cameras

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Préférences d'affichage et de sécurité (rien de secret ici). */
class UiPrefs(context: Context) {
    private val p = context.getSharedPreferences("ui", Context.MODE_PRIVATE)

    /** Verrouillage de l'application par empreinte / code du téléphone. */
    var lockEnabled by mutableStateOf(p.getBoolean("lock", true))
        private set

    /** Nombre de colonnes de la mosaïque en portrait (1 ou 2). */
    var columns by mutableStateOf(p.getInt("columns", 1))
        private set

    fun updateLock(v: Boolean) { lockEnabled = v; p.edit().putBoolean("lock", v).apply() }
    fun updateColumns(v: Int) { columns = v.coerceIn(1, 2); p.edit().putInt("columns", columns).apply() }

    /** Pour la sauvegarde. */
    fun toMap(): Map<String, Any> = mapOf("lock" to lockEnabled, "columns" to columns)
    fun restore(lock: Boolean, cols: Int) { updateLock(lock); updateColumns(cols) }
}
