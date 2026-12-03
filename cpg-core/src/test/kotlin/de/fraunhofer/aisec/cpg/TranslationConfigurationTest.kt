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
package de.fraunhofer.aisec.cpg

import de.fraunhofer.aisec.cpg.frontends.Language
import de.fraunhofer.aisec.cpg.frontends.TestLanguage
import de.fraunhofer.aisec.cpg.frontends.TestLanguageFrontend
import de.fraunhofer.aisec.cpg.passes.ControlFlowSensitiveDFGPass
import de.fraunhofer.aisec.cpg.passes.PointsToPass
import de.fraunhofer.aisec.cpg.passes.configuration.RegisterExtraPass
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TranslationConfigurationTest {
    @Test
    fun testDisablePointsToAnalysisAfterDefaultPasses() {
        val config =
            TranslationConfiguration.builder().defaultPasses().disablePointsToAnalysis().build()

        assertFalse(PointsToPass::class in config.flatRegisteredPasses)
        assertTrue(ControlFlowSensitiveDFGPass::class in config.flatRegisteredPasses)
    }

    @Test
    fun testEnablePointsToAnalysisAfterDisableWins() {
        val config =
            TranslationConfiguration.builder()
                .defaultPasses()
                .disablePointsToAnalysis()
                .enablePointsToAnalysis()
                .build()

        assertTrue(PointsToPass::class in config.flatRegisteredPasses)
        assertFalse(ControlFlowSensitiveDFGPass::class in config.flatRegisteredPasses)
    }

    @Test
    fun testRegisterAndDisablePointsToAnalysisThrows() {
        val builder =
            TranslationConfiguration.builder()
                .registerPass<PointsToPass>()
                .disablePointsToAnalysis()

        assertFailsWith<ConfigurationException> { builder.build() }
    }

    @Test
    fun testPointsToPassFromFrontendAndDisableThrows() {
        val builder =
            TranslationConfiguration.builder()
                .registerLanguage<PointsToTestLanguage>()
                .defaultPasses()
                .disablePointsToAnalysis()

        assertFailsWith<ConfigurationException> { builder.build() }
    }
}

@RegisterExtraPass(PointsToPass::class)
class PointsToTestFrontend(ctx: TranslationContext, language: Language<TestLanguageFrontend>) :
    TestLanguageFrontend(ctx, language)

class PointsToTestLanguage : TestLanguage() {
    override val frontend: KClass<out TestLanguageFrontend> = PointsToTestFrontend::class
}
