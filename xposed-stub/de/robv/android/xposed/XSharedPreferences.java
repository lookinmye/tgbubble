package de.robv.android.xposed;

/** 编译期桩：运行时由 LSPosed 框架提供真实实现 */
public class XSharedPreferences {
    public XSharedPreferences(String packageName, String prefFileName) {}
    public boolean getBoolean(String key, boolean defValue) { return defValue; }
    public String getString(String key, String defValue) { return defValue; }
}
