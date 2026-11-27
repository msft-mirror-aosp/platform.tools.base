package com.android.build.gradle.internal

import com.android.build.api.artifact.ScopedArtifact
import com.android.build.api.artifact.impl.ArtifactsImpl
import com.android.build.api.artifact.impl.InternalScopedArtifacts
import com.android.build.api.component.impl.KmpHostTestImpl
import com.android.build.api.variant.InternalLibrarySources
import com.android.build.api.variant.InternalSources
import com.android.build.api.variant.Packaging
import com.android.build.api.variant.ScopedArtifacts
import com.android.build.api.variant.impl.DirectoryEntry
import com.android.build.api.variant.impl.FlatSourceDirectoriesImpl
import com.android.build.api.variant.impl.LayeredSourceDirectoriesImpl
import com.android.build.gradle.internal.component.ComponentCreationConfig
import com.android.build.gradle.internal.component.HostTestCreationConfig
import com.android.build.gradle.internal.lint.AndroidLintAnalysisTask
import com.android.build.gradle.internal.lint.LintModelWriterTask
import com.android.build.gradle.internal.plugins.LINT_PLUGIN_ID
import com.android.build.gradle.internal.tasks.ProcessJavaResTask
import com.android.build.gradle.internal.tasks.creationconfig.ProcessJavaResCreationConfig
import com.android.build.gradle.internal.tasks.factory.GlobalTaskCreationConfig
import com.android.build.gradle.internal.tasks.factory.GlobalTaskNamesImpl
import com.android.build.gradle.internal.tasks.factory.TaskCreationAction
import com.android.build.gradle.internal.tasks.factory.TaskFactory
import com.android.build.gradle.internal.tasks.factory.VariantTaskCreationAction
import com.android.build.gradle.options.BooleanOption
import com.android.builder.core.ComponentTypeImpl
import com.google.common.truth.Truth.assertThat
import java.io.File
import org.gradle.api.Action
import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.plugins.PluginContainer
import org.gradle.api.tasks.TaskContainer
import org.gradle.testfixtures.ProjectBuilder
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito.RETURNS_DEEP_STUBS
import org.mockito.Mockito.lenient
import org.mockito.junit.MockitoJUnit
import org.mockito.junit.MockitoRule
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness

class TaskManagerTest {

  @get:Rule var mockitoJUnitRule: MockitoRule = MockitoJUnit.rule().strictness(Strictness.STRICT_STUBS)

  private val project = ProjectBuilder.builder().build()

  private val globalTaskCreationConfig: GlobalTaskCreationConfig = mock()

  class TestTaskManager(project: Project, globalConfig: GlobalTaskCreationConfig) : TaskManager(project, globalConfig) {

    override val javaResMergingScopes: Set<InternalScopedArtifacts.InternalScope>
      get() = setOf()

    fun testCreateProcessJavaResTask(creationConfig: ComponentCreationConfig, packaging: Packaging) {
      createProcessJavaResTask(creationConfig, packaging)
    }

    fun testCreateAnchorTasks(creationConfig: ComponentCreationConfig) {
      createAnchorTasks(creationConfig)
    }
  }

  class TestHostTestTaskManager(project: Project, globalConfig: GlobalTaskCreationConfig) : HostTestTaskManager(project, globalConfig) {

    fun testSetupLintTasks(hostTestCreationConfig: HostTestCreationConfig) {
      setupLintTasks(hostTestCreationConfig)
    }
  }

  @Test
  fun testEmptyAllScope() {
    val taskManager = TestTaskManager(project, globalTaskCreationConfig)
    val artifacts = ArtifactsImpl(project, "test")
    taskManager.initializeAllScope(artifacts)
    assertThat(artifacts.forScope(ScopedArtifacts.Scope.ALL).getFinalArtifacts(ScopedArtifact.CLASSES).files).isEmpty()
  }

