#!/bin/bash
cd android
# Chemin vers votre fichier build.gradle (à adapter si besoin)
FILE="app/build.gradle"

# Vérifie que le fichier existe
if [ ! -f "$FILE" ]; then
    echo "Erreur : Le fichier $FILE est introuvable."
    exit 1
fi

# Incrémente la valeur de versionCode de 1
perl -i -pe 's/(versionCode\s+)(\d+)/$1 . ($2 + 1)/e' "$FILE"

# Affiche la nouvelle ligne pour confirmation
echo "Mise à jour effectuée :"
grep "versionCode" "$FILE"

npm install
npm run typecheck
npm run sync

./gradlew assembleRelease

cd ..