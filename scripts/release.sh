#!/usr/bin/env bash
# Publie une nouvelle version de MéloDyx sur GitHub Releases.
#
#   scripts/release.sh 1.0.1 "Notes de version (facultatif)"
#
# - compile et signe les APK localement (la clé ne quitte jamais cette machine) ;
# - met à jour meloVersion dans gradle.properties, committe et crée le tag v<version> ;
# - pousse sur GitHub et crée la release avec les APK.
set -euo pipefail

VERSION="${1:-}"
NOTES="${2:-}"
if [[ ! "$VERSION" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]; then
  echo "Usage : $0 <version x.y.z> [notes]" >&2
  exit 1
fi

cd "$(dirname "$0")/.."

[[ -f keystore.properties ]] || { echo "keystore.properties manquant : impossible de signer." >&2; exit 1; }
[[ -z "$(git status --porcelain)" ]] || { echo "Des modifications ne sont pas commitées." >&2; exit 1; }
git rev-parse "v$VERSION" >/dev/null 2>&1 && { echo "Le tag v$VERSION existe déjà." >&2; exit 1; }

# Identité git « noreply » uniquement
EMAIL="$(git config user.email)"
[[ "$EMAIL" == *@users.noreply.github.com ]] || { echo "user.email n'est pas une adresse noreply : $EMAIL" >&2; exit 1; }

# Le .ipa (iPhone/iPad) suit de version en version : celui de la dernière release est repris tel quel.
# Pour en publier un nouveau : gh release upload <dernier tag> <fichier>.ipa --clobber
IPA_DIR="$(mktemp -d)"
gh release download -R TmzVQS/MeloDyx -p '*.ipa' -D "$IPA_DIR" || { echo "Pas de .ipa dans la dernière release : publication annulée." >&2; exit 1; }

# JDK 21 (Homebrew) si JAVA_HOME n'est pas défini
if [[ -z "${JAVA_HOME:-}" && -d /opt/homebrew/opt/openjdk@21 ]]; then
  export JAVA_HOME=/opt/homebrew/opt/openjdk@21
  export PATH="$JAVA_HOME/bin:$PATH"
fi

# Portable macOS / Linux (sed -i diffère entre BSD et GNU)
sed -E "s/^meloVersion=.*/meloVersion=$VERSION/" gradle.properties > gradle.properties.tmp && mv gradle.properties.tmp gradle.properties

./gradlew --quiet clean :app:assembleRelease

OUT=app/build/outputs/apk/release
mkdir -p release
rm -f release/*.apk
for abi in arm64-v8a armeabi-v7a x86_64; do
  cp "$OUT/app-$abi-release.apk" "release/MeloDyx-$VERSION-$abi.apk"
done

if ! git diff --quiet gradle.properties; then
  git add gradle.properties
  git commit --quiet -m "Version $VERSION"
fi
git tag -a "v$VERSION" -m "MéloDyx $VERSION"

# Dernière vérification avant de publier : seuls des e-mails noreply
if git log --format='%ae%n%ce' | grep -vq '@users.noreply.github.com'; then
  echo "Un commit contient une adresse non-noreply : publication annulée." >&2
  exit 1
fi

git push --quiet origin HEAD "v$VERSION"
gh release create "v$VERSION" release/MeloDyx-"$VERSION"-*.apk "$IPA_DIR"/*.ipa \
  --title "MéloDyx $VERSION" \
  --notes "${NOTES:-MéloDyx $VERSION}"

echo "Release v$VERSION publiée."
