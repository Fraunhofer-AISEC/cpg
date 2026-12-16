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
package de.fraunhofer.aisec.cpg.frontends.cxx

import de.fraunhofer.aisec.cpg.frontends.FrontendConfiguration
import de.fraunhofer.aisec.cpg.graph.FrontendProvider
import de.fraunhofer.aisec.cpg.graph.declarations.Function

/**
 * Configuration of the [CXXLanguageFrontend], registered with
 * `TranslationConfiguration.Builder.configureFrontend(CXXLanguageFrontend::class, ...)`.
 *
 * @param skipBody Decides for a function definition whether its body is skipped. The function is
 *   called with the [Function] after its name, type, parameters and location are set, so these can
 *   be used for the decision. A skipped function keeps everything but its body. By default, all
 *   bodies are parsed.
 */
open class CXXFrontendConfiguration(private val skipBody: (Function) -> Boolean = { false }) :
    FrontendConfiguration<CXXLanguageFrontend>() {
    context(provider: FrontendProvider<CXXLanguageFrontend>)
    override fun doNotParseBody(node: Function): Boolean {
        return skipBody(node)
    }
}
