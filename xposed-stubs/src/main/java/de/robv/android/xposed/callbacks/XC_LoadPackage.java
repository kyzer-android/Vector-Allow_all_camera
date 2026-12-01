package de.robv.android.xposed.callbacks;

/** Stub de compilation : l'implémentation réelle est fournie par Vector. */
public abstract class XC_LoadPackage {

    public static final class LoadPackageParam {
        public String packageName;
        public String processName;
        public ClassLoader classLoader;
        public boolean isFirstApplication;
    }
}
