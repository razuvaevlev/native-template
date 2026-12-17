package org.example;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;

public final class Native {
    private static final Map<Class<?>, ValueLayout> PRIMITIVE_LAYOUTS = Map.of(
            int.class, ValueLayout.JAVA_INT,
            long.class, ValueLayout.JAVA_LONG,
            float.class, ValueLayout.JAVA_FLOAT,
            double.class, ValueLayout.JAVA_DOUBLE);

    private Native() {
    }

    public static <T> T load(String library, Class<T> api) {
        if (!api.isInterface()) {
            throw new IllegalArgumentException("Expected an interface, got " + api.getTypeName());
        }

        SymbolLookup lookup;
        try {
            lookup = SymbolLookup.libraryLookup(library, Arena.ofAuto());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Cannot load native library '" + library + "'", e);
        }

        var linker = Linker.nativeLinker();
        var functions = new HashMap<Method, BoundFunction>();
        for (Method method : api.getMethods()) {
            if (Modifier.isAbstract(method.getModifiers()) && !isObjectMethod(method)) {
                functions.put(method, bind(linker, lookup, library, method));
            }
        }

        return api.cast(Proxy.newProxyInstance(api.getClassLoader(), new Class<?>[] { api },
                (proxy, method, args) -> {
                    if (method.getDeclaringClass() == Object.class) {
                        return switch (method.getName()) {
                            case "equals" -> proxy == args[0];
                            case "hashCode" -> System.identityHashCode(proxy);
                            case "toString" -> api.getName() + "[" + library + "]";
                            default -> throw new AssertionError(method);
                        };
                    }
                    if (method.isDefault()) {
                        return InvocationHandler.invokeDefault(proxy, method, args);
                    }
                    return functions.get(method).invoke(args);
                }));
    }

    private static boolean isObjectMethod(Method method) {
        return switch (method.getName()) {
            case "hashCode", "toString" -> method.getParameterCount() == 0;
            case "equals" -> method.getParameterCount() == 1 && method.getParameterTypes()[0] == Object.class;
            default -> false;
        };
    }

    private static BoundFunction bind(Linker linker, SymbolLookup lookup, String library, Method method) {
        var parameterTypes = method.getParameterTypes();
        var parameterLayouts = new MemoryLayout[parameterTypes.length];
        Class<?>[] stringParameterTypes = null;
        for (int i = 0; i < parameterTypes.length; i++) {
            if (parameterTypes[i] == String.class) {
                parameterLayouts[i] = ValueLayout.ADDRESS;
                stringParameterTypes = parameterTypes;
            } else {
                parameterLayouts[i] = primitiveLayout(parameterTypes[i], method, i);
            }
        }

        var returnType = method.getReturnType();
        var descriptor = returnType == void.class
                ? FunctionDescriptor.ofVoid(parameterLayouts)
                : FunctionDescriptor.of(primitiveLayout(returnType, method, -1), parameterLayouts);
        var annotation = method.getAnnotation(NativeName.class);
        var name = annotation == null ? method.getName() : annotation.value();
        var address = lookup.find(name).orElseThrow(() -> new IllegalArgumentException(
                "Native symbol '" + name + "' not found in '" + library + "' for " + method));
        return new BoundFunction(linker.downcallHandle(address, descriptor), stringParameterTypes);
    }

    private static ValueLayout primitiveLayout(Class<?> type, Method method, int index) {
        var layout = PRIMITIVE_LAYOUTS.get(type);
        if (layout == null) {
            String position = index < 0 ? "return" : "parameter " + (index + 1);
            throw new IllegalArgumentException(
                    "Unsupported " + position + " type " + type.getTypeName() + " in " + method);
        }
        return layout;
    }

    private record BoundFunction(MethodHandle handle, Class<?>[] stringParameterTypes) {
        Object invoke(Object[] args) throws Throwable {
            if (stringParameterTypes == null) {
                return handle.invokeWithArguments(args);
            }
            try (var arena = Arena.ofConfined()) {
                for (int i = 0; i < args.length; i++) {
                    if (stringParameterTypes[i] == String.class) {
                        args[i] = encodeString((String) args[i], i, arena);
                    }
                }
                return handle.invokeWithArguments(args);
            }
        }

        private static MemorySegment encodeString(String text, int index, Arena arena) {
            if (text == null) {
                throw new IllegalArgumentException("String argument " + (index + 1) + " must not be null");
            }
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                if (c == 0 || c > 0x7f) {
                    throw new IllegalArgumentException(
                            "String argument " + (index + 1) + " must be ASCII without NUL characters");
                }
            }
            return arena.allocateFrom(text);
        }
    }
}