  @Test
  fun testAllScopeFromProject() {
    val taskManager = TestTaskManager(project, globalTaskCreationConfig)
    val artifacts = ArtifactsImpl(project, "test")
    artifacts.forScope(ScopedArtifacts.Scope.PROJECT).setInitialContent(ScopedArtifact.CLASSES, project.files("/project/classes"))
    artifacts
      .forScope(InternalScopedArtifacts.InternalScope.SUB_PROJECTS)
      .setInitialContent(ScopedArtifact.CLASSES, project.files("/sub-project/classes"))
    artifacts
      .forScope(InternalScopedArtifacts.InternalScope.EXTERNAL_LIBS)
      .setInitialContent(ScopedArtifact.CLASSES, project.files("/external-libs/classes"))
    artifacts.forScope(ScopedArtifacts.Scope.PROJECT).setInitialContent(ScopedArtifact.JAVA_RES, project.files("/project/res"))

    artifacts
      .forScope(InternalScopedArtifacts.InternalScope.SUB_PROJECTS)
      .setInitialContent(ScopedArtifact.JAVA_RES, project.files("/sub-project/res"))
    artifacts
      .forScope(InternalScopedArtifacts.InternalScope.EXTERNAL_LIBS)
      .setInitialContent(ScopedArtifact.JAVA_RES, project.files("/external-libs/res"))

    taskManager.initializeAllScope(artifacts)

    assertThat(artifacts.forScope(ScopedArtifacts.Scope.ALL).getFinalArtifacts(ScopedArtifact.CLASSES).files.map(File::getAbsolutePath))
      .containsExactly(toProjectFile("/project/classes"), toProjectFile("/sub-project/classes"), toProjectFile("/external-libs/classes"))

    assertThat(artifacts.forScope(ScopedArtifacts.Scope.ALL).getFinalArtifacts(ScopedArtifact.JAVA_RES).files.map(File::getAbsolutePath))
      .containsExactly(toProjectFile("/project/res"), toProjectFile("/sub-project/res"), toProjectFile("/external-libs/res"))
  }

  @Test
  fun testCreateProcessJavaResTaskPackagingLoopRegression() {
    val mockProject = mock<Project>()
    val mockTaskContainer = mock<TaskContainer>()
    whenever(mockProject.tasks).thenReturn(mockTaskContainer)

    val mockGlobalConfig = mock<GlobalTaskCreationConfig>()
    val taskManager = TestTaskManager(mockProject, mockGlobalConfig)

    // Inject a mocked TaskFactory via reflection to isolate the test from Gradle task creation pipelines.
    val taskFactoryField = TaskManager::class.java.getDeclaredField("taskFactory")
    taskFactoryField.isAccessible = true
    val mockTaskFactory = mock<TaskFactory>()
    taskFactoryField.set(taskManager, mockTaskFactory)

    val actionCaptor = argumentCaptor<TaskCreationAction<ProcessJavaResTask>>()
    whenever(mockTaskFactory.register(actionCaptor.capture())).thenReturn(mock())

    val componentCreationConfig =
      mock<ComponentCreationConfig>(
        defaultAnswer = RETURNS_DEEP_STUBS,
        lenient = true,
      )

    val realArtifacts = ArtifactsImpl(project, "debug")
    lenient().`when`(componentCreationConfig.artifacts).thenReturn(realArtifacts)

    lenient().`when`(componentCreationConfig.name).thenReturn("debug")
    lenient().`when`(componentCreationConfig.componentType).thenReturn(ComponentTypeImpl.BASE_APK)

    val mockPackaging = mock<Packaging>()

    taskManager.testCreateProcessJavaResTask(componentCreationConfig, mockPackaging)

    assertThat(actionCaptor.allValues).hasSize(1)
    val creationAction = actionCaptor.firstValue as ProcessJavaResTask.CreationAction

    val configField = VariantTaskCreationAction::class.java.getDeclaredField("creationConfig")
    configField.isAccessible = true
    val taskConfig = configField.get(creationAction) as ProcessJavaResCreationConfig

    assertThat(taskConfig.packaging).isSameInstanceAs(mockPackaging)
  }

