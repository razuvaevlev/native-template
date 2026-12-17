package org.example;

public class Main {
    interface ExampleLibrary {
        double calculate(int a, double b, float c);
    }

    public static void main(String[] args) {
        String library = System.getProperty("example.library");
        System.out.println("Тестовая библиотека: " + library);

        var example = Native.load(library, ExampleLibrary.class);
        System.out.println("calculate(2, 3.5, 4.0f) = " + example.calculate(2, 3.5, 4.0f));
    }
}
