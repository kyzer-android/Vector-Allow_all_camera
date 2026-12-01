package io.github.kyzerandroid.cameraunlock;

import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ResolveInfo;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Lève la restriction d'Android 11+ qui réserve les intents
 * IMAGE_CAPTURE / IMAGE_CAPTURE_SECURE / VIDEO_CAPTURE aux apps caméra système.
 *
 * Deux niveaux :
 *  A) Hooks « directs » sur la détection (Intent / ComputerEngine). Peuvent être
 *     sans effet si ART a inliné ces petites méthodes dans services.jar.
 *  B) Filet de sécurité indépendant de l'inlining : après
 *     queryIntentActivitiesInternal (grosse méthode, non inlinée), on ajoute
 *     les apps caméra utilisateur qui déclarent l'intent, via des requêtes
 *     explicites par package (non soumises à la restriction).
 *
 * Portée : uniquement « Système Android » (package "android").
 */
public class MainHook implements IXposedHookLoadPackage {

    private static final String TAG = "CameraIntentUnlock: ";

    private static final String[] RESOLVER_CLASSES = {
            "com.android.server.pm.ComputerEngine",        // Android 12+
            "com.android.server.pm.PackageManagerService",  // Android 11
    };

    /** Actions soumises à la restriction (MediaStore). */
    private static final Set<String> CAPTURE_ACTIONS = new HashSet<>(Arrays.asList(
            "android.media.action.IMAGE_CAPTURE",
            "android.media.action.IMAGE_CAPTURE_SECURE",
            "android.media.action.VIDEO_CAPTURE",
            "android.media.action.MOTION_PHOTO_CAPTURE",
            "android.media.action.MOTION_PHOTO_CAPTURE_SECURE"));

    /** Actions « ouvrir l'appareil photo », non restreintes : servent à trouver les candidats. */
    private static final String[] CAMERA_PROBE_ACTIONS = {
            "android.media.action.STILL_IMAGE_CAMERA",
            "android.media.action.VIDEO_CAMERA",
    };

    private static final int MAX_LOGS = 10;

    /** Évite la récursion quand nos propres requêtes repassent par une surcharge hookée. */
    private static final ThreadLocal<Boolean> IN_AUGMENT = new ThreadLocal<>();

