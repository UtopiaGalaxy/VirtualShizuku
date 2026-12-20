package dev.injectadb.virtualshizuku.android.binder;

import android.os.Parcel;
import android.os.Parcelable;
import android.os.IBinder;
import android.os.IInterface;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

/**
 * Minimal AIDL wire codec used by the transactRemote proxy handler.
 *
 * <p>It deliberately supports only a small set of types. Anything else is
 * reported through {@link UnsupportedTypeException} before the caller touches
 * the reply Parcel, so unsupported framework methods fail closed.</p>
 */
public final class AidlParcelCodec {
    /** Marker for a method whose parameters or return type we cannot codec. */
    public static final class UnsupportedTypeException extends Exception {
        public UnsupportedTypeException(String message) {
            super(message);
        }
    }

    private AidlParcelCodec() {}

    public static boolean supports(Method method) {
        try {
            for (Class<?> type : method.getParameterTypes()) {
                if (!supportedType(type)) return false;
            }
            return supportedType(method.getReturnType());
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static Object[] readArguments(Parcel data, Method method, ClassLoader loader)
            throws Exception {
        Class<?>[] types = method.getParameterTypes();
        Object[] args = new Object[types.length];
        for (int i = 0; i < types.length; i++) {
            args[i] = readValue(data, types[i], loader);
        }
        return args;
    }

    /**
     * Writes a normal successful AIDL reply (exception marker + return value).
     * Callers should pass a temporary Parcel and append it only after this
     * method returns successfully.
     */
    public static void writeReply(Parcel reply, Method method, Object result)
            throws Exception {
        Class<?> returnType = method.getReturnType();
        reply.writeNoException();
        writeValue(reply, returnType, result, Parcelable.PARCELABLE_WRITE_RETURN_VALUE);
    }

    /** Writes an exception in the standard Binder reply form. */
    public static void writeException(Parcel reply, Throwable error) {
        reply.writeException(error instanceof Exception
                ? (Exception) error : new RuntimeException(error));
    }

    private static boolean supportedType(Class<?> type) {
        if (type == null || type == void.class || type.isPrimitive()) return true;
        if (type == String.class) return true;
        if (Parcelable.class.isAssignableFrom(type)) return true;
        // AIDL interface arguments (for example IApplicationThread or
        // IBinder results) are written as strong binders. We only need to
        // consume them when routing a transaction; handlers that need the
        // binder receive null unless the exact IBinder type is requested.
        if (IBinder.class.isAssignableFrom(type)
                || IInterface.class.isAssignableFrom(type)) return true;
        if (type.isArray()) {
            Class<?> component = type.getComponentType();
            if (component.isPrimitive()) return true;
            if (component == String.class) return true;
            return Parcelable.class.isAssignableFrom(component);
        }
        return false;
    }

    private static Object readValue(Parcel data, Class<?> type, ClassLoader loader)
            throws Exception {
        if (type == int.class || type == Integer.class) return data.readInt();
        if (type == long.class || type == Long.class) return data.readLong();
        if (type == boolean.class || type == Boolean.class) return data.readInt() != 0;
        if (type == float.class || type == Float.class) return data.readFloat();
        if (type == double.class || type == Double.class) return data.readDouble();
        if (type == byte.class || type == Byte.class) return (byte) data.readInt();
        if (type == short.class || type == Short.class) return (short) data.readInt();
        if (type == char.class || type == Character.class) return (char) data.readInt();
        if (type == String.class) return data.readString();
        if (IBinder.class.isAssignableFrom(type)
                || IInterface.class.isAssignableFrom(type)) {
            IBinder binder = data.readStrongBinder();
            return type == IBinder.class ? binder : null;
        }
        if (Parcelable.class.isAssignableFrom(type)) {
            // AIDL writes Parcelable arguments with writeTypedObject: a
            // presence int followed by the Parcelable body, with no class
            // name. readTypedObject(CREATOR) is wire-identical; spelled out
            // here so the codec also works on API 23-28 runtimes.
            if (data.readInt() == 0) return null;
            return creator(type).createFromParcel(data);
        }
        if (type == int[].class) return data.createIntArray();
        if (type == long[].class) return data.createLongArray();
        if (type == boolean[].class) return data.createBooleanArray();
        if (type == byte[].class) return data.createByteArray();
        if (type == float[].class) return data.createFloatArray();
        if (type == double[].class) return data.createDoubleArray();
        if (type == String[].class) return data.createStringArray();
        if (type.isArray()) {
            Class<?> component = type.getComponentType();
            if (Parcelable.class.isAssignableFrom(component)) {
                Parcelable.Creator<?> creator = creator(component);
                return data.createTypedArray(creator);
            }
        }
        throw new UnsupportedTypeException("unsupported AIDL argument type " + type.getName());
    }

    private static void writeValue(Parcel reply, Class<?> type, Object result, int flags)
            throws Exception {
        if (type == void.class) return;
        if (type == int.class || type == Integer.class) {
            reply.writeInt(result != null ? (Integer) result : 0);
            return;
        }
        if (type == long.class || type == Long.class) {
            reply.writeLong(result != null ? (Long) result : 0L);
            return;
        }
        if (type == boolean.class || type == Boolean.class) {
            reply.writeInt(Boolean.TRUE.equals(result) ? 1 : 0);
            return;
        }
        if (type == float.class || type == Float.class) {
            reply.writeFloat(result != null ? (Float) result : 0f);
            return;
        }
        if (type == double.class || type == Double.class) {
            reply.writeDouble(result != null ? (Double) result : 0d);
            return;
        }
        if (type == byte.class || type == Byte.class) {
            reply.writeInt(result != null ? (Byte) result : 0);
            return;
        }
        if (type == short.class || type == Short.class) {
            reply.writeInt(result != null ? (Short) result : 0);
            return;
        }
        if (type == char.class || type == Character.class) {
            reply.writeInt(result != null ? (Character) result : 0);
            return;
        }
        if (type == String.class) {
            reply.writeString((String) result);
            return;
        }
        if (Parcelable.class.isAssignableFrom(type)) {
            // Match AIDL writeTypedObject(result, flags): presence int and
            // the Parcelable body only. writeParcelable writes the class name
            // too, which AIDL proxies cannot read.
            if (result == null) {
                reply.writeInt(0);
            } else {
                reply.writeInt(1);
                ((Parcelable) result).writeToParcel(reply, flags);
            }
            return;
        }
        if (type == int[].class) { reply.writeIntArray((int[]) result); return; }
        if (type == long[].class) { reply.writeLongArray((long[]) result); return; }
        if (type == boolean[].class) { reply.writeBooleanArray((boolean[]) result); return; }
        if (type == byte[].class) { reply.writeByteArray((byte[]) result); return; }
        if (type == float[].class) { reply.writeFloatArray((float[]) result); return; }
        if (type == double[].class) { reply.writeDoubleArray((double[]) result); return; }
        if (type == String[].class) { reply.writeStringArray((String[]) result); return; }
        if (type.isArray() && Parcelable.class.isAssignableFrom(type.getComponentType())) {
            reply.writeTypedArray((Parcelable[]) result, flags);
            return;
        }
        throw new UnsupportedTypeException("unsupported AIDL return type " + type.getName());
    }

    private static Parcelable.Creator<?> creator(Class<?> parcelableClass) throws Exception {
        Field field;
        try {
            field = parcelableClass.getField("CREATOR");
        } catch (NoSuchFieldException e) {
            field = parcelableClass.getDeclaredField("CREATOR");
        }
        if (!Modifier.isStatic(field.getModifiers())) {
            throw new UnsupportedTypeException(
                    "CREATOR is not static on " + parcelableClass.getName());
        }
        field.setAccessible(true);
        Object value = field.get(null);
        if (!(value instanceof Parcelable.Creator)) {
            throw new UnsupportedTypeException(
                    "CREATOR has unexpected type on " + parcelableClass.getName());
        }
        return (Parcelable.Creator<?>) value;
    }
}
