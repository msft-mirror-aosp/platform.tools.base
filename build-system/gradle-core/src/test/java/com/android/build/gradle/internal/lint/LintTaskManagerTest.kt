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

package com.android.build.gradle.internal.lint

import com.android.build.gradle.internal.component.ApplicationCreationConfig
import com.android.build.gradle.internal.component.LibraryCreationConfig
import com.android.build.gradle.internal.component.VariantCreationConfig
import com.android.build.gradle.internal.tasks.factory.GlobalTaskCreationConfig
import com.android.build.gradle.internal.tasks.factory.TaskCreationAction
import com.android.build.gradle.internal.tasks.factory.TaskFactory
import com.android.build.gradle.options.BooleanOption
import com.android.builder.core.ComponentType
import com.android.builder.core.ComponentTypeImpl
import com.android.utils.appendCapitalized
import com.google.common.truth.Truth.assertThat
import org.gradle.api.Action
import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.execution.TaskExecutionGraph
import org.gradle.api.tasks.TaskProvider
import org.junit.Test
import org.mockito.Answers.RETURNS_DEEP_STUBS
import org.mockito.Mockito
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.mockito.stubbing.Answer

/**
 * Unit tests for the lint-vital task graph listener registered by [LintTaskManager.createLintTasks].
 *
 * Uses mocks with `project.rootProject === project` (so task paths are `":<taskName>"`), `avoidTaskRegistration = false`, `isPerComponent =
 * false`, and [BooleanOption.LINT_REPORT_AGGREGATION] defaulting to `false`.
 */
class LintTaskManagerTest {

  @Test
  fun testLibraryVariantDoesNotRegisterTaskGraphListener() {
    val env = TestEnvironment(componentType = ComponentTypeImpl.LIBRARY)

    env.createLintTasks()

    // Library variants still register lint tasks (including lintVitalAnalyze), but no lint-vital report tasks.
    assertThat(env.registeredTasks).containsKey("lintRelease")
    env.assertNoLintVitalReportTasksRegistered()
    verifyNoInteractions(env.taskGraph)
  }

  @Test
  fun testDebuggableVariantDoesNotRegisterTaskGraphListener() {
    val env = TestEnvironment(debuggable = true)

    env.createLintTasks()

    assertThat(env.registeredTasks).containsKey("lintRelease")
    env.assertNoLintVitalReportTasksRegistered()
    verifyNoInteractions(env.taskGraph)
  }

  @Test
  fun testAggregationWithNoReportsDoesNotRegisterTaskGraphListener() {
    val env =
      TestEnvironment(
        lintReportAggregation = true,
        enableReportWithoutDependencies = false,
        enableReportWithDependencies = false,
      )

    env.createLintTasks()

    assertThat(env.registeredTasks).containsKey("lintVitalRelease")
    assertThat(env.registeredTasks).containsKey("lintVitalReportRelease")
    verifyNoInteractions(env.taskGraph)
  }

  @Test
  fun testGlobalLintTaskDisablesAllLintVitalTasks() {
    val env = TestEnvironment()
    env.createLintTasks()

    env.runTaskGraphListener(tasksInGraph = setOf(":lint"))

    verify(env.task("lintVitalReportRelease")).enabled = false
    verify(env.task("lintVitalRelease")).enabled = false
  }

  @Test
  fun testVariantLintReportTaskDisablesOnlyMatchingLintVitalTask() {
    val env = TestEnvironment()
    env.createLintTasks()

    env.runTaskGraphListener(tasksInGraph = setOf(":lintReportRelease"))

    verify(env.task("lintVitalReportRelease")).enabled = false
    verify(env.task("lintVitalRelease"), never()).enabled = false
  }

