package de.robv.android.xposed.callbacks;

import android.content.pm.ApplicationInfo;

/** 编译期桩：运行时由 LSPosed 框架提供真实实现 */
public class XC_LoadPackage {
    public static class LoadPackageParam {
        public String packageName;
        public String processName;
        public ClassLoader classLoader;
        public ApplicationInfo appInfo;
    }
}
