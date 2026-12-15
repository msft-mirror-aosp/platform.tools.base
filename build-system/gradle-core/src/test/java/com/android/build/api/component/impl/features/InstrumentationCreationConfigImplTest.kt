/*
 * Copyright (C) 2026 The Android Open Source Project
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

package com.android.build.api.component.impl.features

import com.android.build.api.instrumentation.AsmClassVisitorFactory
import com.android.build.api.instrumentation.ClassContext
import com.android.build.api.instrumentation.ClassData
import com.android.build.api.instrumentation.InstrumentationParameters
import com.android.build.api.instrumentation.InstrumentationScope
import com.android.build.gradle.internal.component.ComponentCreationConfig
import com.android.build.gradle.internal.component.DeviceTestCreationConfig
import com.android.build.gradle.internal.component.HostTestCreationConfig
import com.android.build.gradle.internal.component.KmpComponentCreationConfig
import com.android.build.gradle.internal.component.KmpCreationConfig
import com.android.build.gradle.internal.component.LibraryCreationConfig
import com.android.build.gradle.internal.component.TestFixturesCreationConfig
import com.android.build.gradle.internal.services.createTaskCreationServices
import com.android.build.gradle.internal.services.createVariantPropertiesApiServices
import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.objectweb.asm.ClassVisitor

class InstrumentationCreationConfigImplTest {

  private abstract class NoOpVisitorFactory : AsmClassVisitorFactory<InstrumentationParameters.None> {
    override fun createClassVisitor(classContext: ClassContext, nextClassVisitor: ClassVisitor): ClassVisitor = nextClassVisitor

    override fun isInstrumentable(classData: ClassData): Boolean = true
  }

  private fun createInstrumentationConfig(component: ComponentCreationConfig): InstrumentationCreationConfigImpl {
    return InstrumentationCreationConfigImpl(component, createVariantPropertiesApiServices())
  }

  private inline fun <reified T : ComponentCreationConfig> mockComponent(): T {
    val taskServices = createTaskCreationServices()
    return mock { on { services } doReturn taskServices }
  }

  @Test
  fun kmpMainVariantRejectsAllScope() {
    val config = createInstrumentationConfig(mockComponent<KmpCreationConfig>())

    val exception =
      assertThrows(RuntimeException::class.java) {
        config.instrumentation.transformClassesWith(NoOpVisitorFactory::class.java, InstrumentationScope.ALL) {}
      }

    assertThat(exception)
      .hasMessageThat()
      .isEqualTo(
        "Can't register ${NoOpVisitorFactory::class.java.name} to instrument library dependencies.\n" +
          "Instrumenting library dependencies will have no effect on library consumers, move the dependencies instrumentation to be done in the consuming app or test component."
      )
  }

  @Test
  fun libraryVariantRejectsAllScope() {
    val config = createInstrumentationConfig(mockComponent<LibraryCreationConfig>())

    val exception =
      assertThrows(RuntimeException::class.java) {
        config.instrumentation.transformClassesWith(NoOpVisitorFactory::class.java, InstrumentationScope.ALL) {}
      }

    assertThat(exception)
      .hasMessageThat()
      .isEqualTo(
        "Can't register ${NoOpVisitorFactory::class.java.name} to instrument library dependencies.\n" +
          "Instrumenting library dependencies will have no effect on library consumers, move the dependencies instrumentation to be done in the consuming app or test component."
      )
  }

  @Test
  fun kmpMainVariantAllowsProjectScope() {
    val config = createInstrumentationConfig(mockComponent<KmpCreationConfig>())

    config.instrumentation.transformClassesWith(NoOpVisitorFactory::class.java, InstrumentationScope.PROJECT) {}
  }

  @Test
  fun hostTestDeviceTestAndTestFixturesAllowAllScope() {
    createInstrumentationConfig(mockComponent<HostTestCreationConfig>()).instrumentation.transformClassesWith(
      NoOpVisitorFactory::class.java,
      InstrumentationScope.ALL,
    ) {}

    createInstrumentationConfig(mockComponent<DeviceTestCreationConfig>()).instrumentation.transformClassesWith(
      NoOpVisitorFactory::class.java,
      InstrumentationScope.ALL,
    ) {}

    createInstrumentationConfig(mockComponent<TestFixturesCreationConfig>()).instrumentation.transformClassesWith(
      NoOpVisitorFactory::class.java,
      InstrumentationScope.ALL,
    ) {}

    val taskServices = createTaskCreationServices()
    val kmpHostTestMock =
      mock<KmpComponentCreationConfig>(extraInterfaces = arrayOf(HostTestCreationConfig::class)) { on { services } doReturn taskServices }
    createInstrumentationConfig(kmpHostTestMock).instrumentation.transformClassesWith(
      NoOpVisitorFactory::class.java,
      InstrumentationScope.ALL,
    ) {}

    val kmpDeviceTestMock =
      mock<KmpComponentCreationConfig>(extraInterfaces = arrayOf(DeviceTestCreationConfig::class)) { on { services } doReturn taskServices }
    createInstrumentationConfig(kmpDeviceTestMock).instrumentation.transformClassesWith(
      NoOpVisitorFactory::class.java,
      InstrumentationScope.ALL,
    ) {}
  }
}
