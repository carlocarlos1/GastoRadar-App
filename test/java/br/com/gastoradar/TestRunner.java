package br.com.gastoradar;

import java.lang.reflect.Method;

/** Minimal test runner: executes public no-arg methods whose name starts with "test". */
public class TestRunner {
    public static void main(String[] args) throws Exception {
        int passed = 0, failed = 0;
        for (String className : args) {
            Class<?> clazz = Class.forName(className);
            Object instance = clazz.getDeclaredConstructor().newInstance();
            for (Method m : clazz.getDeclaredMethods()) {
                if (m.getParameterCount() == 0 && m.getName().startsWith("test")) {
                    try {
                        m.setAccessible(true);
                        m.invoke(instance);
                        System.out.println("  PASS " + clazz.getSimpleName() + "." + m.getName());
                        passed++;
                    } catch (Exception e) {
                        System.out.println("  FAIL " + clazz.getSimpleName() + "." + m.getName() + ": " + e.getCause());
                        failed++;
                    }
                }
            }
        }
        System.out.println("\n=== Result: " + passed + " passed, " + failed + " failed ===");
        if (failed > 0) System.exit(1);
    }
}
