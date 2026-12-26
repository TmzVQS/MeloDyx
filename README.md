# MéloDyx pour iPhone

MéloDyx sur iPhone (iOS 17 ou plus récent), dans l'esprit de Musique d'Apple.

<p align="center">
<img src="docs/1-accueil.png" width="230" alt="Accueil">
<img src="docs/2-lecteur.png" width="230" alt="Lecteur">
<img src="docs/3-recherche.png" width="230" alt="Rechercher">
</p>

- Écoute et téléchargement, playlists, paroles, recommandations, écran verrouillé et Dynamic Island.
- **Synchronisation par le Wi-Fi** avec MéloDyx sur Android et sur ordinateur (playlists et titres téléchargés) ; l'ordinateur peut télécharger pour l'iPhone.
- Statistiques sauvegardées vers DomoTech.

## Installer

Le fichier `.ipa` n'est **pas signé** : il ne contient aucun compte Apple. Pour l'installer, signez-le avec **votre** compte Apple (un compte gratuit suffit) :

- **[Mac Wi-Fi Signer](https://github.com/TmzVQS/MacWiFiSigner)** (Mac) : glissez le `.ipa` dans la fenêtre. Il le signe et le réinstalle tout seul par le Wi-Fi avant la fin des 7 jours d'un compte gratuit.
- ou AltStore, Sideloadly…

L'appareil doit avoir le **mode développeur** activé (Réglages › Confidentialité et sécurité).

Fichier : [`MeloDyx-iOS.ipa`](https://github.com/TmzVQS/MeloDyx/releases/latest/download/MeloDyx-iOS.ipa), dans la [dernière version](https://github.com/TmzVQS/MeloDyx/releases/latest) — version 1.4.20 (la même appli marche sur iPad : captures sur la branche [`ipadOS`](../../tree/ipadOS)). L'appli Android est sur la branche [`main`](../../tree/main), l'appli pour ordinateur dans [MeloDyx-Desktop](https://github.com/TmzVQS/MeloDyx-Desktop).

## Construire

Projet généré par [XcodeGen](https://github.com/yonaskolb/XcodeGen) (`xcodegen` après un ajout de fichier). Votre équipe Apple va dans `local.xcconfig`, jamais versionné : `DEVELOPMENT_TEAM = …`.

- `MeloDyx/` : l'appli (SwiftUI).
- `MeloKit/` : données, synchronisation, YouTube.

## Licence

[GPL-3.0](LICENSE), comme le reste du dépôt.
