# SoundCraft — SuperEssence Studio

## Objectif
Permettre aux créateurs de jeux, de vidéos et de podcasts de composer un bruitage ou une ambiance originale en moins d'une minute. Application Android gratuite et hors ligne. Parcours : ouvrir le studio, choisir un son, ajuster et écouter, exporter.

## Périmètre 1.0
- 26 presets : nature, cinéma, textures, musique et interface.
- Synthèse déterministe de bruit blanc, rose et brun, oscillateurs, modulation, cloche, pad et crépitement.
- Mixage stéréo de 12 pistes, placement temporel, répétition, mute, duplication, gain, panoramique, fréquence et balayage, enveloppe attaque/relâchement, filtre et écho.
- Composition de 1 à 60 secondes, lecture en boucle, forme d'onde, indicateur de niveau, prévention de la saturation et rendu à 22,05, 44,1 ou 48 kHz.
- Export WAV PCM 16 bits stéréo avec le sélecteur d'enregistrement Android.
- Brouillon automatique, bibliothèque de 100 snapshots locaux, import/export JSON versionné avec validation.
- Interface adaptative sombre/claire, navigation en 3 onglets, recherche et filtres, libellés accessibles, feedback d'erreur.

## Architecture
WebView Android emballée dans une application autonome, ressources embarquées, moteur JavaScript pur, Worker pour le rendu lorsque disponible, Web Audio pour la lecture, bridge natif limité à l'export. Le projet JSON contient version, nom, durée, gain, normalisation, boucle, fréquence d'échantillonnage et couches. Les données restent sur le téléphone. Aucun compte, réseau, publicité, micro ou suivi. Le sélecteur système fournit uniquement les fichiers choisis. Le volume initial est modéré.

## Qualité et critères de réception
- Les 26 presets produisent un signal déterministe et fini, PCM valide.
- Les projets invalides sont refusés ; durée, nombre de pistes et paramètres bornés.
- Les sauvegardes demeurent disponibles après fermeture ; le projet peut être exporté puis réimporté.
- Le build Android est reproductible via CI et publie un APK distinct de DualSound.
- Tests sur téléphone réel, TalkBack et mesure des performances à effectuer avant une publication officielle.

## Évolutions
Import de fichiers audio et édition destructive/non destructive, enregistrement micro avec permission explicite, EQ multibande, réverbération convolution, automation des paramètres, export FLAC/OGG, projets plus longs et bibliothèque d'échantillons enregistrés. Ces fonctionnalités ne sont pas incluses dans cette version.

## Support
Les sources, le cahier des charges et les issues du dépôt constituent le point de suivi. Signaler le modèle du téléphone, la version Android et les étapes de reproduction d'un problème, sans joindre de données personnelles.
