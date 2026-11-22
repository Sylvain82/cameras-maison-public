package fr.maison.cameras

import java.io.IOException

/**
 * Ouverture du portail des interphones TMEZON / YouCare.
 *
 * Version publique : l'implémentation a été retirée volontairement. Elle s'appuie sur un
 * comportement de l'interphone qui pose un problème de sécurité ; il a été signalé au fabricant
 * (divulgation responsable) et le détail ne sera publié qu'une fois corrigé.
 * Le bouton « Portail » peut toujours ouvrir l'application YouCare Home (raccourci).
 */
object TmezonGate {
    const val PROTOCOL = "tmezon-udt"

    class GateException(message: String) : IOException(message)

    @Suppress("UNUSED_PARAMETER")
    fun open(host: String, password: String) {
        throw GateException("Ouverture directe non incluse dans la version publique")
    }
}