  @Test
  fun testHostTestLintTasksNotRegisteredForKmpWithoutLintPlugin() {
    for (lintAnalysisPerComponent in listOf(true, false)) {
      val mockTaskFactory =
        runHostTestSetupLintTasks(
          isKmp = true,
          hasLintPlugin = false,
          lintAnalysisPerComponent = lintAnalysisPerComponent,
        )
      verifyNoInteractions(mockTaskFactory)
    }
  }

  @Test
  fun testHostTestLintTasksRegisteredForKmpWithLintPluginRegardlessOfOption() {
    for (lintAnalysisPerComponent in listOf(true, false)) {
      val mockTaskFactory =
        runHostTestSetupLintTasks(
          isKmp = true,
          hasLintPlugin = true,
          lintAnalysisPerComponent = lintAnalysisPerComponent,
        )
      val actionCaptor = argumentCaptor<TaskCreationAction<*>>()
      verify(mockTaskFactory, times(2)).register(actionCaptor.capture())
      assertThat(actionCaptor.allValues.map { it::class.java })
        .containsExactly(
          AndroidLintAnalysisTask.PerComponentCreationAction::class.java,
          LintModelWriterTask.PerComponentCreationAction::class.java,
        )
    }
  }

  @Test
  fun testHostTestLintTasksForNonKmpRespectsPerComponentOption() {
    val enabledFactory =
      runHostTestSetupLintTasks(
        isKmp = false,
        hasLintPlugin = false,
        lintAnalysisPerComponent = true,
      )
    val actionCaptor = argumentCaptor<TaskCreationAction<*>>()
    verify(enabledFactory, times(2)).register(actionCaptor.capture())
    assertThat(actionCaptor.allValues.map { it::class.java })
      .containsExactly(
        AndroidLintAnalysisTask.PerComponentCreationAction::class.java,
        LintModelWriterTask.PerComponentCreationAction::class.java,
      )

    val disabledFactory =
      runHostTestSetupLintTasks(
        isKmp = false,
        hasLintPlugin = false,
        lintAnalysisPerComponent = false,
      )
    verifyNoInteractions(disabledFactory)
  }

  @Test
  fun testHostTestLintTasksRespectsGlobalAndVariantGuards() {
    verifyNoInteractions(
      runHostTestSetupLintTasks(
        isKmp = true,
        hasLintPlugin = true,
        lintAnalysisPerComponent = true,
        avoidTaskRegistration = true,
      )
    )
    verifyNoInteractions(
      runHostTestSetupLintTasks(
        isKmp = true,
        hasLintPlugin = true,
        lintAnalysisPerComponent = true,
        ignoreTestSources = true,
      )
    )
    verifyNoInteractions(
      runHostTestSetupLintTasks(
        isKmp = true,
        hasLintPlugin = true,
        lintAnalysisPerComponent = true,
        enableLint = false,
      )
    )
  }

  private fun runHostTestSetupLintTasks(
    isKmp: Boolean,
    hasLintPlugin: Boolean,
    lintAnalysisPerComponent: Boolean,
    avoidTaskRegistration: Boolean = false,
    ignoreTestSources: Boolean = false,
    enableLint: Boolean = true,
  ): TaskFactory {
    val mockProject = mock<Project>()
    val mockTaskContainer = mock<TaskContainer>()
    val mockPluginContainer = mock<PluginContainer>()
    whenever(mockProject.tasks).thenReturn(mockTaskContainer)
    lenient().`when`(mockProject.plugins).thenReturn(mockPluginContainer)
    lenient().`when`(mockPluginContainer.hasPlugin(LINT_PLUGIN_ID)).thenReturn(hasLintPlugin)

    val mockGlobalConfig = mock<GlobalTaskCreationConfig>(defaultAnswer = RETURNS_DEEP_STUBS, lenient = true)
    lenient().`when`(mockGlobalConfig.avoidTaskRegistration).thenReturn(avoidTaskRegistration)
    lenient().`when`(mockGlobalConfig.lintOptions.ignoreTestSources).thenReturn(ignoreTestSources)

    val taskManager = TestHostTestTaskManager(mockProject, mockGlobalConfig)
    val taskFactoryField = TaskManager::class.java.getDeclaredField("taskFactory")
    taskFactoryField.isAccessible = true
    val mockTaskFactory = mock<TaskFactory>()
    lenient().`when`(mockTaskFactory.register(any<TaskCreationAction<*>>())).thenReturn(mock())
    taskFactoryField.set(taskManager, mockTaskFactory)

    val hostTestConfig: HostTestCreationConfig =
      if (isKmp) {
        mock<KmpHostTestImpl>(defaultAnswer = RETURNS_DEEP_STUBS, lenient = true)
      } else {
        mock<HostTestCreationConfig>(defaultAnswer = RETURNS_DEEP_STUBS, lenient = true)
      }
    lenient().`when`(hostTestConfig.name).thenReturn("androidHostTest")
    lenient().`when`(hostTestConfig.computeTaskNameInternal("lintAnalyze")).thenReturn("lintAnalyzeAndroidHostTest")
    lenient()
      .`when`(hostTestConfig.services.projectOptions.get(BooleanOption.LINT_ANALYSIS_PER_COMPONENT))
      .thenReturn(lintAnalysisPerComponent)
    lenient().`when`(hostTestConfig.mainVariant.enableLint).thenReturn(enableLint)

    taskManager.testSetupLintTasks(hostTestConfig)
    return mockTaskFactory
  }

