/*
 * Copyright (c) 2024, Fraunhofer AISEC. All rights reserved.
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

/* Tests that a variable-indexed array write (data[i] = 42) overapproximates to the
 * base address, so any literal-element read can find it; and that a literal-indexed
 * write (data[1] = 42) stays precise and does not leak to other elements. */

void var_index_write() {
    int data[10];
    int i;
    i = 5;
    data[i] = 42;
    int x = data[0];
}

void lit_index_write() {
    int data[10];
    data[1] = 42;
    int x = data[1];
    int y = data[0];
}
