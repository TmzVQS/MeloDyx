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
| 🏠 **Accueil** | Écoutés récemment, mix d'après tes artistes préférés, tes titres les plus écoutés, derniers ajouts, éléments épinglés. |
| 🔎 **Recherche** | Musique (YouTube Music) ou vidéos YouTube, suggestions, liens collés ou partagés depuis une autre appli. |
| ▶️ **Écoute sans pub** | Avant de télécharger, en arrière-plan, sur l'écran verrouillé. |
| ⬇️ **Téléchargement** | Opus (par défaut), M4A ou MP3, avec titre, artiste, album et pochette carrée intégrés. Jusqu'à 6 titres à la fois, seulement en Wi-Fi si tu veux, pause et reprise de toute la file. |
| 📴 **Hors ligne** | Bibliothèque dans `Musique/MéloDyx`, visible des autres lecteurs et conservée si l'appli est désinstallée. |
| 📚 **Bibliothèque** | Morceaux, Albums (année, disques, durée), Artistes, Playlists ; tris, filtre, éléments épinglés ; onglet d'ouverture au choix. |
| 🧭 **Parcourir** | Genres, décennies, humeurs, classements et tendances (playlists YouTube Music à écouter, enregistrer ou télécharger). |
| 🎶 **Playlists** | Crée-les, renomme-les, réordonne par glisser-déposer, ajoute ou retire des titres. Une playlist importée (YouTube, Apple Music, lien, liste) reste modifiable. |
| ✨ **Playlists intelligentes** | Se remplissent toutes seules selon des règles (artiste, album, année, écoutes, favoris, format…). Playlists automatiques « Écoutés récemment », « Les plus écoutés », « Ajoutés récemment ». |
| 📁 **Dossiers** | Range tes playlists dans des dossiers. |
| 🗑️ **Corbeille** | Une playlist supprimée reste 30 jours dans « Supprimées récemment » : restaure-la, ou vide la corbeille (et, si tu veux, les morceaux qui n'étaient que dans ces playlists, pour libérer de la place). Les titres retirés d'une playlist peuvent être remis. |
| 🌙 **En arrière-plan** | Téléchargements, imports et recherches continuent quand l'appli est en fond ou l'écran éteint (notification de suivi). |
| 🔁 **Playlists synchronisées** | Une playlist importée (YouTube, lien, Apple Music) reçoit les nouveaux titres de la source, et peut les télécharger toute seule. |
| ❤️ **Favoris** | Un cœur dans le lecteur et le menu de chaque morceau ; playlist « Favoris » automatique. |
| ☑️ **Sélection multiple** | Appui long : sélectionne plusieurs morceaux pour les ajouter à une playlist, les lire ensuite ou les supprimer d'un coup. |
| ⏭️ **File d'attente** | « Lire ensuite », « Ajouter à la file », file visible dans le lecteur : saut, retrait, réordonnancement. |
| 🍎 **Import Apple Music** | « Choisir mes playlists Apple Music » : connexion sur la page d'Apple, coche plusieurs playlists d'un coup (même privées), MéloDyx les retrouve sur YouTube Music et les télécharge, puis te déconnecte. Ou colle simplement le lien d'une playlist partagée. |
| 🟢 **Import Spotify et Deezer** | Colle (ou partage) le lien d'une playlist, d'un album ou d'un titre : MéloDyx retrouve chaque titre sur YouTube Music. Spotify ne montre que les 100 premiers titres d'une playlist sans compte. |
| 🔍 **Titres introuvables** | Les titres qu'un import n'a pas retrouvés sont gardés dans une liste (onglet Playlists et page de la playlist) : « Chercher » permet d'essayer une autre recherche, d'écouter, puis de choisir le bon titre, ajouté à sa playlist et téléchargé. |
| ✅ **Pas de doublons** | Les titres déjà présents sont marqués ✓. « Télécharger les manquants » ne prend que ce qui manque. |
| 🎤 **Paroles synchronisées** | La ligne en cours suit la musique, aussi hors ligne ; plein écran (karaoké), toucher une ligne pour y aller. |
| 🕘 **Historique** | Compteur d'écoutes, gardé uniquement sur le téléphone. |
| 📊 **Ton récap** | Ce mois-ci, cette année ou depuis toujours : écoutes, temps d'écoute, jours, série record, artistes, titres et albums préférés, découvertes, décennies, mois par mois, jours de la semaine et heures d'écoute (l'historique d'avant la 1.2.4 est estimé). |
| 🆕 **Nouveautés de tes artistes** | Sur l'accueil, les sorties des derniers mois des artistes que tu écoutes (dates via l'API publique de Deezer), à écouter ou télécharger. |
| 🎧 **ListenBrainz et Last.fm** | Envoi des écoutes à ton compte (facultatif), même après une période hors ligne. ListenBrainz est gratuit ; Last.fm demande un abonnement Last.fm Pro pour créer une clé d'API. |
| 🧭 **Recommandations** | « Dans le même esprit » sous la file d'attente (radio YouTube Music du titre en cours) et lecture automatique ∞ quand la file se termine : du metal appelle du metal, du rock 80s appelle du rock 80s. |
| 👤 **Pages Artiste** | Touche l'artiste dans le lecteur (ou Bibliothèque › Artistes) : titres populaires, ses titres sur le téléphone, sa radio, tous ses albums en ligne et des artistes similaires. |
| 💿 **Albums complets** | Ouvre un album en ligne : écoute-le (fichiers du téléphone en priorité) et télécharge seulement les titres manquants pour le compléter hors ligne. |
| 🔀 **Fondu enchaîné** | 3 à 12 s entre deux morceaux (Réglages › Lecture). |
| 🔊 **Égaliseur de volume** | Chaque morceau est mesuré une fois (norme EBU R128) puis ramené au même niveau sonore, comme « Sound Check ». |
| ⏩ **Vitesse de lecture** | 0,5× à 2×, sans changer la hauteur de la voix. |
| ▶️ **Reprise** | La file d'attente est gardée : MéloDyx reprend là où tu t'étais arrêté, même après un redémarrage. |
| 🚗 **Android Auto et widget** | Bibliothèque et recherche vocale dans la voiture ; widget d'écran d'accueil avec pochette et commandes. |
| ✏️ **Infos modifiables** | Corrige titre, artiste, album, année et pochette d'un morceau. |
| 💼 **Sauvegarde** | Exporte et restaure playlists, favoris, historique, réglages et corrections dans un fichier ; sauvegarde automatique chaque jour dans un dossier choisi (les 7 dernières sont gardées). |
| 🖼️ **Pochette de playlist** | Choisis une image de ta galerie ou la pochette d'un album de ta bibliothèque (menu ⋮ de la playlist). |
| 🔀 **Aléatoire + découvertes** | La playlist en aléatoire, avec de temps en temps un titre recommandé dans le même esprit. |
| 📝 **File → playlist** | « Enregistrer » la file d'attente comme nouvelle playlist. |
| 📺 **Chromecast** | Diffuse la lecture sur un Chromecast ou une enceinte Google Cast (même Wi-Fi). |
| 🔗 **Partager** | Un titre (lien YouTube Music) ou une ligne de paroles en image (appui long sur la ligne). |
| 📄 **Export M3U** | Une playlist ou toutes, lisibles par d'autres lecteurs et sur ordinateur. |
| 🌙 **Minuterie de sommeil** | 15, 30, 45, 60 min ou fin du morceau. |
| 🎚️ **Égaliseur** | Intégré, avec préréglages (Basses, Voix, Rock, Électro…), réglage personnalisé et renfort des basses ; ou celui du téléphone. |
| 🔄 **Changement de format** | Format affiché pour chaque morceau ; passage d'un format à l'autre sans doublon. |
| 💾 **Stockage** | Espace utilisé (total et par format) et espace libre. Doublons repérés (le meilleur fichier est gardé) et « Libérer de la place » (titres plus écoutés depuis des mois, dans aucune playlist). |
| 🌗 **Thème** | Automatique (comme le téléphone), clair ou sombre ; couleurs du fond d'écran en option (Android 12+). |
| 🆕 **Mises à jour intégrées** | MéloDyx prévient quand une nouvelle version sort et l'installe, en priorité sur les téléchargements ; si tu fermes la demande d'Android sans le vouloir, « Installer » revient aussitôt. |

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
<img src="docs/screenshots/14-accueil.png" width="200" alt="Accueil" />
<img src="docs/screenshots/18-playlists-auto.png" width="200" alt="Playlists automatiques et intelligentes" />
<img src="docs/screenshots/16-parcourir.png" width="200" alt="Parcourir" />
<img src="docs/screenshots/17-artistes-similaires.png" width="200" alt="Artistes similaires" />
</div>

