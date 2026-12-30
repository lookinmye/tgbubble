package de.robv.android.xposed;

/** 编译期桩：运行时由 LSPosed 框架提供真实实现 */
public class XposedHelpers {
    public static Class<?> findClass(String className, ClassLoader classLoader) throws ClassNotFoundException {
        throw new ClassNotFoundException(className);
    }

    public static XC_MethodHook.Unhook findAndHookMethod(Class<?> clazz, String methodName,
                                                         Object... parameterTypesAndCallback) {
        throw new UnsupportedOperationException("compile-only stub");
    }

    public static XC_MethodHook.Unhook findAndHookMethod(String className, ClassLoader classLoader,
                                                         String methodName, Object... parameterTypesAndCallback) {
        throw new UnsupportedOperationException("compile-only stub");
    }
}
