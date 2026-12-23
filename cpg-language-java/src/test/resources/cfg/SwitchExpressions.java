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
 *
 *                    $$$$$$\  $$$$$$$\   $$$$$$\
 *                   $$  __$$\ $$  __$$\ $$  __$$\
 *                   $$ /  \__|$$ |  $$ |$$ /  \__|
 *                   $$ |      $$$$$$$  |$$ |$$$$\
 *                   $$ |      $$  ____/ $$ |\_$$ |
 *                   $$ |  $$\ $$ |      $$ |  $$ |
 *                   \$$$$$   |$$ |      \$$$$$   |
 *                    \______/ \__|       \______/
 *
 */
class SwitchExpressions {
    static int decode(int operation, int value) {
        return switch (operation) {
            case 1 -> Integer.rotateLeft(value, 3);
            case 2 -> Integer.reverse(value);
            case 3 -> Integer.bitCount(value);
            default -> value;
        };
    }

    static void run(Integer x) {
        switch (x) {
            case 1 -> run(2);
            case 2 -> { run(3); }
            case null, default -> throw new IllegalArgumentException();
        }
    }

    static int decodeWithYield(int operation, int value) {
        return switch (operation) {
            case 1, 2:
                while (true) {
                    yield Integer.reverse(value);
                }
            default:
                throw new IllegalArgumentException();
        };
    }

    enum Color {
        RED,
        GREEN
    }

    static int exhaustiveEnum(Color color) {
        int result =
                switch (color) {
                    case RED -> 1;
                    case GREEN -> 2;
                };
        return result;
    }
}