  @Test
  fun testCreateAnchorTasksRegistersGeneratedAssetsOnSourceAndAssetGenTasks() {
    val mockProject = mock<Project>()
    val mockTaskContainer = mock<TaskContainer>()
    whenever(mockProject.tasks).thenReturn(mockTaskContainer)

    val mockGlobalConfig = mock<GlobalTaskCreationConfig>(defaultAnswer = RETURNS_DEEP_STUBS, lenient = true)
    val taskManager = TestTaskManager(mockProject, mockGlobalConfig)
    val taskFactoryField = TaskManager::class.java.getDeclaredField("taskFactory")
    taskFactoryField.isAccessible = true
    val mockTaskFactory = mock<TaskFactory>()
    taskFactoryField.set(taskManager, mockTaskFactory)

    lenient().`when`(mockTaskFactory.register(any<TaskCreationAction<*>>())).thenReturn(mock())
    val sourceGenActionCaptor = argumentCaptor<Action<in Task>>()
    val assetGenActionCaptor = argumentCaptor<Action<in Task>>()
    lenient().`when`(mockTaskFactory.register(eq("generateDebugSources"), sourceGenActionCaptor.capture())).thenReturn(mock())
    lenient().`when`(mockTaskFactory.register(eq("generateDebugAssets"), assetGenActionCaptor.capture())).thenReturn(mock())
    lenient().`when`(mockTaskFactory.register(eq("compileDebugSources"), any<Action<in Task>>())).thenReturn(mock())

    val generatedAssetEntry = mock<DirectoryEntry>(lenient = true)
    whenever(generatedAssetEntry.isUserAdded).thenReturn(true)
    whenever(generatedAssetEntry.isGenerated).thenReturn(true)

    val staticAssetEntry = mock<DirectoryEntry>(lenient = true)
    whenever(staticAssetEntry.isUserAdded).thenReturn(true)
    whenever(staticAssetEntry.isGenerated).thenReturn(false)

    val internalGeneratedEntry = mock<DirectoryEntry>(lenient = true)
    whenever(internalGeneratedEntry.isUserAdded).thenReturn(false)
    whenever(internalGeneratedEntry.isGenerated).thenReturn(true)

    val assetsSources = mock<LayeredSourceDirectoriesImpl>(lenient = true)
    doAnswer { invocation ->
        val action = invocation.getArgument<(DirectoryEntry) -> Unit>(0)
        action(generatedAssetEntry)
        action(staticAssetEntry)
        action(internalGeneratedEntry)
        null
      }
      .whenever(assetsSources)
      .forAllSources(any())

    val mockSources = mock<InternalSources>(lenient = true)
    whenever(mockSources.assets).thenReturn(assetsSources)

    doReturn(GlobalTaskNamesImpl).whenever(mockGlobalConfig).taskNames

    val componentCreationConfig = mock<ComponentCreationConfig>(defaultAnswer = RETURNS_DEEP_STUBS, lenient = true)
    whenever(componentCreationConfig.name).thenReturn("debug")
    whenever(componentCreationConfig.componentType).thenReturn(ComponentTypeImpl.BASE_APK)
    doReturn(mockGlobalConfig).whenever(componentCreationConfig).global
    whenever(componentCreationConfig.computeTaskNameInternal("generate", "Sources")).thenReturn("generateDebugSources")
    whenever(componentCreationConfig.computeTaskNameInternal("generate", "Assets")).thenReturn("generateDebugAssets")
    whenever(componentCreationConfig.computeTaskNameInternal("compile", "Sources")).thenReturn("compileDebugSources")
    whenever(componentCreationConfig.sources).thenReturn(mockSources)

    taskManager.testCreateAnchorTasks(componentCreationConfig)

    val sourceGenTask = mock<Task>()
    assertThat(sourceGenActionCaptor.allValues).hasSize(1)
    sourceGenActionCaptor.firstValue.execute(sourceGenTask)
    verify(generatedAssetEntry).makeDependentOf(sourceGenTask)
    verify(staticAssetEntry, never()).makeDependentOf(sourceGenTask)
    verify(internalGeneratedEntry, never()).makeDependentOf(sourceGenTask)

    val assetGenTask = mock<Task>()
    assertThat(assetGenActionCaptor.allValues).hasSize(1)
    assetGenActionCaptor.firstValue.execute(assetGenTask)
    verify(generatedAssetEntry).makeDependentOf(assetGenTask)
    verify(staticAssetEntry, never()).makeDependentOf(assetGenTask)
    verify(internalGeneratedEntry, never()).makeDependentOf(assetGenTask)
  }

