package top.niunaijun.blackbox.privacy;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorManager;
import android.util.Log;
import android.util.SparseArray;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * Sensor permission for virtual apps.
 *
 * <p>SensorManager instances are created by the framework and cached per Context. Instead of
 * hooking native sensor calls (which differs on every OEM ROM), the sensor lists and the per-type
 * cache of the live instance are emptied before the virtual application sees them. The app keeps a
 * working SensorManager object, but {@code getSensorList()}/{@code getDefaultSensor()} return
 * nothing, so it cannot open a sensor or build a hardware fingerprint from it.</p>
 *
 * <p>The field names differ between AOSP versions and OEM ROMs (for example Android 10 uses
 * {@code mFullSensorsList} + {@code mSensorListByType}, while other versions expose
 * {@code mFullSensorList}); all known names are handled.</p>
 */
public final class SensorScope {

    private static final String TAG = "SensorScope";
    private static boolean sLoggedUnsupported;

    private SensorScope() {
    }

    public static void applyToContext(Context context) {
        if (context == null) return;
        try {
            Object service = context.getSystemService(Context.SENSOR_SERVICE);
            if (service instanceof SensorManager) {
                emptySensorLists((SensorManager) service);
            }
        } catch (Throwable ignored) {
        }
        patchImpl(context);
        try {
            Context base = context;
            while (base instanceof android.content.ContextWrapper) {
                base = ((android.content.ContextWrapper) base).getBaseContext();
                if (base != null) {
                    Object service = base.getSystemService(Context.SENSOR_SERVICE);
                    if (service instanceof SensorManager) {
                        emptySensorLists((SensorManager) service);
                    }
                    patchImpl(base);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void patchImpl(Object contextImpl) {
        if (contextImpl == null) return;
        String name = contextImpl.getClass().getName();
        if (!name.equals("android.app.ContextImpl")) {
            return;
        }
        try {
            Field cacheField = findField(contextImpl.getClass(), "mServiceCache");
            if (cacheField == null) {
                logUnsupported("mServiceCache not found on " + name);
                return;
            }
            cacheField.setAccessible(true);
            Object value = cacheField.get(contextImpl);
            if (!(value instanceof Object[])) {
                return;
            }
            Object[] cache = (Object[]) value;
            for (Object service : cache) {
                if (service instanceof SensorManager) {
                    emptySensorLists((SensorManager) service);
                }
            }
        } catch (Throwable t) {
            logUnsupported("Unable to patch sensor cache: " + t.getMessage());
        }
    }

    public static void emptySensorLists(SensorManager manager) {
        if (manager == null) return;
        List<Sensor> empty = new ArrayList<>();
        // SensorManager (AOSP Android 10+)
        clearContainerField(manager, "mSensorListByType");
        // SystemSensorManager
        setListField(manager, "mFullSensorsList", empty);
        setListField(manager, "mFullDynamicSensorsList", empty);
        // If the field is final on this ROM the replacement above may fail; clear the original
        // collections as a second line of defence.
        clearContainerField(manager, "mFullSensorsList");
        clearContainerField(manager, "mFullDynamicSensorsList");
        clearContainerField(manager, "mHandleToSensor");
        clearContainerField(manager, "mSensorListeners");
        clearContainerField(manager, "mTriggerListeners");
        setBooleanField(manager, "mDynamicSensorListDirty", false);
        // Older/other implementations.
        setListField(manager, "mSensorList", empty);
        setListField(manager, "mFullSensorList", empty);
        setListField(manager, "mDynamicSensorList", empty);
        clearContainerField(manager, "mSensorList");
        clearContainerField(manager, "mFullSensorList");
        clearContainerField(manager, "mDynamicSensorList");
    }

    private static <T> void setListField(Object target, String name, List<T> value) {
        try {
            Field field = findField(target.getClass(), name);
            if (field == null) return;
            field.setAccessible(true);
            Class<?> type = field.getType();
            if (!List.class.isAssignableFrom(type)) return;
            try {
                field.set(target, value);
            } catch (Throwable ignored) {
                removeFinal(field);
                try {
                    field.set(target, value);
                } catch (Throwable ignoredAgain) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void clearContainerField(Object target, String name) {
        try {
            Field field = findField(target.getClass(), name);
            if (field == null) return;
            field.setAccessible(true);
            Object value = field.get(target);
            if (value instanceof Map) {
                ((Map<?, ?>) value).clear();
            } else if (value instanceof Collection) {
                ((Collection<?>) value).clear();
            } else if (value instanceof SparseArray) {
                ((SparseArray<?>) value).clear();
            }
        } catch (Throwable ignored) {
        }
    }

    private static void setBooleanField(Object target, String name, boolean value) {
        try {
            Field field = findField(target.getClass(), name);
            if (field == null || field.getType() != boolean.class) return;
            field.setAccessible(true);
            try {
                field.setBoolean(target, value);
            } catch (Throwable ignored) {
                removeFinal(field);
                try {
                    field.setBoolean(target, value);
                } catch (Throwable ignoredAgain) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void removeFinal(Field field) {
        try {
            Field modifiers = Field.class.getDeclaredField("modifiers");
            modifiers.setAccessible(true);
            modifiers.setInt(field, field.getModifiers() & ~Modifier.FINAL);
        } catch (Throwable ignored) {
        }
    }

    private static Field findField(Class<?> clazz, String name) {
        Class<?> current = clazz;
        while (current != null) {
            try {
                Field field = current.getDeclaredField(name);
                field.setAccessible(true);
                return field;
            } catch (NoSuchFieldException e) {
                current = current.getSuperclass();
            } catch (Throwable t) {
                return null;
            }
        }
        return null;
    }

    private static void logUnsupported(String message) {
        if (sLoggedUnsupported) return;
        sLoggedUnsupported = true;
        Log.w(TAG, message);
    }
}
