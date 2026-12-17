package org.example;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NativeTest {
    private static final String EXAMPLE = System.getProperty("example.library");
    private static final boolean MAC = System.getProperty("os.name").startsWith("Mac");
    private static final String LIB_C = MAC ? "/usr/lib/libSystem.B.dylib" : "libc.so.6";
    private static final String LIB_M = MAC ? LIB_C : "libm.so.6";

    interface Calculations {
        double calculate(int a, double b, float c);
    }

    interface Example extends Calculations {
        long identity64(long value);

        float half(float value);

        @NativeName("store_value")
        void storeValue(int value);

        @NativeName("read_value")
        int readValue();

        @NativeName("ascii_length")
        long length(String text);

        default double withUnitScale(int a, double b) {
            return calculate(a, b, 1.0f);
        }

        @Override
        boolean equals(Object other);
    }

    interface StandardLibrary {
        int abs(int value);

        @NativeName("getpid")
        int processId();

        int strcmp(String left, String right);
    }

    interface MathLibrary {
        @NativeName("sqrt")
        double squareRoot(double value);
    }

    interface MissingSymbol {
        @NativeName("native_lab_missing_symbol")
        int missing();
    }

    interface BoxedParameter {
        @NativeName("identity64")
        long identity(Long value);
    }

    interface StringResult {
        @NativeName("ascii_length")
        String length(String text);
    }

    @Test
    void callsMultipleLibrariesAndReusesBindings() {
        var example = Native.load(EXAMPLE, Example.class);
        var libc = Native.load(LIB_C, StandardLibrary.class);
        var math = Native.load(LIB_M, MathLibrary.class);

        assertEquals(16.0, example.calculate(2, 3.5, 4.0f));
        assertEquals(42, libc.abs(-42));
        assertEquals(4.0, math.squareRoot(16));
        assertEquals(ProcessHandle.current().pid(), libc.processId());
        assertEquals(2.0, example.calculate(5, -2.0, 1.5f));
        assertEquals(7, libc.abs(-7));
        assertEquals(9.0, math.squareRoot(81));
    }

    @Test
    void preservesPrimitiveValuesAndNativeState() {
        var example = Native.load(EXAMPLE, Example.class);

        assertEquals(5_000_000_000L, example.identity64(5_000_000_000L));
        assertEquals(Long.MIN_VALUE, example.identity64(Long.MIN_VALUE));
        assertEquals(-1.25f, example.half(-2.5f));
        example.storeValue(-17);
        assertEquals(-17, example.readValue());
        example.storeValue(42);
        assertEquals(42, example.readValue());
    }

    @Test
    void keepsDefaultMethodsAndObjectEqualityInJava() {
        var example = Native.load(EXAMPLE, Example.class);

        assertEquals(5.5, example.withUnitScale(2, 3.5));
        assertTrue(example.equals(example));
        assertFalse(example.equals(Native.load(EXAMPLE, Example.class)));
    }

    @Test
    void passesAsciiStringsAsTerminatedPointers() {
        var example = Native.load(EXAMPLE, Example.class);
        var libc = Native.load(LIB_C, StandardLibrary.class);

        assertEquals(5L, example.length("Hello"));
        assertEquals(0L, example.length(""));
        assertEquals(0, libc.strcmp("Hello", "Hello"));
        assertTrue(libc.strcmp("Hello", "Hell") > 0);
    }

    @Test
    void rejectsNulNonAsciiAndNullStrings() {
        var example = Native.load(EXAMPLE, Example.class);

        assertThrows(IllegalArgumentException.class, () -> example.length("a\0b"));
        assertThrows(IllegalArgumentException.class, () -> example.length("caf\u00e9"));
        assertThrows(IllegalArgumentException.class, () -> example.length(null));
    }

    @Test
    void reportsMissingAndInvalidLibraryFiles(@TempDir Path tempDir) throws IOException {
        var missing = tempDir.resolve(System.mapLibraryName("missing")).toString();
        var invalid = Files.writeString(tempDir.resolve(System.mapLibraryName("invalid")), "not a library").toString();

        for (String library : new String[]{missing, invalid}) {
            var error = assertThrows(IllegalArgumentException.class, () -> Native.load(library, Example.class));
            assertTrue(error.getMessage().contains(library), error::getMessage);
        }
    }

    @Test
    void reportsMissingSymbolAtLoadTime() {
        var error = assertThrows(IllegalArgumentException.class, () -> Native.load(EXAMPLE, MissingSymbol.class));
        assertTrue(error.getMessage().contains("native_lab_missing_symbol"), error::getMessage);
        assertTrue(error.getMessage().contains(EXAMPLE), error::getMessage);
    }

    @Test
    void rejectsUnsupportedParameterAndReturnTypesAtLoadTime() {
        var parameter = assertThrows(IllegalArgumentException.class, () -> Native.load(EXAMPLE, BoxedParameter.class));
        assertTrue(parameter.getMessage().contains("parameter 1 type java.lang.Long"), parameter::getMessage);
        var result = assertThrows(IllegalArgumentException.class, () -> Native.load(EXAMPLE, StringResult.class));
        assertTrue(result.getMessage().contains("return type java.lang.String"), result::getMessage);
    }

    @Test
    void rejectsNonInterfaceTypes() {
        var error = assertThrows(IllegalArgumentException.class, () -> Native.load(EXAMPLE, String.class));
        assertTrue(error.getMessage().contains("interface"), error::getMessage);
    }
}