<div align="center">
<img src="docs/screenshots/19-paroles-plein-ecran.png" width="200" alt="Paroles en plein écran" />
<img src="docs/screenshots/15-widget.png" width="200" alt="Widget" />
</div>

<div align="center">
<img src="docs/screenshots/7-playlists-sombre.png" width="200" alt="Playlists, thème sombre" />
<img src="docs/screenshots/6-reglages.png" width="200" alt="Réglages rangés par thème" />
<img src="docs/screenshots/20-stats.png" width="200" alt="Statistiques d'écoute" />
</div>


## 🍎 iPhone, 💻 Mac, Windows et Linux

MéloDyx existe aussi pour **iPhone** (`apple/`, SwiftUI) et pour **ordinateur** (`bureau/`, Rust : Mac, Windows,
Linux), avec les mêmes fonctions et le même format de données.

| | |
|---|---|
| 🔄 **Mes appareils** | Jumelage une fois par QR code, puis tout se synchronise par le Wi-Fi de la maison : playlists, favoris, historique, corrections **fusionnés** (rien n'est remplacé) et morceaux téléchargés échangés. Détails : [docs/SYNCHRO.md](docs/SYNCHRO.md). |
| 📶 **Internet ou Wi-Fi** | Sur chaque appareil : télécharger les titres manquants par internet (YouTube), seulement depuis mes appareils par le Wi-Fi, ou les deux. L'ordinateur convertit en M4A ce que l'iPhone ne lit pas (Opus). |
| 📊 **DomoTech** | MéloDyx sur iPhone envoie lui-même ses statistiques à DomoTech sur l'ordinateur (pas besoin de DomoTech sur l'iPhone) ; l'ordinateur réunit les écoutes de l'iPhone et d'Android. |
| 💼 **Sauvegardes** | Une sauvegarde iPhone se restaure sur Android et inversement ; « Fusionner » réunit les deux. |