  @Test
  fun testCreateAnchorTasksRegistersRemainingGeneratedSourcesOnSourceGenTask() {
    val (sourceGenAction, mockSources, _) =
      runCreateAnchorTasksForSourceGen(
        aidlEnabled = true,
        renderScriptEnabled = true,
        shadersEnabled = true,
        mlModelBindingEnabled = true,
      )

    fun mockEntry(isUserAdded: Boolean, isGenerated: Boolean): DirectoryEntry =
      mock<DirectoryEntry>(lenient = true).also {
        whenever(it.isUserAdded).thenReturn(isUserAdded)
        whenever(it.isGenerated).thenReturn(isGenerated)
      }

    fun mockFlatSources(vararg entries: DirectoryEntry): FlatSourceDirectoriesImpl =
      mock<FlatSourceDirectoriesImpl>(lenient = true).also { dir ->
        doAnswer { invocation ->
            val action = invocation.getArgument<(DirectoryEntry) -> Unit>(0)
            entries.forEach(action)
            null
          }
          .whenever(dir)
          .forAllSources(any())
      }

    fun mockLayeredSources(vararg entries: DirectoryEntry): LayeredSourceDirectoriesImpl =
      mock<LayeredSourceDirectoriesImpl>(lenient = true).also { dir ->
        doAnswer { invocation ->
            val action = invocation.getArgument<(DirectoryEntry) -> Unit>(0)
            entries.forEach(action)
            null
          }
          .whenever(dir)
          .forAllSources(any())
      }

    val generatedResources = mockEntry(isUserAdded = true, isGenerated = true)
    val staticResources = mockEntry(isUserAdded = true, isGenerated = false)
    val generatedJniLibs = mockEntry(isUserAdded = true, isGenerated = true)
    val generatedBaselineProfiles = mockEntry(isUserAdded = true, isGenerated = true)
    val generatedKeepRules = mockEntry(isUserAdded = true, isGenerated = true)
    val generatedAidl = mockEntry(isUserAdded = true, isGenerated = true)
    val generatedRenderscript = mockEntry(isUserAdded = true, isGenerated = true)
    val generatedShaders = mockEntry(isUserAdded = true, isGenerated = true)
    val generatedMlModels = mockEntry(isUserAdded = true, isGenerated = true)

    val resourcesSources = mockFlatSources(generatedResources, staticResources)
    val jniLibsSources = mockLayeredSources(generatedJniLibs)
    val baselineProfilesSources = mockFlatSources(generatedBaselineProfiles)
    val keepRulesSources = mockFlatSources(generatedKeepRules)
    val aidlSources = mockFlatSources(generatedAidl)
    val renderscriptSources = mockFlatSources(generatedRenderscript)
    val shadersSources = mockLayeredSources(generatedShaders)
    val mlModelsSources = mockLayeredSources(generatedMlModels)

    whenever(mockSources.resources).thenReturn(resourcesSources)
    whenever(mockSources.jniLibs).thenReturn(jniLibsSources)
    whenever(mockSources.baselineProfiles).thenReturn(baselineProfilesSources)
    whenever(mockSources.keepRules).thenReturn(keepRulesSources)
    whenever(mockSources.aidl).thenReturn(aidlSources)
    whenever(mockSources.renderscript).thenReturn(renderscriptSources)
    whenever(mockSources.shaders).thenReturn(shadersSources)
    whenever(mockSources.mlModels).thenReturn(mlModelsSources)

    val sourceGenTask = mock<Task>()
    sourceGenAction.execute(sourceGenTask)

    verify(generatedResources).makeDependentOf(sourceGenTask)
    verify(staticResources, never()).makeDependentOf(sourceGenTask)
    verify(generatedJniLibs).makeDependentOf(sourceGenTask)
    verify(generatedBaselineProfiles).makeDependentOf(sourceGenTask)
    verify(generatedKeepRules).makeDependentOf(sourceGenTask)
    verify(generatedAidl).makeDependentOf(sourceGenTask)
    verify(generatedRenderscript).makeDependentOf(sourceGenTask)
    verify(generatedShaders).makeDependentOf(sourceGenTask)
    verify(generatedMlModels).makeDependentOf(sourceGenTask)
  }