  /** Mocks [LintTaskManager.createLintTasks] inputs for a single `release` variant (by default, a lint-vital-eligible base APK). */
  private class TestEnvironment(
    private val componentType: ComponentType = ComponentTypeImpl.BASE_APK,
    debuggable: Boolean = false,
    lintReportAggregation: Boolean = false,
    enableReportWithoutDependencies: Boolean = true,
    enableReportWithDependencies: Boolean = true,
  ) {
    private val project: Project = mock(defaultAnswer = RETURNS_DEEP_STUBS)
    val taskGraph: TaskExecutionGraph = project.gradle.taskGraph
    private val globalConfig: GlobalTaskCreationConfig = mock(defaultAnswer = RETURNS_DEEP_STUBS)
    val registeredTasks = mutableMapOf<String, Task>()

    // Fail on unexpected TaskFactory calls instead of silently returning null TaskProviders.
    private val taskFactory: TaskFactory =
      Mockito.mock(
        TaskFactory::class.java,
        Answer<Any?> { invocation ->
          if (invocation.method.name == "configure") null else throw AssertionError("Unexpected call: $invocation")
        },
      )

    private val variants: List<VariantCreationConfig>

    init {
      whenever(project.rootProject).thenReturn(project)

      whenever(globalConfig.lintOptions.targetSdk).thenReturn(null)
      whenever(globalConfig.lintOptions.targetSdkPreview).thenReturn(null)
      whenever(globalConfig.lintOptions.checkReleaseBuilds).thenReturn(true)
      whenever(globalConfig.avoidTaskRegistration).thenReturn(false)
      whenever(globalConfig.services.projectOptions.get(BooleanOption.LINT_REPORT_AGGREGATION)).thenReturn(lintReportAggregation)

      doAnswer { invocation ->
          val action = invocation.getArgument<TaskCreationAction<Task>>(0)
          val taskName = action.name
          // Mock the concrete task type: configure {} lambdas in createLintTasks() cast to it.
          val task = Mockito.mock(action.type)
          val provider = mock<TaskProvider<Task>>()
          whenever(provider.name).thenReturn(taskName)
          whenever(provider.configure(any())).doAnswer { cfgInvocation ->
            cfgInvocation.getArgument<Action<in Task>>(0).execute(task)
          }
          registeredTasks[taskName] = task
          provider
        }
        .whenever(taskFactory)
        .register(any<TaskCreationAction<Task>>())

      variants =
        listOf(
          createVariant(
            componentType,
            debuggable,
            enableReportWithoutDependencies,
            enableReportWithDependencies,
          )
        )
    }

    private fun createVariant(
      componentType: ComponentType,
      debuggable: Boolean,
      enableReportWithoutDependencies: Boolean,
      enableReportWithDependencies: Boolean,
    ): VariantCreationConfig {
      val variant: VariantCreationConfig =
        if (componentType.isBaseModule) {
          mock<ApplicationCreationConfig>(defaultAnswer = RETURNS_DEEP_STUBS).also {
            whenever(it.profileable).thenReturn(false)
          }
        } else {
          mock<LibraryCreationConfig>(defaultAnswer = RETURNS_DEEP_STUBS)
        }
      whenever(variant.name).thenReturn("release")
      whenever(variant.enableLint).thenReturn(true)
      whenever(variant.enableReportWithoutDependencies).thenReturn(enableReportWithoutDependencies)
      whenever(variant.enableReportWithDependencies).thenReturn(enableReportWithDependencies)
      whenever(variant.componentType).thenReturn(componentType)
      whenever(variant.debuggable).thenReturn(debuggable)
      whenever(variant.global).thenReturn(globalConfig)
      whenever(variant.computeTaskNameInternal(any())).doAnswer { invocation ->
        invocation.getArgument<String>(0).appendCapitalized("release")
      }
      whenever(variant.computeTaskNameInternal(any(), any())).doAnswer { invocation ->
        invocation.getArgument<String>(0).appendCapitalized("release", invocation.getArgument<String>(1))
      }
      return variant
    }

    fun createLintTasks() {
      LintTaskManager(globalConfig, taskFactory, project)
        .createLintTasks(
          componentType = componentType,
          defaultVariant = variants.firstOrNull()?.name,
          variantPropertiesList = variants,
          testComponentPropertiesList = emptyList(),
          isPerComponent = false,
        )
    }

    /** Captures the registered task graph listener and invokes it with a graph containing [tasksInGraph]. */
    fun runTaskGraphListener(tasksInGraph: Set<String>) {
      val callback = argumentCaptor<Action<TaskExecutionGraph>>()
      verify(taskGraph).whenReady(callback.capture())

      val readyGraph = mock<TaskExecutionGraph>()
      whenever(readyGraph.hasTask(any<String>())).doAnswer { invocation -> invocation.getArgument<String>(0) in tasksInGraph }
      callback.firstValue.execute(readyGraph)
    }

    fun task(name: String): Task = registeredTasks.getValue(name)

    fun assertNoLintVitalReportTasksRegistered() {
      assertThat(registeredTasks).doesNotContainKey("lintVitalRelease")
      assertThat(registeredTasks).doesNotContainKey("lintVitalReportRelease")
    }
  }
}
