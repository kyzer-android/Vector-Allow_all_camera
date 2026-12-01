package io.github.kyzerandroid.cameraunlock;

import android.content.Intent;

import java.lang.reflect.Member;
import java.lang.reflect.Method;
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
 * Principe : dans system_server, le gestionnaire de paquets ajoute le drapeau
 * MATCH_SYSTEM_ONLY quand l'intent est une capture implicite. On neutralise
 * cette détection, les apps caméra utilisateur (GCam…) redeviennent proposées.
 *
 * Portée : uniquement « Système Android » (package "android").
 */
public class MainHook implements IXposedHookLoadPackage {

    private static final String TAG = "CameraIntentUnlock: ";

    /** Classes du gestionnaire de paquets selon la version d'Android. */
    private static final String[] RESOLVER_CLASSES = {
            "com.android.server.pm.ComputerEngine",        // Android 12+
            "com.android.server.pm.PackageManagerService",  // Android 11
    };

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (!"android".equals(lpparam.packageName)) {
            return;
        }

        // 1) Méthode principale : la détection dans Intent
        int hooked = hookImplicitCaptureCheck();

        // 2) Repli uniquement si la méthode n'existe pas sur cette version
        if (hooked == 0) {
            hooked = hookResolveFlags(lpparam.classLoader);
        }

        XposedBridge.log(TAG + (hooked > 0
                ? hooked + " hook(s) actif(s) dans system_server"
                : "AUCUN hook posé : méthode introuvable sur cette version d'Android"));
    }

    /** Intent#isImplicitImageCaptureIntent() (@hide) renvoie toujours false. */
    private int hookImplicitCaptureCheck() {
        try {
            Set<?> hooks = XposedBridge.hookAllMethods(Intent.class,
                    "isImplicitImageCaptureIntent", new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            param.setResult(Boolean.FALSE);
                        }
                    });
            if (!hooks.isEmpty()) {
                XposedBridge.log(TAG + "hook Intent.isImplicitImageCaptureIntent OK");
            }
            return hooks.size();
        } catch (Throwable t) {
            XposedBridge.log(TAG + "échec hook Intent : " + t);
            return 0;
        }
    }

    /**
     * Repli : updateFlagsForResolve(..., boolean isImplicitImageCaptureIntentAndNotSetByDpc).
     * On force ce dernier booléen à false pour éviter l'ajout de MATCH_SYSTEM_ONLY.
     */
    private int hookResolveFlags(ClassLoader classLoader) {
        int count = 0;
        for (String className : RESOLVER_CLASSES) {
            Class<?> clazz = XposedHelpers.findClassIfExists(className, classLoader);
            if (clazz == null) {
                continue;
            }
            for (Method method : clazz.getDeclaredMethods()) {
                if (!method.getName().equals("updateFlagsForResolve") || !lastParamIsBoolean(method)) {
                    continue;
                }
                XposedBridge.hookMethod(method, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        param.args[param.args.length - 1] = Boolean.FALSE;
                    }
                });
                count++;
                XposedBridge.log(TAG + "repli : hook " + className + "#updateFlagsForResolve");
            }
        }
        return count;
    }

    private static boolean lastParamIsBoolean(Member member) {
        Class<?>[] params = ((Method) member).getParameterTypes();
        return params.length > 0 && params[params.length - 1] == boolean.class;
    }
}
