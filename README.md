<div align="center">

# 🎵 MéloDyx

**Écoute YouTube et YouTube Music sans pub, garde tes morceaux et réécoute-les hors ligne.**

[![Dernière version](https://img.shields.io/github/v/release/TmzVQS/MeloDyx?label=version&color=d6304f)](../../releases/latest)
![Android 8+](https://img.shields.io/badge/Android-8%2B-3ddc84?logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7f52ff?logo=kotlin&logoColor=white)
[![Licence GPL-3.0](https://img.shields.io/badge/licence-GPL--3.0-blue)](LICENSE)

<img src="docs/screenshots/1-bibliotheque.png" width="200" alt="Bibliothèque" />
<img src="docs/screenshots/4-lecteur.png" width="200" alt="Lecteur" />
<img src="docs/screenshots/5-paroles.png" width="200" alt="Paroles synchronisées" />
<img src="docs/screenshots/3-playlist.png" width="200" alt="Playlist" />

</div>

---

## ✨ Fonctions

| | |
|---|---|
| 🔎 **Recherche** | Musique (YouTube Music) ou vidéos YouTube, suggestions, liens collés ou partagés depuis une autre appli. |
| ▶️ **Écoute sans pub** | Avant de télécharger, en arrière-plan, sur l'écran verrouillé. |
| ⬇️ **Téléchargement** | Opus (par défaut), M4A ou MP3, avec titre, artiste, album et pochette carrée intégrés. |
| 📴 **Hors ligne** | Bibliothèque dans `Musique/MéloDyx`, visible des autres lecteurs et conservée si l'appli est désinstallée. |
| 📚 **Bibliothèque** | Morceaux, Albums, Artistes, Playlists ; tri par date d'ajout, titre ou artiste ; filtre. |
| 🎶 **Playlists** | Crée-les, renomme-les, réordonne par glisser-déposer, ajoute ou retire des titres. Une playlist importée (YouTube, Apple Music, lien, liste) reste modifiable. |
| ❤️ **Favoris** | Un cœur dans le lecteur et le menu de chaque morceau ; playlist « Favoris » automatique. |
| ☑️ **Sélection multiple** | Appui long : sélectionne plusieurs morceaux pour les ajouter à une playlist, les lire ensuite ou les supprimer d'un coup. |
| ⏭️ **File d'attente** | « Lire ensuite », « Ajouter à la file », file visible dans le lecteur : saut, retrait, réordonnancement. |
| 🍎 **Import Apple Music** | Colle le lien d'une playlist partagée : MéloDyx retrouve chaque titre sur YouTube Music. |
| ✅ **Pas de doublons** | Les titres déjà présents sont marqués ✓. « Télécharger les manquants » ne prend que ce qui manque. |
| 🎤 **Paroles synchronisées** | La ligne en cours suit la musique, aussi hors ligne. |
| 🧭 **Recommandations** | « Dans le même esprit » sous la file d'attente (radio YouTube Music du titre en cours) et lecture automatique ∞ quand la file se termine : du metal appelle du metal, du rock 80s appelle du rock 80s. |
| 👤 **Pages Artiste** | Touche l'artiste dans le lecteur (ou Bibliothèque › Artistes) : ses titres sur le téléphone, sa radio, et tous ses albums en ligne, avec ce que tu as déjà. |
| 💿 **Albums complets** | Ouvre un album en ligne : écoute-le (fichiers du téléphone en priorité) et télécharge seulement les titres manquants pour le compléter hors ligne. |
| 🔀 **Fondu enchaîné** | 3 à 12 s entre deux morceaux (Réglages › Lecture). |
| 🖼️ **Pochette de playlist** | Choisis une image de ta galerie (menu ⋮ de la playlist). |
| 🌙 **Minuterie de sommeil** | 15, 30, 45, 60 min ou fin du morceau. |
| 🎚️ **Égaliseur** | Celui du téléphone, attaché à MéloDyx. |
| 🔄 **Changement de format** | Format affiché pour chaque morceau ; passage d'un format à l'autre sans doublon. |
| 💾 **Stockage** | Espace utilisé (total et par format) et espace libre. |
| 🌗 **Thème** | Automatique (comme le téléphone), clair ou sombre. |
| 🆕 **Mises à jour intégrées** | MéloDyx prévient quand une nouvelle version sort et l'installe. |

<div align="center">
<img src="docs/screenshots/2-recherche.png" width="200" alt="Recherche" />
<img src="docs/screenshots/8-file.png" width="200" alt="File d'attente" />
<img src="docs/screenshots/9-modifier.png" width="200" alt="Modifier une playlist" />
<img src="docs/screenshots/10-albums-sombre.png" width="200" alt="Albums, thème sombre" />
</div>

<div align="center">
<img src="docs/screenshots/11-artiste.png" width="200" alt="Page artiste" />
<img src="docs/screenshots/12-album-en-ligne.png" width="200" alt="Album en ligne à compléter" />
<img src="docs/screenshots/13-recommandations.png" width="200" alt="Recommandations et lecture automatique" />
</div>

<div align="center">
<img src="docs/screenshots/7-playlists-sombre.png" width="200" alt="Playlists, thème sombre" />
<img src="docs/screenshots/6-reglages.png" width="200" alt="Réglages" />
</div>

## 📲 Installer

1. Télécharge l'APK de la [dernière version](../../releases/latest) :
   - `MeloDyx-x.y.z-arm64-v8a.apk` pour la plupart des téléphones (depuis 2017 environ) ;
   - `armeabi-v7a` pour les plus anciens.
2. Ouvre-le sur le téléphone et autorise l'installation d'applis inconnues quand Android le demande.

Ensuite, plus rien à faire : à l'ouverture, MéloDyx vérifie s'il existe une nouvelle version, la
télécharge et propose de l'installer (Réglages › Mises à jour de MéloDyx).

> Tu avais l'appli sous son ancien nom « Mélo » ? La mise à jour la renomme sans rien perdre : tes
> morceaux passent de `Musique/Mélo` à `Musique/MéloDyx`, tes playlists et réglages sont conservés.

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
- **Pas de pub** : comme NewPipe, MéloDyx n'ouvre jamais le lecteur de YouTube. Il lit les données
  brutes et ne garde que le flux audio ; les pubs ne sont jamais chargées.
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
scripts/release.sh 1.1.3 "Ce qui change"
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
| Glisser-déposer | [Reorderable](https://github.com/Calvin-LL/Reorderable) |
| Lecture | AndroidX Media3 (ExoPlayer + MediaSession) |
| Interface | Jetpack Compose |

L'identifiant technique de l'appli reste `app.melo` (le changer casserait les mises à jour).

## 📄 Licence

[GPL-3.0-or-later](LICENSE), comme NewPipe dont une partie du code est reprise.
Usage personnel : respecte les conditions des services et le droit d'auteur.
