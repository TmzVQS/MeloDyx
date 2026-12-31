# MéloDyx pour iPhone et iPad

MéloDyx sur iPhone et iPad (iOS / iPadOS 17 ou plus récent), dans l'esprit de Musique d'Apple.

<p align="center">
<img src="docs/1-accueil.png" width="230" alt="Accueil">
<img src="docs/2-lecteur.png" width="230" alt="Lecteur">
<img src="docs/3-recherche.png" width="230" alt="Rechercher">
</p>
<p align="center">
<img src="docs/ipad-1-lecteur.png" width="420" alt="iPad : lecteur en paysage, file d'attente à droite">
<img src="docs/ipad-2-bibliotheque.png" width="420" alt="iPad : bibliothèque et barre latérale">
</p>
<p align="center">
<img src="docs/ipad-3-recap.png" width="260" alt="iPad : récap d'écoute en portrait">
<img src="docs/ipad-4-portrait.png" width="260" alt="iPad : lecteur en portrait">
</p>

- Écoute et téléchargement, playlists, paroles, recommandations, écran verrouillé et Dynamic Island.
- **Synchronisation par le Wi-Fi** avec MéloDyx sur Android et sur ordinateur (playlists et titres téléchargés) ; l'ordinateur peut télécharger pour l'iPhone.
- **Sur iPad** : barre latérale, paroles ou file d'attente à côté du lecteur en paysage, grilles à la taille de l'écran.
- Statistiques sauvegardées vers DomoTech.

## Installer

Le fichier `.ipa` n'est **pas signé** : il ne contient aucun compte Apple. Pour l'installer, signez-le avec **votre** compte Apple (un compte gratuit suffit) :

- **[Mac Wi-Fi Signer](https://github.com/TmzVQS/MacWiFiSigner)** (Mac) : glissez le `.ipa` dans la fenêtre. Il le signe et le réinstalle tout seul par le Wi-Fi avant la fin des 7 jours d'un compte gratuit.
- ou AltStore, Sideloadly…

L'appareil doit avoir le **mode développeur** activé (Réglages › Confidentialité et sécurité).

Fichier : [`MeloDyx-iOS.ipa`](https://github.com/TmzVQS/MeloDyx/releases/latest/download/MeloDyx-iOS.ipa), dans la [dernière version](https://github.com/TmzVQS/MeloDyx/releases/latest) — version 1.4.21 (le même fichier pour iPhone et iPad). L'appli Android est sur la branche [`main`](../../tree/main), l'appli pour ordinateur dans [MeloDyx-Desktop](https://github.com/TmzVQS/MeloDyx-Desktop).

## Construire

Projet généré par [XcodeGen](https://github.com/yonaskolb/XcodeGen) (`xcodegen` après un ajout de fichier). Votre équipe Apple va dans `local.xcconfig`, jamais versionné : `DEVELOPMENT_TEAM = …`.

- `MeloDyx/` : l'appli (SwiftUI).
- `MeloKit/` : données, synchronisation, YouTube.

## Licence

[GPL-3.0](LICENSE), comme le reste du dépôt.

Le déchiffrage des adresses YouTube utilise [yt-dlp/ejs](https://github.com/yt-dlp/ejs) (domaine public, avec meriyah — ISC — et astring — MIT).
