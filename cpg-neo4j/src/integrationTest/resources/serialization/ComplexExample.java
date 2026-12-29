package serialization;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * A complex, self-contained Java example exercising many language constructs: fields, static
 * fields, constructors, method overloading, inner classes, loops (for, while, for-each),
 * conditionals (if/else, switch), try/catch/finally, arrays, generics, lambda expressions, and
 * string concatenation. Used by the serialization round-trip integration test to verify that
 * nodes, edges, and derived properties survive a serialize → deserialize cycle.
 */
public class ComplexExample {

    private static final int MAX_RETRIES = 3;
    private String name;
    private List<String> items;

    public ComplexExample(String name) {
        this.name = name;
        this.items = new ArrayList<>();
    }

    public void addItem(String item) {
        if (item != null && !item.isEmpty()) {
            items.add(item.toUpperCase());
        }
    }

    public String process(int mode) {
        String result = "";
        switch (mode) {
            case 0:
                result = "default";
                break;
            case 1:
                for (int i = 0; i < MAX_RETRIES; i++) {
                    result += "retry" + i;
                }
                break;
            case 2:
                for (String item : items) {
                    result += item;
                }
                break;
            default:
                result = "unknown";
        }
        return result;
    }

    public int safeDivide(int a, int b) {
        int retry = 0;
        while (retry < MAX_RETRIES) {
            try {
                return a / b;
            } catch (ArithmeticException e) {
                retry++;
            } finally {
                System.out.println("attempt " + retry);
            }
        }
        return 0;
    }

    public List<String> filterPositive(Map<String, Integer> map) {
        List<String> positive = new ArrayList<>();
        map.forEach((key, value) -> {
            if (value > 0) {
                positive.add(key);
            }
        });
        return positive;
    }

    public static class Inner {
        private int value;

        public Inner(int value) {
            this.value = value;
        }

        public int getValue() {
            return value;
        }
    }

    public static void main(String[] args) {
        ComplexExample example = new ComplexExample("test");
        example.addItem("hello");
        example.addItem("world");
        String processed = example.process(1);
        int divided = example.safeDivide(10, 2);

        Inner inner = new Inner(42);
        int v = inner.getValue();

        System.out.println(processed + divided + v);
    }
}