**iPhone** (compte Apple gratuit suffisant, CarPlay et widget non disponibles) : ouvre `apple/MeloDyx.xcodeproj`
dans Xcode, choisis ton équipe (*Signing & Capabilities*), ou écris `DEVELOPMENT_TEAM = …` dans
`apple/local.xcconfig`. [Mac Wi-Fi Signer](https://github.com/TmzVQS/MacWiFiSigner) la réinstalle toute seule
avant la fin des 7 jours, par le Wi-Fi, en récupérant le code à jour.

**Ordinateur** : `bureau/packaging/macos.sh` (Mac), `bureau/packaging/linux.sh` (Linux) ; le modèle d'action GitHub
`bureau/packaging/ordinateur-workflow.yml` (à copier dans `.github/workflows/`) construit `MeloDyx-Mac.zip`, `MeloDyx.exe` et
`MeloDyx-x86_64.AppImage` à chaque tag `bureau-vX.Y.Z`. yt-dlp, FFmpeg et Deno s'installent tout seuls au
premier lancement (yt-dlp est mis à jour chaque jour).

## 📲 Installer (Android)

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

### Android Auto

MéloDyx apparaît dans Android Auto. Comme l'appli ne vient pas du Play Store, il faut l'autoriser
une fois : Android Auto › Réglages › toucher 10 fois « Version » › menu ⋮ › Paramètres pour les
développeurs › cocher « Sources inconnues ».

### Sans perte (FLAC) et Dolby Atmos

YouTube ne diffuse ni en sans perte ni en Dolby Atmos (Opus ~160 kbit/s au mieux). Les fichiers
FLAC achetés ailleurs (Qobuz, Bandcamp…) et copiés dans `Musique/MéloDyx` sont lus normalement et
ne sont jamais proposés au remplacement par un format compressé.

## 🔒 Confidentialité

- Aucune pub, aucun pistage, aucune télémétrie, aucun service Google requis.
- L'appli se présente comme un navigateur ordinaire et n'envoie aucun identifiant.
- **Pas de pub** : comme NewPipe, MéloDyx n'ouvre jamais le lecteur de YouTube. Il lit les données
  brutes et ne garde que le flux audio ; les pubs ne sont jamais chargées.
- **Compte YouTube facultatif**, pour retrouver tes playlists et télécharger avec ton compte (YouTube demande alors beaucoup moins de vérifications « robot »). La session reste sur le téléphone. Sans compte, une vérification « robot » faite dans l'appli ne sert qu'à finir la file en cours, puis ses cookies sont effacés.
- **Apple Music** : seuls les *noms* des playlists et des titres sont lus ; aucun contenu protégé n'est touché.
  Avec « Choisir mes playlists », l'identifiant et le mot de passe sont tapés sur la page d'Apple
  (MéloDyx ne les voit pas) et la session est entièrement effacée à la fin.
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
scripts/release.sh 1.1.10 "Ce qui change"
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