    private static int logCount = 0;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (!"android".equals(lpparam.packageName)) {
            return;
        }
        int direct = hookDirectChecks(lpparam.classLoader);
        int safetyNet = hookQueryResults(lpparam.classLoader);
        XposedBridge.log(TAG + "hooks directs = " + direct + ", filet de sécurité = " + safetyNet);
    }

    // ------------------------------------------------------------------
    // A) Hooks directs (peuvent être contournés par l'inlining)
    // ------------------------------------------------------------------
    private int hookDirectChecks(ClassLoader classLoader) {
        int count = hookReturnFalse(Intent.class, "isImplicitImageCaptureIntent");
        for (String className : RESOLVER_CLASSES) {
            Class<?> clazz = XposedHelpers.findClassIfExists(className, classLoader);
            if (clazz != null) {
                count += hookReturnFalse(clazz, "isImplicitImageCaptureIntentAndNotSetByDpc");
            }
        }
        return count;
    }

    private int hookReturnFalse(Class<?> clazz, String methodName) {
        try {
            Set<?> hooks = XposedBridge.hookAllMethods(clazz, methodName, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    param.setResult(Boolean.FALSE);
                }
            });
            if (!hooks.isEmpty()) {
                XposedBridge.log(TAG + "hook " + clazz.getSimpleName() + "#" + methodName + " OK");
            }
            return hooks.size();
        } catch (Throwable t) {
            XposedBridge.log(TAG + "échec hook " + methodName + " : " + t);
            return 0;
        }
    }

    // ------------------------------------------------------------------
    // B) Filet de sécurité : compléter les résultats de résolution
    // ------------------------------------------------------------------
    private int hookQueryResults(ClassLoader classLoader) {
        int count = 0;
        for (String className : RESOLVER_CLASSES) {
            Class<?> clazz = XposedHelpers.findClassIfExists(className, classLoader);
            if (clazz == null) {
                continue;
            }
            for (Method method : clazz.getDeclaredMethods()) {
                if (!isQueryMethod(method)) {
                    continue;
                }
                try {
                    XposedBridge.hookMethod(method, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            augmentResults(param);
                        }
                    });
                    count++;
                } catch (Throwable t) {
                    XposedBridge.log(TAG + "échec hook " + method + " : " + t);
                }
            }
            if (count > 0) {
                XposedBridge.log(TAG + "filet de sécurité sur " + className
                        + "#queryIntentActivitiesInternal (" + count + " surcharge(s))");
                break; // une seule classe suffit (ComputerEngine sur Android 12+)
            }
        }
        return count;
    }

    private static boolean isQueryMethod(Method method) {
        Class<?>[] params = method.getParameterTypes();
        return method.getName().equals("queryIntentActivitiesInternal")
                && List.class.isAssignableFrom(method.getReturnType())
                && params.length > 0
                && params[0] == Intent.class;
    }

    @SuppressWarnings("unchecked")
    private static void augmentResults(XC_MethodHook.MethodHookParam param) {
        if (Boolean.TRUE.equals(IN_AUGMENT.get())) {
            return;
        }
        Object rawIntent = param.args[0];
        Object rawResult = param.getResult();
        if (!(rawIntent instanceof Intent) || !(rawResult instanceof List)) {
            return;
        }
        Intent intent = (Intent) rawIntent;
        if (!isImplicitCapture(intent)) {
            return;
        }

        IN_AUGMENT.set(Boolean.TRUE);
        try {
            List<ResolveInfo> result = (List<ResolveInfo>) rawResult;
            Set<ComponentName> known = new HashSet<>();
            Set<String> knownPackages = new HashSet<>();
            for (ResolveInfo info : result) {
                if (info != null && info.activityInfo != null) {
                    known.add(new ComponentName(info.activityInfo.packageName, info.activityInfo.name));
                    knownPackages.add(info.activityInfo.packageName);
                }
            }

            // 1) Candidats : apps qui répondent à « ouvrir l'appareil photo »
            Set<String> candidates = new LinkedHashSet<>();
            for (String probeAction : CAMERA_PROBE_ACTIONS) {
                Intent probe = new Intent(intent);
                probe.setAction(probeAction);
                for (ResolveInfo info : query(param, probe)) {
                    if (info != null && info.activityInfo != null) {
                        candidates.add(info.activityInfo.packageName);
                    }
                }
            }
            candidates.removeAll(knownPackages);
            if (candidates.isEmpty()) {
                return;
            }

            // 2) Requête explicite par package (non restreinte) avec l'intent d'origine
            List<ResolveInfo> merged = new ArrayList<>(result);
            List<String> added = new ArrayList<>();
            for (String pkg : candidates) {
                Intent explicit = new Intent(intent);
                explicit.setPackage(pkg);
                for (ResolveInfo info : query(param, explicit)) {
                    if (info == null || info.activityInfo == null) {
                        continue;
                    }
                    ComponentName cn = new ComponentName(info.activityInfo.packageName, info.activityInfo.name);
                    if (known.add(cn)) {
                        merged.add(info);
                        added.add(pkg);
                    }
                }
            }

            if (!added.isEmpty()) {
                param.setResult(merged);
                if (logCount < MAX_LOGS) {
                    logCount++;
                    XposedBridge.log(TAG + intent.getAction() + " -> ajouté : " + added);
                }
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "erreur filet de sécurité : " + t);
        } finally {
            IN_AUGMENT.remove();
        }
    }

    /** Rappelle la méthode d'origine avec un autre intent, mêmes autres arguments. */
    @SuppressWarnings("unchecked")
    private static List<ResolveInfo> query(XC_MethodHook.MethodHookParam param, Intent intent) throws Throwable {
        Object[] args = param.args.clone();
        args[0] = intent;
        Object out = XposedBridge.invokeOriginalMethod(param.method, param.thisObject, args);
        return out instanceof List ? (List<ResolveInfo>) out : new ArrayList<>();
    }

    private static boolean isImplicitCapture(Intent intent) {
        return intent.getPackage() == null
                && intent.getComponent() == null
                && intent.getAction() != null
                && CAPTURE_ACTIONS.contains(intent.getAction());
    }
}
