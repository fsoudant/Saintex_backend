#!/bin/bash
# Rejoue sur le téléphone Android branché (build Debug) le scénario de test de Cordouan :
#   1. dans la zone      -> entrée, alerte, rappels programmés
#   2. dehors (en mer)   -> sortie vue, rappels annulés
#   3. de nouveau dedans -> même séjour (pas de nouvelle alerte) OU nouvelle entrée, selon la durée dehors
#
# Usage : bash scenario.sh [secondes_dehors]
#
#   bash scenario.sh 20     SCÉNARIO 1 : retour rapide (délai de sortie réel de 12 h) -> aucune nouvelle alerte
#
#   SCÉNARIO 2 : retour tardif -> nouvelle alerte. Régler d'abord (une fois) un délai de sortie court :
#       adb shell "echo 60 > /sdcard/Android/data/com.saintex.app/files/delai_sortie_secondes.txt"
#       bash scenario.sh 90
#   Pour revenir au délai réel de 12 h :
#       adb shell rm /sdcard/Android/data/com.saintex.app/files/delai_sortie_secondes.txt
#
# Suivre le déroulement dans un autre terminal :   adb logcat -s Saintex
# Mêmes coordonnées que mobile/…/scénario1.gpx : point 1 sur le plateau, point 2 en mer, point 3 = point 1.

DEHORS=${1:-20}
PKG=com.saintex.app
RECEPTEUR="$PKG/.natif.DebugPositionReceiver"

envoyer() {
  echo "-> position simulée : $1 $2"
  adb shell am broadcast -n "$RECEPTEUR" --es lat "$1" --es lon "$2" --es minutes 15 > /dev/null
}

echo "Redémarrage de l'appli (séjours remis à zéro en Debug)..."
adb shell am force-stop "$PKG"
adb shell am start -n "$PKG/.MainActivity" > /dev/null
sleep 10

envoyer 45.59858 -1.15085          # 1. sur le plateau, dans la zone
sleep 15
envoyer 45.59202 -1.15062          # 2. en mer, dehors
echo "dehors pendant ${DEHORS} s..."
sleep "$DEHORS"
envoyer 45.59858 -1.15085          # 3. retour sur le plateau

echo "Terminé. Regardez le journal (adb logcat -s Saintex) et l'écran du téléphone."