  @Test
  fun testCreateAnchorTasksSkipsDisabledFeatureSources() {
    val (sourceGenAction, mockSources, _) =
      runCreateAnchorTasksForSourceGen(
        aidlEnabled = false,
        renderScriptEnabled = false,
        shadersEnabled = false,
        mlModelBindingEnabled = false,
      )

    sourceGenAction.execute(mock())

    verify(mockSources, never()).aidl
    verify(mockSources, never()).renderscript
    verify(mockSources, never()).shaders
    verify(mockSources, never()).mlModels
  }

  @Test
  fun testCreateAnchorTasksRegistersLibraryAndExtraGeneratedSources() {
    val mockLibrarySources = mock<InternalLibrarySources>(lenient = true)
    val (sourceGenAction, _, _) =
      runCreateAnchorTasksForSourceGen(
        aidlEnabled = false,
        renderScriptEnabled = false,
        shadersEnabled = false,
        mlModelBindingEnabled = false,
        mockSources = mockLibrarySources,
      )

    fun mockEntry(isUserAdded: Boolean, isGenerated: Boolean): DirectoryEntry =
      mock<DirectoryEntry>(lenient = true).also {
        whenever(it.isUserAdded).thenReturn(isUserAdded)
        whenever(it.isGenerated).thenReturn(isGenerated)
      }

    fun mockFlatSources(vararg entries: DirectoryEntry): FlatSourceDirectoriesImpl =
      mock<FlatSourceDirectoriesImpl>(lenient = true).also { dir ->
        doAnswer { invocation ->
            val action = invocation.getArgument<(DirectoryEntry) -> Unit>(0)
            entries.forEach(action)
            null
          }
          .whenever(dir)
          .forAllSources(any())
      }

    val generatedAarKeepRules = mockEntry(isUserAdded = true, isGenerated = true)
    val staticAarKeepRules = mockEntry(isUserAdded = true, isGenerated = false)
    val generatedExtra = mockEntry(isUserAdded = true, isGenerated = true)
    val staticExtra = mockEntry(isUserAdded = true, isGenerated = false)

    val aarKeepRulesSources = mockFlatSources(generatedAarKeepRules, staticAarKeepRules)
    val extraSourceDirs = mockFlatSources(generatedExtra, staticExtra)
    whenever(mockLibrarySources.aarKeepRules).thenReturn(aarKeepRulesSources)
    whenever(mockLibrarySources.extraSources).thenReturn(listOf(extraSourceDirs))

    val sourceGenTask = mock<Task>()
    sourceGenAction.execute(sourceGenTask)

    verify(generatedAarKeepRules).makeDependentOf(sourceGenTask)
    verify(staticAarKeepRules, never()).makeDependentOf(sourceGenTask)
    verify(generatedExtra).makeDependentOf(sourceGenTask)
    verify(staticExtra, never()).makeDependentOf(sourceGenTask)
  }

