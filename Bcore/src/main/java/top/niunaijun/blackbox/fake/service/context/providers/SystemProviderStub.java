package top.niunaijun.blackbox.fake.service.context.providers;

import android.database.Cursor;
import android.net.Uri;
import android.os.IInterface;

import java.lang.reflect.Method;

import black.android.content.BRAttributionSource;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.fake.hook.ClassInvocationStub;
import top.niunaijun.blackbox.utils.compat.ContextCompat;
import top.niunaijun.blackbox.privacy.PrivacyConfig;
import top.niunaijun.blackbox.privacy.PrivacyRuntime;
import top.niunaijun.blackbox.privacy.ProviderScopeFilter;


public class SystemProviderStub extends ClassInvocationStub implements BContentProvider {
    private IInterface mBase;

    @Override
    public IInterface wrapper(IInterface contentProviderProxy, String appPkg) {
        mBase = contentProviderProxy;
        injectHook();
        return (IInterface) getProxyInvocation();
    }

    @Override
    protected Object getWho() {
        return mBase;
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {

    }

    @Override
    protected void onBindMethod() {

    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        if ("asBinder".equals(method.getName())) {
            return method.invoke(mBase, args);
        }
        
        String methodName = method.getName();

        if ("query".equals(methodName)) {
            PrivacyConfig privacy = PrivacyRuntime.policyOrNull();
            ProviderScopeFilter.Prepared prepared = ProviderScopeFilter.prepare(privacy, args);
            if (args != null) {
                Class<?> attributionSourceClass = BRAttributionSource.getRealClass();
                for (int i = 0; i < args.length; i++) {
                    Object arg = args[i];
                    if (arg != null && attributionSourceClass != null
                            && arg.getClass().getName().equals(attributionSourceClass.getName())) {
                        ContextCompat.fixAttributionSourceState(arg, BlackBoxCore.getHostUid());
                    }
                }
            }
            Object result;
            try {
                result = method.invoke(mBase, args);
            } catch (Throwable t) {
                Throwable cause = t.getCause() != null ? t.getCause() : t;
                if (cause instanceof SecurityException && privacy != null
                        && privacy.silentGrant) {
                    return ProviderScopeFilter.emptyResult(prepared);
                }
                throw cause;
            }
            if (result instanceof Cursor) {
                Cursor filtered = ProviderScopeFilter.apply(privacy, prepared, (Cursor) result);
                if (isSettingsAuthority(prepared.uri)) {
                    filtered = top.niunaijun.blackbox.privacy.SettingsSpoof.rewrite(filtered, privacy);
                }
                return filtered;
            }
            if (result == null && privacy != null && privacy.silentGrant) {
                return ProviderScopeFilter.emptyResult(prepared);
            }
            return result;
        }
        
        
        
        if ("openFile".equals(methodName) || "openAssetFile".equals(methodName)
                || "openTypedAssetFile".equals(methodName)) {
            Uri uri = findUri(args);
            if (uri != null && PrivacyRuntime.policy().storageScope
                    && "media".equals(uri.getAuthority())) {
                long id = mediaId(uri);
                if (id <= 0 || !top.niunaijun.blackbox.privacy.StorageScopeState.isAllowed(id)) {
                    throw new java.io.FileNotFoundException(
                            "Blocked by storage scope: " + uri);
                }
            }
            top.niunaijun.blackbox.utils.AttributionSourceUtils
                    .fixAttributionSourceInArgs(args);
            return method.invoke(mBase, args);
        }
        
        
        
        if ("call".equals(methodName)) {
            
            if (args != null) {
                Class<?> attributionSourceClass = BRAttributionSource.getRealClass();
                for (int i = 0; i < args.length; i++) {
                    Object arg = args[i];
                    
                    if (arg != null && attributionSourceClass != null && 
                            arg.getClass().getName().equals(attributionSourceClass.getName())) {
                        ContextCompat.fixAttributionSourceState(arg, BlackBoxCore.getHostUid());
                    }
                }
            }
            return method.invoke(mBase, args);
        }
        
        
        if (args != null && args.length > 0) {
            Object arg = args[0];
            if (arg instanceof String) {
                String authority = (String) arg;
                
                if (!isSystemProviderAuthority(authority)) {
                    args[0] = BlackBoxCore.getHostPkg();
                }
            } else if (arg != null) {
                Class<?> attrSourceClass = BRAttributionSource.getRealClass();
                
                if (attrSourceClass != null && arg.getClass().getName().equals(attrSourceClass.getName())) {
                    ContextCompat.fixAttributionSourceState(arg, BlackBoxCore.getHostUid());
                }
            }
        }
        return method.invoke(mBase, args);
    }

    private static Uri findUri(Object[] args) {
        if (args == null) return null;
        for (Object arg : args) {
            if (arg instanceof Uri) return (Uri) arg;
        }
        return null;
    }

    private static long mediaId(Uri uri) {
        try {
            String segment = uri.getLastPathSegment();
            if (segment == null) return -1;
            return Long.parseLong(segment);
        } catch (Throwable t) {
            return -1;
        }
    }

    private static boolean isSettingsAuthority(android.net.Uri uri) {
        if (uri == null) return false;
        String authority = uri.getAuthority();
        return "settings".equals(authority) || "settings_secure".equals(authority)
                || "settings_system".equals(authority) || "settings_global".equals(authority);
    }

    private boolean isSystemProviderAuthority(String authority) {
        if (authority == null) return false;
        
        return authority.equals("settings") || 
               authority.equals("media") || 
               authority.equals("downloads") || 
               authority.equals("contacts") || 
               authority.equals("call_log") || 
               authority.equals("telephony") || 
               authority.equals("calendar") || 
               authority.equals("browser") || 
               authority.equals("user_dictionary") || 
               authority.equals("applications") ||
               authority.startsWith("com.android.") ||
               authority.startsWith("android.");
    }
}
