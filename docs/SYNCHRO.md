# Synchronisation entre appareils MeloDyx

Les MeloDyx d'une même personne (téléphone, Mac, Linux, Windows) se synchronisent entre eux par le Wi-Fi de la
maison, sans compte ni cloud. Code : `src/sync.rs` et `src/merge.rs` de [MeloDyx-Desktop](https://github.com/TmzVQS/MeloDyx-Desktop) (ordinateur, avec leurs tests),
`app/src/main/java/app/melo/sync/` et `data/Merge.kt` (Android) ; toutes les versions suivent exactement les mêmes règles.

## Ce qui est synchronisé

| Donnée | Règle de fusion |
|---|---|
| Playlists (et favoris, dossiers, règles des playlists intelligentes, corbeille) | Réunies par identifiant. Nom, dossier, règles… de la version modifiée en dernier (`updated`). Un titre est gardé s'il a été ajouté (`at`) après son dernier retrait (`removedAt`) ; sans dates (anciennes versions), on suit la version la plus récente. Ordre de la version la plus récente, puis les titres qui n'étaient que de l'autre côté. |
| Playlists effacées pour de bon | `tombstones` (identifiant → date) : une playlist effacée d'un côté ne revient pas. |
| Écoutes datées (`listens`) | Réunion ; une écoute = (date, identifiant), jamais comptée deux fois. |
| Totaux par titre (`history`) | Au moins le total de chaque appareil, plus les écoutes que seul l'autre connaît, et au moins le nombre d'écoutes datées réunies. |
| Corrections d'infos (`edits`, clé = nom du fichier) | La plus récente (`at`) l'emporte. |
| Morceaux (fichiers audio) | Échangés selon les réglages de chaque appareil (voir plus bas). |
| Réglages | **Pas** synchronisés (propres à chaque appareil). |

Ces champs sont ceux de la sauvegarde `melodyx-backup` (version 1) ; les champs ajoutés (`at` d'un titre,
`removedAt`, `tombstones`, `device`, `coverVersion`) sont ignorés sans erreur par les anciennes versions.

## Réglages de chaque appareil

- **Titres manquants** : par internet (YouTube) seulement, par le Wi-Fi seulement (depuis mes appareils), ou
  mes appareils d'abord puis internet.
- **Recevoir** : les morceaux de mes playlists et favoris, tous les morceaux de mes appareils, ou aucun.
- Chaque appareil indique les formats qu'il sait lire (`formats=` dans la requête) ; un ordinateur qui a FFmpeg
  convertit en M4A à la demande.

## Jumelage

L'appareil qui attend affiche un QR code :

```
melodyx://jumeler?n=<nom>&id=<identifiant>&pf=<iOS|Android|macOS|Linux|Windows>&h=<hôte>&ip=<IPv4>&p=<port>&k=<clé>&v=1
```

`k` = 32 octets aléatoires (base64url). L'appareil qui scanne appelle `POST /v1/jumeler` signé avec cette clé ;
les deux gardent alors la clé et l'identifiant de l'autre. Ensuite, découverte Bonjour `_melodyx._tcp`
(TXT : `id`, `pf`, `v`) ; à défaut, la dernière adresse connue.

## Requêtes (HTTP sur le réseau local)

Chaque requête porte :

```
X-Melo-Device: <identifiant de l'appelant>
X-Melo-Time:   <heure en ms depuis 1970>         (refusé à plus de 10 min d'écart ; 24 h pour /v1/morceaux/…,
                                                  qu'un téléphone peut confier à un transfert d'arrière-plan)
X-Body-SHA256: <sha256 hexadécimal du corps>
X-Melo-Sig:    base64url(HMAC-SHA256(clé, MÉTHODE + "\n" + chemin?requête + "\n" + heure + "\n" + sha256))
```

Les corps marqués 🔒 sont chiffrés en AES-256-GCM avec la clé : `nonce (12) | données | tag (16)`
(format « combined » de CryptoKit, identique à `Cipher("AES/GCM/NoPadding")` en Java avec le nonce devant).

| Requête | Corps envoyé | Réponse |
|---|---|---|
| `GET /v1/etat` | — | `{id, name, platform, version}` |
| `POST /v1/jumeler` | 🔒 `{device: {id, name, platform}}` | 🔒 `{device}` |
| `POST /v1/synchro` | 🔒 sauvegarde `melodyx-backup` de l'appelant (sans pochettes) | 🔒 résultat fusionné (l'appelé l'applique aussi) |
| `GET /v1/morceaux` | — | 🔒 `[TrackInfo]` |
| `POST /v1/souhaits` | 🔒 `[TrackInfo]` de l'appelant | 🔒 `[identifiants]` que l'appelé veut recevoir |
| `GET /v1/alertes` | — | 🔒 `{code: "robot" ou "outils", message, depuis (ms), enFile}` ou `{}` : problème de téléchargement de l'appelé, notifié par les téléphones (404 sur les anciennes versions). En plus, `echecs: [{id, raison}]` si des titres demandés n'ont pas pu être téléchargés |
| `GET /v1/morceaux/{id}?formats=m4a,mp3` | — | le fichier (en clair), en-tête `X-Melo-Name` ; 404 si absent ou format impossible |
| `PUT /v1/morceaux/{id}` | le fichier, en-tête `X-Melo-Info` = base64url(JSON `TrackInfo`) | 201 reçu, 409 refusé |

`TrackInfo` : `{id, name, size, title, artist, album, year, dur, ext, added, thumb, track, disc}`.

Une synchronisation complète (faite par l'appelant) : `POST /v1/synchro`, puis `GET /v1/morceaux` et
téléchargement de ce qu'il veut, puis `POST /v1/souhaits` et envoi de ce que l'autre veut.

## Écran éteint

Un même son n'est jamais copié deux fois : un morceau est reconnu par son identifiant **ou** par son contenu
(titre et artiste normalisés, durée à 3 s près). Android reste joignable écran éteint (service au premier plan,
Wi-Fi gardé allumé, processeur réveillé le temps d'un échange). Un téléphone qui ne peut pas rester joignable
(fermé par son système) lance lui-même la synchronisation quand il en a l'occasion et confie les morceaux à un
transfert d'arrière-plan ; il ne demande à l'autre appareil de télécharger un titre qu'une fois.

## DomoTech (statistiques)

Indépendamment de la synchronisation, chaque MeloDyx peut envoyer sa sauvegarde du jour à DomoTech sur
l'ordinateur (Android : par DomoTech Android). DomoTech garde une sauvegarde par jour **et par
appareil**, et fusionne la plus récente de chaque appareil (mêmes règles) pour ses statistiques.
