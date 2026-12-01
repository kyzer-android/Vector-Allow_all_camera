# Vector – Allow all camera

Module Xposed (Vector / LSPosed) qui lève la restriction d'Android 11+ :
seules les apps caméra **système** pouvaient répondre aux intents
`IMAGE_CAPTURE`, `IMAGE_CAPTURE_SECURE` et `VIDEO_CAPTURE`.
Avec ce module, une app caméra utilisateur (GCam…) apparaît dans le choix
« Prendre une photo / vidéo » des autres apps.

## Fonctionnement
- Portée : **Système Android** uniquement (`system_server`).
- Hook principal : `Intent#isImplicitImageCaptureIntent()` renvoie `false`,
  donc le gestionnaire de paquets n'ajoute plus `MATCH_SYSTEM_ONLY`.
- Repli (si la méthode n'existe pas) : `ComputerEngine#updateFlagsForResolve`,
  dernier booléen forcé à `false`.
- Aucun fichier monté : compatible avec « Démonter les modules » de KernelSU.

## Installation
1. Récupérer l'APK dans l'onglet **Actions** → dernier build → artefact.
2. L'installer, l'activer dans Vector avec la portée **Système Android**.
3. Redémarrer.
4. Vérifier les logs Vector : `CameraIntentUnlock: ... hook(s) actif(s)`.

## Build
GitHub Actions (`.github/workflows/build.yml`) — JDK 17, Gradle 8.11.1, AGP 8.7.3.
