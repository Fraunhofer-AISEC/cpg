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
package de.fraunhofer.aisec.cpg.passes

import de.fraunhofer.aisec.cpg.TranslationResult
import de.fraunhofer.aisec.cpg.graph.Node
import de.fraunhofer.aisec.cpg.helpers.identitySetOf
import java.util.Collections

/**
 * The dirty marks of one execution of a pass that schedules its own next execution, see
 * [TranslationResult.passExecutionMarks].
 *
 * Such a pass cannot simply call [TranslationResult.markDirty] for itself while it runs: after the
 * execution, the marks it processed have to be removed, but the ones it set have to stay to
 * schedule the next execution. The pass driver applies both after [Pass.finalCleanup].
 */
class PassExecutionMarks
internal constructor(
    /** The nodes that were dirty for the pass when the execution started. */
    internal val processed: Set<Node>
) {
    /** The nodes to mark dirty for the pass after the execution. */
    internal val toMarkDirty: MutableSet<Node> = Collections.synchronizedSet(identitySetOf())

    /** Marks [node] dirty for the pass once the current execution has finished. */
    fun markDirtyAfterwards(node: Node) {
        toMarkDirty += node
    }
}
