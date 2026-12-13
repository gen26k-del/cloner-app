package top.niunaijun.blackbox.fake.service;

import android.content.Context;

import java.lang.reflect.Method;

import black.android.app.BRIAlarmManagerStub;
import black.android.os.BRServiceManager;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;


public class IAlarmManagerProxy extends BinderInvocationStub {

    public IAlarmManagerProxy() {
        super(BRServiceManager.get().getService(Context.ALARM_SERVICE));
    }

    @Override
    protected Object getWho() {
        return BRIAlarmManagerStub.get().asInterface(BRServiceManager.get().getService(Context.ALARM_SERVICE));
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        replaceSystemService(Context.ALARM_SERVICE);
    }

    @ProxyMethod("set")
    public static class Set extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            // Forward instead of swallowing: guest alarms (incl. microG MCS
            // heartbeat/reconnect) must actually fire. Rewrite the calling
            // package argument to the host package so the real AlarmManager
            // accepts it under our UID. Any failure falls back to the old
            // swallow behaviour rather than crashing the guest.
            try {
                if (args != null) {
                    for (int i = 0; i < args.length; i++) {
                        if (args[i] instanceof String) {
                            args[i] = top.niunaijun.blackbox.BlackBoxCore.getHostPkg();
                            break;
                        }
                    }
                }
                Object r = method.invoke(who, args);
                return r != null ? r : 0;
            } catch (Throwable t) {
                return 0;
            }
        }
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }
}
