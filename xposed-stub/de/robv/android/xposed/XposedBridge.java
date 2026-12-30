package de.robv.android.xposed;

import java.lang.reflect.Member;

/** 编译期桩：运行时由 LSPosed 框架提供真实实现 */
public class XposedBridge {
    public static XC_MethodHook.Unhook hookMethod(Member hookMethod, XC_MethodHook callback) {
        throw new UnsupportedOperationException("compile-only stub");
    }

    public static void log(String text) {
        throw new UnsupportedOperationException("compile-only stub");
    }
}
