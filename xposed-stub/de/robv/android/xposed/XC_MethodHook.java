package de.robv.android.xposed;

import java.lang.reflect.Member;

/** 编译期桩：运行时由 LSPosed 框架提供真实实现 */
public abstract class XC_MethodHook {
    public interface Unhook {
        void unhook();
    }

    public static class MethodHookParam {
        public Member method;
        public Object thisObject;
        public Object[] args;
        public Object result;
        public Throwable throwable;
        public boolean returnEarly;

        public void setResult(Object result) {
            this.result = result;
            this.returnEarly = true;
        }
    }

    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {}
    protected void afterHookedMethod(MethodHookParam param) throws Throwable {}
}
