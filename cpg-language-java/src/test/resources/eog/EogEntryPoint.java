/*
 * Copyright (c) 2026, Fraunhofer AISEC. All rights reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
// Java source file exercising AST constructs whose startingPrevEOG / exitNextEOG
// methods were renamed (getStartingPrevEOG -> startingPrevEOG, getExitNextEOG -> exitNextEOG).
// Every method here is intentionally small so the EOG boundary of each construct is predictable.

class EogEntryPoint {

    int field;

    public int testIfElse(boolean cond) {
        int x = 0;
        if (cond) {
            x = 1;
        } else {
            x = 2;
        }
        return x;
    }

    public int testWhile(int n) {
        int sum = 0;
        int i = 0;
        while (i < n) {
            sum += i;
            i++;
        }
        return sum;
    }

    public int testFor(int n) {
        int sum = 0;
        for (int i = 0; i < n; i++) {
            sum += i;
        }
        return sum;
    }

    public int testForEach(int[] arr) {
        int sum = 0;
        for (int v : arr) {
            sum += v;
        }
        return sum;
    }

    public int testDoWhile(int n) {
        int sum = 0;
        int i = 0;
        do {
            sum += i;
            i++;
        } while (i < n);
        return sum;
    }

    public int testSwitch(int n) {
        int result;
        switch (n) {
            case 0:
                result = 10;
                break;
            case 1:
                result = 20;
                break;
            default:
                result = 30;
        }
        return result;
    }

    public int testTryCatch() {
        int x = 0;
        try {
            x = risky();
        } catch (Exception e) {
            x = -1;
        } finally {
            x = x + 1;
        }
        return x;
    }

    public int testSynchronized() {
        synchronized (this) {
            return field;
        }
    }

    public int testBreakContinue(int n) {
        int sum = 0;
        for (int i = 0; i < n; i++) {
            if (i % 2 == 0) {
                continue;
            }
            if (i > 10) {
                break;
            }
            sum += i;
        }
        return sum;
    }

    public int testThrow(int n) {
        if (n < 0) {
            throw new IllegalArgumentException("negative");
        }
        return n;
    }

    public int testConditional(boolean cond) {
        int x = cond ? 1 : 2;
        return x;
    }

    public int testBinaryAndUnary() {
        int a = 5;
        int b = -a;
        int c = a + b;
        return c;
    }

    public int testCast() {
        double d = 3.14;
        int i = (int) d;
        return i;
    }

    public int testCallAndMemberAccess() {
        EogEntryPoint obj = new EogEntryPoint();
        return obj.field;
    }

    public int testArrayAccess(int[] arr) {
        return arr[0];
    }

    public int testNewArray() {
        int[] arr = new int[]{1, 2, 3};
        return arr[0];
    }

    public int testAssignment() {
        int x;
        x = 42;
        return x;
    }

    public void testAssert(int x) {
        assert x > 0 : "x must be positive";
    }

    public enum Color {
        RED(0xFF0000),
        GREEN(0x00FF00),
        BLUE(0x0000FF);

        final int rgb;

        Color(int rgb) {
            this.rgb = rgb;
        }
    }

    public int testEnumConstant() {
        return Color.RED.rgb;
    }

    public int testArrayConstruction() {
        int[] a = new int[5];
        int[] b = new int[]{1, 2, 3};
        return a[0] + b[0];
    }

    public int testExpressionList() {
        int i = 0, j = 0;
        for (i = 0, j = 10; i < j; i++, j--) {
            if (i == j) {
                return i;
            }
        }
        return -1;
    }

    public void testLabel() {
        outer:
        for (int i = 0; i < 3; i++) {
            for (int j = 0; j < 3; j++) {
                if (j == 1) {
                    break outer;
                }
            }
        }
    }

    public int risky() {
        return 1;
    }
}
