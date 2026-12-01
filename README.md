<div align="center">

# 🎵 Mélo

**Écoute YouTube et YouTube Music sans pub, garde tes morceaux et réécoute-les hors ligne.**

[![Dernière version](https://img.shields.io/github/v/release/TmzVQS/Melo?label=version&color=d6304f)](../../releases/latest)
![Android 8+](https://img.shields.io/badge/Android-8%2B-3ddc84?logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7f52ff?logo=kotlin&logoColor=white)
[![Licence GPL-3.0](https://img.shields.io/badge/licence-GPL--3.0-blue)](LICENSE)

<img src="docs/screenshots/1-bibliotheque.png" width="200" alt="Bibliothèque" />
<img src="docs/screenshots/2-recherche.png" width="200" alt="Recherche" />
<img src="docs/screenshots/4-lecteur.png" width="200" alt="Lecteur" />
<img src="docs/screenshots/5-paroles.png" width="200" alt="Paroles synchronisées" />

</div>

---

## ✨ Fonctions

| | |
|---|---|
| 🔎 **Recherche** | Musique (YouTube Music) ou vidéos YouTube, suggestions, liens collés ou partagés depuis une autre appli. |
| ▶️ **Écoute sans pub** | Avant de télécharger, en arrière-plan, sur l'écran verrouillé. |
| ⬇️ **Téléchargement** | Opus (par défaut), M4A ou MP3, avec titre, artiste, album et pochette carrée intégrés. |
| 📴 **Hors ligne** | Bibliothèque dans `Musique/Mélo`, visible des autres lecteurs et conservée si l'appli est désinstallée. |
| 📚 **Playlists** | Une playlist téléchargée (YouTube, Apple Music, lien, liste de titres) est enregistrée dans la bibliothèque, sans doublon de fichiers. |
| 🍎 **Import Apple Music** | Colle le lien d'une playlist partagée : Mélo retrouve chaque titre sur YouTube Music. |
| ✅ **Pas de doublons** | Les titres déjà présents sont marqués ✓. « Télécharger les manquants » ne prend que ce qui manque. |
| 🎤 **Paroles synchronisées** | La ligne en cours suit la musique. Les paroles sont récupérées au téléchargement et marchent hors ligne. |
| 🔄 **Changement de format** | Le format de chaque morceau est affiché. Passer en MP3 (ou en Opus) ne télécharge que le nouveau ou remplace l'existant, à ton choix. |
| 💾 **Stockage** | Espace utilisé (total et par format) et espace libre du téléphone. |
| 🌗 **Thème** | Automatique (comme le téléphone), clair ou sombre. |
| 🆕 **Mises à jour intégrées** | Mélo prévient quand une nouvelle version sort et l'installe. |

<div align="center">
<img src="docs/screenshots/3-playlist.png" width="200" alt="Playlist" />
<img src="docs/screenshots/7-playlists-sombre.png" width="200" alt="Playlists, thème sombre" />
<img src="docs/screenshots/6-reglages.png" width="200" alt="Réglages" />
</div>

## 📲 Installer

1. Télécharge l'APK de la [dernière version](../../releases/latest) :
   - `Melo-x.y.z-arm64-v8a.apk` pour la plupart des téléphones (depuis 2017 environ) ;
   - `armeabi-v7a` pour les plus anciens.
2. Ouvre-le sur le téléphone et autorise l'installation d'applis inconnues quand Android le demande.

Ensuite, plus rien à faire : à l'ouverture, Mélo vérifie s'il existe une nouvelle version, la télécharge
et propose de l'installer (Réglages › Mises à jour de Mélo).

## 🎧 Quel format choisir ?

| Format | Qualité | Poids | Compatibilité |
|---|---|---|---|
| **Opus** (défaut) | Son d'origine de YouTube, sans réencodage | ~1 Mo/min | Android, la plupart des lecteurs |
| **M4A** | Son d'origine de YouTube, sans réencodage | ~1 Mo/min | Partout, y compris autoradios et Apple |
| **MP3** | Conversion, un peu en dessous | ~1,8 Mo/min | Vraiment partout |

Changer de format ne touche pas aux morceaux déjà présents : ils restent comptés comme « déjà sur le
téléphone ». Réglages › Morceaux dans un autre format permet de les **passer au nouveau format**
(re-téléchargement, puis suppression de l'ancien fichier seulement si le nouveau est bien enregistré).

## 🔒 Confidentialité

- Aucune pub, aucun pistage, aucune télémétrie, aucun service Google requis.
- L'appli se présente comme un navigateur ordinaire et n'envoie aucun identifiant.
- **Pas de pub** : comme NewPipe, Mélo n'ouvre jamais le lecteur de YouTube. Il lit les données brutes
  et ne garde que le flux audio ; les pubs ne sont jamais chargées.
- **Compte YouTube facultatif**, seulement pour retrouver tes playlists. La session reste sur le téléphone.
- **Apple Music** : seuls les *noms* des titres d'une playlist partagée sont lus ; aucun contenu protégé n'est touché.
- **Paroles** : seuls le titre, l'artiste et la durée sont envoyés à [LRCLIB](https://lrclib.net) (désactivable).
- Toutes les adresses réseau sont regroupées dans
  [`Endpoints.kt`](app/src/main/java/app/melo/net/Endpoints.kt).

## 🛠️ Compiler

Prérequis : JDK 21 et le SDK Android (plateforme 37.2).

```sh
./gradlew :app:assembleRelease
```

Pour signer, crée `keystore.properties` à la racine (jamais versionné) :

```properties
storeFile=melo-release.jks
storePassword=…
keyAlias=melo
keyPassword=…
```

### Publier une version

```sh
scripts/release.sh 1.2.0 "Ce qui change"
```

Le script compile et signe localement (la clé ne quitte jamais la machine), met à jour la version,
crée le tag et publie la release GitHub avec un APK par architecture. Les téléphones la reçoivent
d'eux-mêmes. Pour un fork, change `meloUpdateRepo` dans `gradle.properties` (vide = mises à jour
désactivées).

## 🧩 Sous le capot

| Rôle | Composant |
|---|---|
| Recherche, métadonnées, flux d'écoute | [NewPipe Extractor](https://github.com/TeamNewPipe/NewPipeExtractor) |
| Jetons anti-robot (poToken) | adapté de [NewPipe](https://github.com/TeamNewPipe/NewPipe) (`potoken/`) |
| Téléchargement, extraction audio, tags | [yt-dlp](https://github.com/yt-dlp/yt-dlp) + FFmpeg + QuickJS via [youtubedl-android](https://github.com/yausername/youtubedl-android) |
| Paroles | [LRCLIB](https://lrclib.net) |
| Lecture | AndroidX Media3 (ExoPlayer + MediaSession) |
| Interface | Jetpack Compose |

## 📄 Licence

[GPL-3.0-or-later](LICENSE), comme NewPipe dont une partie du code est reprise.
Usage personnel : respecte les conditions des services et le droit d'auteur.
