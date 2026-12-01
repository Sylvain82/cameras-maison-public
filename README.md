# Caméras Maison

> Projet personnel d'apprentissage (réseau, Android, protocoles). Il a été écrit pour une installation
> précise (caméras EZVIZ et Wansview, interphone TMEZON, Philips Hue, Daikin Onecta, télé LG webOS) :
> adaptez les adresses et réglages à la vôtre. Aucun mot de passe n'est stocké dans le code.

Application Android pour regarder en direct, en mosaïque, les caméras EZVIZ C8C de la maison.
Elle se connecte directement aux caméras en RTSP sur le Wi-Fi local, sans passer par le cloud EZVIZ.

## Fonctions

- Mosaïque en direct de toutes les caméras (flux léger, son coupé).
- Appui sur une caméra : plein écran en haute qualité, avec le son.
- Reconnexion automatique en cas de coupure.
- Les flux s'arrêtent quand l'app passe en arrière-plan, pour économiser la batterie et le Wi-Fi.
- Les réglages restent sur le téléphone.

## 1. Préparer les caméras

1. **Code de vérification** : 6 lettres majuscules, imprimées sur l'étiquette de chaque caméra (et sur la boîte).
   Il sert de mot de passe RTSP, avec l'utilisateur `admin`.
2. **Adresse IP** : dans l'interface de la box SFR (http://192.168.1.1), section réseau / équipements connectés,
   repérez chaque caméra et **réservez-lui une IP fixe** (bail DHCP statique). Sinon l'adresse peut changer et l'app perd la caméra.
3. **RTSP** : il est actif par défaut sur la plupart des EZVIZ. Si l'app n'arrive pas à se connecter, vérifiez dans l'app EZVIZ,
   dans les réglages de la caméra, s'il existe une option du type « Service local », « RTSP » ou « Visionnage LAN », et activez-la.
   Le nom de cette option change selon la version du firmware.

## 2. Installer l'app sur le téléphone