  private fun runCreateAnchorTasksForSourceGen(
    aidlEnabled: Boolean,
    renderScriptEnabled: Boolean,
    shadersEnabled: Boolean,
    mlModelBindingEnabled: Boolean,
    mockSources: InternalSources = mock<InternalSources>(lenient = true),
  ): Triple<Action<in Task>, InternalSources, ComponentCreationConfig> {
    val mockProject = mock<Project>()
    val mockTaskContainer = mock<TaskContainer>()
    whenever(mockProject.tasks).thenReturn(mockTaskContainer)

    val mockGlobalConfig = mock<GlobalTaskCreationConfig>(defaultAnswer = RETURNS_DEEP_STUBS, lenient = true)
    val taskManager = TestTaskManager(mockProject, mockGlobalConfig)
    val taskFactoryField = TaskManager::class.java.getDeclaredField("taskFactory")
    taskFactoryField.isAccessible = true
    val mockTaskFactory = mock<TaskFactory>()
    taskFactoryField.set(taskManager, mockTaskFactory)

    lenient().`when`(mockTaskFactory.register(any<TaskCreationAction<*>>())).thenReturn(mock())
    val sourceGenActionCaptor = argumentCaptor<Action<in Task>>()
    lenient().`when`(mockTaskFactory.register(eq("generateDebugSources"), sourceGenActionCaptor.capture())).thenReturn(mock())
    lenient().`when`(mockTaskFactory.register(eq("generateDebugAssets"), any<Action<in Task>>())).thenReturn(mock())
    lenient().`when`(mockTaskFactory.register(eq("compileDebugSources"), any<Action<in Task>>())).thenReturn(mock())

    val mockGlobal = mock<GlobalTaskCreationConfig>(defaultAnswer = RETURNS_DEEP_STUBS, lenient = true)
    doReturn(GlobalTaskNamesImpl).whenever(mockGlobal).taskNames

    val componentCreationConfig = mock<ComponentCreationConfig>(defaultAnswer = RETURNS_DEEP_STUBS, lenient = true)
    whenever(componentCreationConfig.name).thenReturn("debug")
    whenever(componentCreationConfig.componentType).thenReturn(ComponentTypeImpl.BASE_APK)
    doReturn(mockGlobal).whenever(componentCreationConfig).global
    whenever(componentCreationConfig.computeTaskNameInternal("generate", "Sources")).thenReturn("generateDebugSources")
    whenever(componentCreationConfig.computeTaskNameInternal("generate", "Assets")).thenReturn("generateDebugAssets")
    whenever(componentCreationConfig.computeTaskNameInternal("compile", "Sources")).thenReturn("compileDebugSources")
    whenever(componentCreationConfig.sources).thenReturn(mockSources)
    whenever(componentCreationConfig.buildFeatures.aidl).thenReturn(aidlEnabled)
    whenever(componentCreationConfig.buildFeatures.renderScript).thenReturn(renderScriptEnabled)
    whenever(componentCreationConfig.buildFeatures.shaders).thenReturn(shadersEnabled)
    whenever(componentCreationConfig.buildFeatures.mlModelBinding).thenReturn(mlModelBindingEnabled)

    taskManager.testCreateAnchorTasks(componentCreationConfig)
    assertThat(sourceGenActionCaptor.allValues).hasSize(1)
    return Triple(sourceGenActionCaptor.firstValue, mockSources, componentCreationConfig)
  }

  private fun toProjectFile(path: String) = project.layout.projectDirectory.file(path).asFile.absolutePath
}
