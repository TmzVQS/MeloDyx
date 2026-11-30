# Mélo

Lecteur de musique Android : cherche sur YouTube / YouTube Music, écoute sans pub,
enregistre sur le téléphone et réécoute hors ligne.

## Fonctions

- **Recherche** Musique (YouTube Music) ou Vidéos YouTube, suggestions, liens collés ou partagés.
- **Écoute en ligne sans pub** avant de télécharger (lecture en arrière-plan, écran verrouillé).
- **Téléchargement** au format choisi, avec titre, artiste, album et pochette carrée intégrés :
  - **Opus** (par défaut) : flux d'origine, sans réencodage, ~1 Mo/min ;
  - **M4A** : flux d'origine, compatible autoradios / Apple ;
  - **MP3** : conversion, pour les vieux appareils.
- **Bibliothèque hors ligne** dans `Musique/Mélo` (visible des autres lecteurs, conservée à la désinstallation).
- **Playlists** : compte YouTube *facultatif* pour retrouver ses playlists ; import d'une playlist
  **Apple Music** partagée ou d'une liste « Artiste - Titre ». Les titres déjà présents sont
  signalés (✓) et « Télécharger les manquants » évite les doublons.
- Thème automatique (clair / sombre selon le téléphone), clair ou sombre.

## Confidentialité

Aucune pub, aucun pistage, aucune télémétrie, aucun service Google requis. L'appli se présente
comme un navigateur de bureau générique et n'envoie aucun identifiant. La connexion YouTube est
optionnelle ; la session reste dans le stockage privé de l'appli et n'est utilisée que pour lister
les playlists. Toutes les adresses réseau sont regroupées dans
`app/src/main/java/app/melo/net/Endpoints.kt`.

Apple Music : seuls les **noms** des titres d'une playlist partagée sont lus ; l'audio vient de
YouTube Music. Aucun contenu protégé (DRM) n'est touché.

## Compiler

Prérequis : JDK 21, SDK Android (plateforme 37.2).

```sh
./gradlew :app:assembleRelease
```

Signature : créer `keystore.properties` à la racine (non versionné) :

```properties
storeFile=melo-release.jks
storePassword=…
keyAlias=melo
keyPassword=…
```

Sans ce fichier, le build release n'est pas signé. Les APK (un par architecture) sortent dans
`app/build/outputs/apk/release/` ; la plupart des téléphones récents utilisent `arm64-v8a`.

## Publier une mise à jour

```sh
scripts/release.sh 1.0.1 "Ce qui change"
```

Le script compile et signe localement (la clé ne quitte jamais la machine), crée le tag
`v1.0.1`, pousse et publie une release GitHub avec un APK par architecture.

### Recevoir les mises à jour sur le téléphone

Rien à faire : à l'ouverture, Mélo consulte la dernière release du dépôt public
(`meloUpdateRepo` dans `gradle.properties`), télécharge l'APK adapté au téléphone et propose
de l'installer (Android demande une confirmation). Réglages › Mises à jour de Mélo permet de
vérifier à la main ou de désactiver la vérification. Pour un fork, changer `meloUpdateRepo`
(vide = mises à jour désactivées).

## Architecture

| Rôle | Composant |
|---|---|
| Recherche, métadonnées, flux d'écoute | [NewPipe Extractor](https://github.com/TeamNewPipe/NewPipeExtractor) |
| Jetons anti-robot (poToken) | adapté de [NewPipe](https://github.com/TeamNewPipe/NewPipe) (`potoken/`) |
| Téléchargement, extraction audio, tags | [yt-dlp](https://github.com/yt-dlp/yt-dlp) + FFmpeg + QuickJS via [youtubedl-android](https://github.com/yausername/youtubedl-android) |
| Lecture | AndroidX Media3 (ExoPlayer + MediaSession) |
| Interface | Jetpack Compose |

## Licence

GPL-3.0-or-later (voir `LICENSE`), comme NewPipe dont une partie du code est reprise.
Usage personnel : respecter les conditions des services et le droit d'auteur.