1. Installez [Android Studio](https://developer.android.com/studio) et suivez l'assistant du premier lancement : il télécharge le SDK Android.
2. *File → Open* et choisissez ce dossier `CamerasMaison`. Attendez la fin de la synchronisation Gradle.
3. Sur le téléphone : *Paramètres → À propos → Numéro de build*, touchez-le 7 fois, puis activez *Options pour les développeurs → Débogage USB*.
4. Branchez le téléphone en USB, acceptez l'autorisation, puis cliquez sur ▶ *Run*.

## 3. Ajouter les caméras

Au premier lancement, l'app demande : nom, adresse IP et code de vérification. Le bouton **Tester** affiche un aperçu avant d'enregistrer.
Les caméras s'ajoutent ou se modifient ensuite via l'icône ⚙.

Si l'aperçu reste noir, ouvrez *Options avancées* et essayez d'autres chemins de flux connus pour les EZVIZ :

Par défaut, l'app utilise `/h264/ch1/main/av_stream` (plein écran) et `/h264/ch1/sub/av_stream` (mosaïque).
D'autres modèles EZVIZ utilisent par exemple `/ch1/main` ou `/H.264`.

Note : sans code, ces caméras répondent « 404 » au lieu de « 401 », ce qui bloque le lecteur d'Android.
L'app passe donc par un petit relais interne (`RtspAuthProxy`) qui corrige cette réponse.

Pour tester une adresse depuis un PC : VLC → *Média → Ouvrir un flux réseau* →
`rtsp://admin:CODE@192.168.1.20:554/h264/ch1/main/av_stream`

## 4. Accès à distance (plus tard)

L'app fonctionne pour l'instant sur le Wi-Fi de la maison. Pour l'utiliser à l'extérieur, sans ouvrir de port sur la box :
branchez un Raspberry Pi sur la box, installez-y [Tailscale](https://tailscale.com) en mode *subnet router* (qui annonce `192.168.1.0/24`),
et installez Tailscale sur le téléphone. Les mêmes adresses IP marcheront alors à distance, **sans rien changer dans l'app**.

Il vaut mieux éviter la redirection de ports sur la box : les caméras seraient visibles depuis Internet, protégées seulement par leur code à 6 lettres.

## Technique

Kotlin + Jetpack Compose, lecture RTSP avec AndroidX Media3 (ExoPlayer), transport RTP sur TCP, petits tampons pour limiter la latence.
Android 8.0 minimum.

## Mode photo (interphones sans RTSP)

Certains appareils, comme l'interphone TMEZON (« IPDoor », logiciel hi3510), n'offrent pas de flux RTSP.
Dans la fiche de la caméra, choisissez **Photos (interphone)** : l'app demande une photo en HTTP
(par défaut `/cgi-bin/hi3510/snap.cgi`, port 80, utilisateur `admin`), une par seconde en plein écran
et une toutes les 5 s dans la mosaïque, sans son.

Attention : l'interphone TMEZON garde chaque photo dans sa mémoire vive. Si son fonctionnement devient
lent après beaucoup d'utilisation, coupez son alimentation quelques secondes pour la vider.

## Interphone : ouverture de porte

Le bouton orange (cadenas) envoie `/cgi-bin/hi3510/doorUnlock.cgi` à l'interphone TMEZON, après confirmation.
Il est dans la barre du haut, sur la vignette de l'interphone et en bas du plein écran.
Réglage : fiche de l'interphone → Options avancées → « Commande d'ouverture de porte » (vide = pas de bouton).

## Climatisation Daikin (Onecta)

Bouton « ❄ Clim » sur l'écran principal. Les climatiseurs Daikin récents ne se pilotent pas en local :
l'app passe par l'API cloud officielle Onecta.

1. Créer une application sur https://developer.cloud.daikineurope.com (même compte que l'app Onecta),
   avec comme Redirect URI : `https://example.com/cameras-maison/daikin`.
2. Saisir Client ID et Client Secret dans l'écran Clim, toucher « Se connecter à Daikin » (navigateur),
   puis coller l'adresse finale (page « Example Domain ») et valider.

Limite Daikin : 200 requêtes par jour. L'état n'est relu qu'à la demande (au plus toutes les 2 minutes),
chaque commande coûte une requête, et la consigne n'est envoyée qu'1,5 s après le dernier appui sur − / +.

## Interphone en vidéo (type « Vidéo interphone »)

Les interphones TMEZON (puces HiSilicon, « HiIpcam ») n'ont pas de RTSP mais cachent un flux vidéo sur leur
port web : `/livestream/11` (principal) et `/livestream/12` (léger), demandés avec un format de requête propre
à HiSilicon. Chaque paquet contient une image H.264 entière, horodatée en millisecondes.
L'application les traduit à la volée en RTSP standard (`HiIpcamBridge`) : vraie vidéo, sans son,
et plus aucune photo stockée dans la mémoire de l'interphone.

## Fabrication automatique (GitHub Actions)

À chaque envoi sur la branche `main`, GitHub compile l'application (`.github/workflows/android.yml`)
et publie l'APK dans **Releases** (« Caméras Maison – version N »). Depuis le téléphone, connecté à GitHub :
ouvrir la dernière Release, télécharger l'APK et l'ouvrir pour mettre à jour (les réglages sont conservés).
La clé de signature est stockée dans le secret `DEBUG_KEYSTORE_B64` du dépôt : c'est la même que sur le PC,
sinon le téléphone refuserait la mise à jour.

## Portail TMEZON

Le bouton **Portail** ouvre l'application **YouCare Home** (raccourci). Une ouverture directe depuis
Caméras Maison a été mise au point, mais elle repose sur un comportement de l'interphone qui pose un
problème de sécurité : elle a été **retirée de cette version publique** et signalée au fabricant
(divulgation responsable). Le détail sera publié une fois le problème corrigé.

## Télé LG (webOS)

Tuile « 📺 Télé » : association (demande à accepter une fois sur la télé), marche/arrêt, volume, sources,
applications. Protocole SSAP de webOS sur WebSocket chiffré (port 3001), comme l'appli LG ThinQ ; la clé
d'association est gardée chiffrée. Rallumage par Wake-on-LAN (option « Allumer via le Wi-Fi » sur la télé).
À l'ouverture du portail, la télé affiche « 🏠 Ouverture du portail ». Code : `LgTvClient.kt`, `TvScreen.kt`.

## Frigate (Raspberry Pi)

Pour que Frigate reçoive la vraie vidéo de l'interphone (et non des photos floues), voir [`frigate/`](frigate/README.md) :
un relais `hiipcam.py` pour go2rtc et la configuration conseillée.
