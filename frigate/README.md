# Interphone TMEZON dans Frigate (Raspberry Pi)

L'interphone n'a pas de RTSP. Sans relais, Frigate doit se contenter des photos `snap.cgi` ou du flux léger,
d'où des captures floues. `hiipcam.py` lit le **flux principal** (`/livestream/11`) dans le format maison
de l'interphone et le transmet tel quel à go2rtc (intégré à Frigate), sans réencodage.
C'est la même logique que `HiIpcamBridge.kt` dans l'application.

## 1. Copier le script sur le Raspberry

Placez `hiipcam.py` dans le dossier de configuration de Frigate, celui qui est monté sur `/config`
dans le conteneur (souvent `~/frigate/config/`). Python 3 est déjà présent dans l'image Frigate.

Test rapide, depuis le Pi (remplacez l'adresse et le mot de passe) :

```sh
docker exec frigate python3 /config/hiipcam.py 192.168.1.30 MOT_DE_PASSE | head -c 200000 > /tmp/test.h264
docker exec frigate ffprobe -hide_banner /tmp/test.h264   # affiche la résolution réelle du flux
```

## 2. Mot de passe hors de la config

Dans `docker-compose.yml`, section `environment` du service Frigate :

```yaml
      FRIGATE_INTERPHONE_PASSWORD: "le_mot_de_passe"
```

## 3. Configuration Frigate (`config.yml`)

```yaml
go2rtc:
  streams:
    interphone:
      - "exec:python3 /config/hiipcam.py 192.168.1.30 {FRIGATE_INTERPHONE_PASSWORD}#killsignal=15"
    interphone_sub:
      - "exec:python3 /config/hiipcam.py 192.168.1.30 {FRIGATE_INTERPHONE_PASSWORD} --path /livestream/12#killsignal=15"

cameras:
  interphone:
    ffmpeg:
      inputs:
        - path: rtsp://127.0.0.1:8554/interphone
          input_args: preset-rtsp-restream
          roles: [detect, record]
    detect:
      width: 1280    # mettre la résolution donnée par ffprobe
      height: 720
      fps: 5
    snapshots:
      enabled: true
      quality: 95    # 70 par défaut
      bounding_box: false
```

Pourquoi ça améliore les captures : Frigate prend ses photos dans le flux marqué `detect`. Il faut donc que
ce flux soit le principal, et que `detect.width/height` corresponde à sa vraie résolution (sinon Frigate
réduit l'image avant de la capturer).

Sur un Pi 3 ou un Pi 4 déjà chargé, si le processeur sature : gardez `detect` sur `interphone_sub` et
`record` sur `interphone`. Les enregistrements seront nets, les photos un peu moins.

## Si go2rtc n'affiche rien

Certaines versions de go2rtc ne reconnaissent pas le H.264 brut. Il suffit alors de passer par ffmpeg :

```yaml
    interphone:
      - "exec:sh -c 'python3 /config/hiipcam.py 192.168.1.30 {FRIGATE_INTERPHONE_PASSWORD} | ffmpeg -hide_banner -fflags +genpts -r 15 -f h264 -i - -c copy -rtsp_transport tcp -f rtsp {output}'"
```

## Remarques

- Une seule connexion à l'interphone, quel que soit le nombre de lecteurs : go2rtc la partage.
- Plus aucune photo stockée dans la mémoire vive de l'interphone, contrairement à `snap.cgi`.
- L'application Android et Frigate peuvent regarder en même temps. Si l'interphone refuse une 2e connexion,
  pointez l'application sur go2rtc (`rtsp://IP_DU_PI:8554/interphone`, type « Vidéo RTSP »).
