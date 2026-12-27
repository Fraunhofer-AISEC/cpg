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

/* Tests the read side of variable-vs-literal array indexing:
 * - A variable-indexed read (data[i]) overapproximates to the base and finds a
 *   variable-indexed write (data[j] = 42) stored there.
 * - A literal-indexed read (data[1]) where nothing was written to offset 1 stays
 *   precise and does NOT find the variable-indexed write. */

void var_index_read_finds_write() {
    int data[10];
    int i, j;
    i = 2;
    j = 3;
    data[j] = 42;
    int x = data[i];
}

void lit_index_read_no_edge() {
    int data[10];
    int j;
    j = 3;
    data[j] = 42;
    int x = data[1];
}
