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

package com.android.build.gradle.internal.ide.dependencies

import com.android.build.api.attributes.AgpVersionAttr
import com.android.build.api.attributes.BuildTypeAttr
import com.android.build.api.attributes.ProductFlavorAttr
import com.android.build.api.variant.impl.TestSuiteSourceContainer
import com.android.build.gradle.internal.dependency.AdditionalArtifactType
import com.android.build.gradle.internal.dependency.TestSuiteSourceClasspath
import com.android.build.gradle.internal.fixtures.FakeBuildIdentifier
import com.android.build.gradle.internal.fixtures.FakeModuleComponentIdentifier
import com.android.build.gradle.internal.fixtures.FakeObjectFactory
import com.android.build.gradle.internal.fixtures.FakeProviderFactory
import com.android.build.gradle.internal.fixtures.FakeResolvedComponentResult
import com.android.build.gradle.internal.fixtures.FakeResolvedDependencyResult
import com.android.build.gradle.internal.fixtures.FakeResolvedVariantResult
import com.android.build.gradle.internal.ide.dependencies.ResolvedArtifact.DependencyType
import com.android.build.gradle.internal.publishing.AndroidArtifacts
import com.android.build.gradle.internal.publishing.AndroidArtifacts.ArtifactType
import com.android.build.gradle.internal.publishing.AndroidArtifacts.ConsumedConfigType
import com.android.build.gradle.options.BooleanOption
import com.android.build.gradle.options.ProjectOptions
import com.android.testutils.truth.PathSubject
import com.google.common.truth.Truth.assertThat
import java.io.File
import org.gradle.api.Action
import org.gradle.api.Named
import org.gradle.api.NamedDomainObjectProvider
import org.gradle.api.artifacts.ArtifactCollection
import org.gradle.api.artifacts.ArtifactView
import org.gradle.api.artifacts.Configuration
import org.gradle.api.artifacts.ResolvableDependencies
import org.gradle.api.artifacts.component.BuildIdentifier
import org.gradle.api.artifacts.component.ComponentArtifactIdentifier
import org.gradle.api.artifacts.component.ComponentIdentifier
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedArtifactResult
import org.gradle.api.artifacts.result.ResolvedVariantResult
import org.gradle.api.artifacts.type.ArtifactTypeDefinition
import org.gradle.api.attributes.Attribute
import org.gradle.api.attributes.AttributeContainer
import org.gradle.api.attributes.Bundling
import org.gradle.api.attributes.Category
import org.gradle.api.attributes.DocsType
import org.gradle.api.attributes.LibraryElements
import org.gradle.api.attributes.Usage
import org.gradle.api.attributes.java.TargetJvmEnvironment
import org.gradle.api.capabilities.Capability
import org.gradle.api.component.Artifact
import org.gradle.api.file.FileCollection
import org.gradle.api.provider.Provider
import org.gradle.api.specs.Spec
import org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

internal class ArtifactUtilsTest {

  @get:Rule val temporaryFolder = TemporaryFolder()

  private data class RecordedQuery(
    val artifactType: String?,
    val componentFilter: Spec<ComponentIdentifier>?,
    val lenient: Boolean?,
  )

  @Test
  fun testSuiteArtifactsResolvesAarWithExplodedFolderAndLintJar() {
    val aarFile = temporaryFolder.newFile("suite-aar-1.0.aar")
    val explodedAarDir = temporaryFolder.newFolder("exploded-suite-aar")
    val lintJarFile = File(explodedAarDir, "lint.jar").apply { writeBytes(ByteArray(0)) }
    val jarFile = temporaryFolder.newFile("suite-jar-1.0.jar")

    val aarOwner = FakeModuleComponentIdentifier("com.example", "suite-aar", "1.0")
    val jarOwner = FakeModuleComponentIdentifier("com.example", "suite-jar", "1.0")

    val aarArtifact = resolvedArtifactResult(aarOwner, ArtifactType.AAR, aarFile)
    val jarArtifact = resolvedArtifactResult(jarOwner, ArtifactType.JAR, jarFile)
    val explodedAarArtifact = resolvedArtifactResult(aarOwner, ArtifactType.EXPLODED_AAR, explodedAarDir)
    val lintJarArtifact = resolvedArtifactResult(aarOwner, ArtifactType.LINT, lintJarFile)

    val recordedQueries = mutableListOf<RecordedQuery>()
    val compileClasspath =
      mockConfiguration(
        recordedQueries = recordedQueries,
        artifactsByType =
          mapOf(
            ArtifactType.AAR_OR_JAR.type to listOf(aarArtifact, jarArtifact),
            ArtifactType.EXPLODED_AAR_OR_ASAR_INTERFACE_DESCRIPTOR.type to listOf(explodedAarArtifact),
            ArtifactType.LINT.type to listOf(lintJarArtifact),
          ),
      )

    val container = testSuiteContainer(compileClasspath, ideModelV2 = true)

    val resolved = getArtifactsForModelBuilder(container, ConsumedConfigType.COMPILE_CLASSPATH)

    assertThat(recordedQueries.map { it.artifactType })
      .containsExactly(
        ArtifactType.AAR_OR_JAR.type,
        ArtifactType.EXPLODED_AAR_OR_ASAR_INTERFACE_DESCRIPTOR.type,
        ArtifactType.LINT.type,
      )
      .inOrder()

    val lintQuery = recordedQueries.single { it.artifactType == ArtifactType.LINT.type }
    val lintFilter = checkNotNull(lintQuery.componentFilter) { "Expected EXTERNAL componentFilter on LINT query" }
    assertThat(lintFilter.isSatisfiedBy(aarOwner)).isTrue()
    assertThat(lintFilter.isSatisfiedBy(TestProjectComponentIdentifier(":androidLib"))).isFalse()

    for (query in recordedQueries) {
      assertThat(query.lenient).isTrue()
    }

    val resolvedByOwner = resolved.associateBy { it.componentIdentifier }
    val resolvedAar = checkNotNull(resolvedByOwner[aarOwner])
    assertThat(resolvedAar.dependencyType).isEqualTo(DependencyType.ANDROID)
    PathSubject.assertThat(resolvedAar.artifactFile?.toPath()).isEqualTo(aarFile.toPath())
    PathSubject.assertThat(resolvedAar.extractedFolder?.toPath()).isEqualTo(explodedAarDir.toPath())
    PathSubject.assertThat(resolvedAar.publishedLintJar?.toPath()).isEqualTo(lintJarFile.toPath())

    val resolvedJar = checkNotNull(resolvedByOwner[jarOwner])
    assertThat(resolvedJar.dependencyType).isEqualTo(DependencyType.JAVA)
    PathSubject.assertThat(resolvedJar.artifactFile?.toPath()).isEqualTo(jarFile.toPath())
    assertThat(resolvedJar.extractedFolder).isNull()
    assertThat(resolvedJar.publishedLintJar).isNull()
  }

  @Test
  fun testSuiteArtifactsFiltersAndroidProjectsAndForwardsFailures() {
    val appOwner = TestProjectComponentIdentifier(":app")
    val androidLibOwner = TestProjectComponentIdentifier(":androidLib")
    val javaLibOwner = TestProjectComponentIdentifier(":javaLib")
    val javaLibJar = temporaryFolder.newFile("javaLib.jar")
    val androidLibJar = temporaryFolder.newFile("androidLib.jar")

    val agpAttr = FakeObjectFactory.factory.named(AgpVersionAttr::class.java, "9.0.0")
    val appVariant =
      FakeResolvedVariantResult(
        owner = appOwner,
        attributes = MutableAttributeContainer().apply { attribute(AgpVersionAttr.ATTRIBUTE, agpAttr) },
        displayName = "debugApiElements",
        capabilities = mutableListOf(),
      )
    val androidLibVariant =
      FakeResolvedVariantResult(
        owner = androidLibOwner,
        attributes = MutableAttributeContainer().apply { attribute(AgpVersionAttr.ATTRIBUTE, agpAttr) },
        displayName = "debugApiElements",
        capabilities = mutableListOf(),
      )
    val javaLibVariant =
      FakeResolvedVariantResult(
        owner = javaLibOwner,
        attributes = MutableAttributeContainer(),
        displayName = "apiElements",
        capabilities = mutableListOf(),
      )
    val root =
      FakeResolvedComponentResult(
        id = appOwner,
        variant = appVariant,
        dependencies =
          mutableSetOf(
            FakeResolvedDependencyResult(
              selected = FakeResolvedComponentResult(id = androidLibOwner, variant = androidLibVariant),
              resolvedVariant = androidLibVariant,
              constraint = false,
            ),
            FakeResolvedDependencyResult(
              selected = FakeResolvedComponentResult(id = javaLibOwner, variant = javaLibVariant),
              resolvedVariant = javaLibVariant,
              constraint = false,
            ),
          ),
      )

    val failure = RuntimeException("Simulated resolution failure")
    val recordedQueries = mutableListOf<RecordedQuery>()
    val compileClasspath =
      mockConfiguration(
        recordedQueries = recordedQueries,
        artifactsByType =
          mapOf(
            ArtifactType.AAR_OR_JAR.type to
              listOf(
                resolvedArtifactResult(androidLibOwner, ArtifactType.JAR, androidLibJar),
                resolvedArtifactResult(javaLibOwner, ArtifactType.JAR, javaLibJar),
              )
          ),
        failuresByType = mapOf(ArtifactType.AAR_OR_JAR.type to listOf(failure)),
      )

    val container = testSuiteContainer(compileClasspath, ideModelV2 = false)
    val reportedFailures = mutableListOf<Throwable>()
    val resolved =
      getArtifactsForModelBuilder(
        testSuiteSourceContainer = container,
        configType = ConsumedConfigType.COMPILE_CLASSPATH,
        root = root,
        dependencyFailureHandler = { reportedFailures.addAll(it) },
      )

    for (query in recordedQueries) {
      assertThat(query.lenient).isFalse()
    }
    val aarOrJarQuery = recordedQueries.single { it.artifactType == ArtifactType.AAR_OR_JAR.type }
    val explodedQuery = recordedQueries.single { it.artifactType == ArtifactType.EXPLODED_AAR_OR_ASAR_INTERFACE_DESCRIPTOR.type }
    for (query in listOf(aarOrJarQuery, explodedQuery)) {
      val filter = checkNotNull(query.componentFilter)
      assertThat(filter.isSatisfiedBy(androidLibOwner)).isFalse()
      assertThat(filter.isSatisfiedBy(javaLibOwner)).isTrue()
    }

    assertThat(resolved).hasSize(1)
    val resolvedJavaLib = resolved.single()
    assertThat(resolvedJavaLib.componentIdentifier).isEqualTo(javaLibOwner)
    assertThat(resolvedJavaLib.dependencyType).isEqualTo(DependencyType.JAVA)
    PathSubject.assertThat(resolvedJavaLib.artifactFile?.toPath()).isEqualTo(javaLibJar.toPath())
    assertThat(reportedFailures).containsExactly(failure)
  }

  @Test
  fun testSuiteArtifactsRejectsUnsupportedConfigType() {
    val container = testSuiteContainer(compileClasspath = mock(), ideModelV2 = true)

    val exception =
      assertThrows(RuntimeException::class.java) {
        getArtifactsForModelBuilder(container, ConsumedConfigType.PROVIDED_CLASSPATH)
      }
    assertThat(exception).hasMessageThat().contains("PROVIDED_CLASSPATH")
  }

  @Test
  fun testSuiteGetAdditionalArtifactsRequestsDocumentationVariants() {
    val sourcesJar = temporaryFolder.newFile("suite-aar-1.0-sources.jar")
    val javadocJar = temporaryFolder.newFile("suite-aar-1.0-javadoc.jar")
    val externalOwner = FakeModuleComponentIdentifier("com.example", "suite-aar", "1.0")
    val projectOwner = TestProjectComponentIdentifier(":androidLib")
    val sourcesResult = resolvedArtifactResult(externalOwner, ArtifactType.JAR, sourcesJar)
    val javadocResult = resolvedArtifactResult(externalOwner, ArtifactType.JAR, javadocJar)

    val flavorAttr = ProductFlavorAttr.of("tier")
    val configAttributes =
      MutableAttributeContainer().apply {
        attribute(BuildTypeAttr.ATTRIBUTE, FakeObjectFactory.factory.named(BuildTypeAttr::class.java, "debug"))
        attribute(flavorAttr, FakeObjectFactory.factory.named(ProductFlavorAttr::class.java, "demo"))
        attribute(
          TargetJvmEnvironment.TARGET_JVM_ENVIRONMENT_ATTRIBUTE,
          FakeObjectFactory.factory.named(TargetJvmEnvironment::class.java, TargetJvmEnvironment.ANDROID),
        )
        attribute(KotlinPlatformType.attribute, KotlinPlatformType.androidJvm)
      }

    data class AdditionalQuery(
      val attributes: AttributeContainer,
      val filter: Spec<ComponentIdentifier>?,
      val lenient: Boolean?,
      val variantReselection: Boolean,
    )

    val queries = mutableListOf<AdditionalQuery>()
    val compileClasspath = mock<Configuration>()
    val incoming = mock<ResolvableDependencies>()
    whenever(compileClasspath.attributes).thenReturn(configAttributes)
    whenever(compileClasspath.incoming).thenReturn(incoming)
    whenever(incoming.artifactView(any<Action<in ArtifactView.ViewConfiguration>>())).thenAnswer { invocation ->
      val action = invocation.getArgument<Action<ArtifactView.ViewConfiguration>>(0)
      val viewAttributes = MutableAttributeContainer()
      var filter: Spec<ComponentIdentifier>? = null
      var lenient: Boolean? = null
      var variantReselection = false

      val viewConfig = mock<ArtifactView.ViewConfiguration>()
      whenever(viewConfig.attributes).thenReturn(viewAttributes)
      doAnswer {
          lenient = it.getArgument<Boolean>(0)
          null
        }
        .whenever(viewConfig)
        .setLenient(any())
      doAnswer {
          variantReselection = true
          viewConfig
        }
        .whenever(viewConfig)
        .withVariantReselection()
      doAnswer {
          @Suppress("UNCHECKED_CAST")
          filter = it.getArgument<Spec<ComponentIdentifier>>(0)
          viewConfig
        }
        .whenever(viewConfig)
        .componentFilter(any())

      action.execute(viewConfig)
      queries.add(AdditionalQuery(viewAttributes, filter, lenient, variantReselection))

      val docsType = viewAttributes.getAttribute(DocsType.DOCS_TYPE_ATTRIBUTE)?.name
      val result =
        when (docsType) {
          DocsType.SOURCES -> listOf(sourcesResult)
          DocsType.JAVADOC -> listOf(javadocResult)
          else -> emptyList()
        }
      val view = mock<ArtifactView>()
      whenever(view.artifacts).thenReturn(TestArtifactCollection(result.toMutableSet(), mutableListOf()))
      view
    }

    val suiteClasspath = testSuiteContainer(compileClasspath, ideModelV2 = true).suiteSourceClasspath
    val sources = suiteClasspath.getAdditionalArtifacts(ConsumedConfigType.COMPILE_CLASSPATH, AdditionalArtifactType.SOURCE)
    val javadoc = suiteClasspath.getAdditionalArtifacts(ConsumedConfigType.COMPILE_CLASSPATH, AdditionalArtifactType.JAVADOC)

    assertThat(sources.artifacts.map { it.file }).containsExactly(sourcesJar)
    assertThat(javadoc.artifacts.map { it.file }).containsExactly(javadocJar)
    assertThat(queries).hasSize(2)

    for ((query, expectedDocsType) in queries.zip(listOf(DocsType.SOURCES, DocsType.JAVADOC))) {
      assertThat(query.lenient).isTrue()
      assertThat(query.variantReselection).isTrue()
      val filter = checkNotNull(query.filter)
      assertThat(filter.isSatisfiedBy(externalOwner)).isTrue()
      assertThat(filter.isSatisfiedBy(projectOwner)).isFalse()

      assertThat(query.attributes.getAttribute(BuildTypeAttr.ATTRIBUTE)?.name).isEqualTo("debug")
      assertThat(query.attributes.getAttribute(flavorAttr)?.name).isEqualTo("demo")
      assertThat(query.attributes.getAttribute(TargetJvmEnvironment.TARGET_JVM_ENVIRONMENT_ATTRIBUTE)?.name)
        .isEqualTo(TargetJvmEnvironment.ANDROID)
      assertThat(query.attributes.getAttribute(KotlinPlatformType.attribute)).isEqualTo(KotlinPlatformType.androidJvm)
      assertThat(query.attributes.getAttribute(DocsType.DOCS_TYPE_ATTRIBUTE)?.name).isEqualTo(expectedDocsType)
      assertThat(query.attributes.getAttribute(Category.CATEGORY_ATTRIBUTE)?.name).isEqualTo(Category.DOCUMENTATION)
      assertThat(query.attributes.getAttribute(ArtifactTypeDefinition.ARTIFACT_TYPE_ATTRIBUTE)).isEqualTo(ArtifactTypeDefinition.JAR_TYPE)
      assertThat(query.attributes.getAttribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE)?.name).isEqualTo(LibraryElements.JAR)
      assertThat(query.attributes.getAttribute(Bundling.BUNDLING_ATTRIBUTE)?.name).isEqualTo(Bundling.EXTERNAL)
      assertThat(query.attributes.getAttribute(Usage.USAGE_ATTRIBUTE)?.name).isEqualTo(Usage.JAVA_RUNTIME)
    }
  }

  @Test
  fun testSuiteRuntimeClasspathRoutesToRuntimeConfiguration() {
    val runtimeJar = temporaryFolder.newFile("runtime-only-1.0.jar")
    val runtimeOwner = FakeModuleComponentIdentifier("com.example", "runtime-only", "1.0")
    val runtimeArtifact = resolvedArtifactResult(runtimeOwner, ArtifactType.JAR, runtimeJar)

    val compileQueries = mutableListOf<RecordedQuery>()
    val runtimeQueries = mutableListOf<RecordedQuery>()
    val compileClasspath = mockConfiguration(recordedQueries = compileQueries, artifactsByType = emptyMap())
    val runtimeClasspath =
      mockConfiguration(
        recordedQueries = runtimeQueries,
        artifactsByType = mapOf(ArtifactType.AAR_OR_JAR.type to listOf(runtimeArtifact)),
      )

    val container = testSuiteContainer(compileClasspath = compileClasspath, runtimeClasspath = runtimeClasspath, ideModelV2 = true)

    val resolved = getArtifactsForModelBuilder(container, ConsumedConfigType.RUNTIME_CLASSPATH)

    assertThat(compileQueries).isEmpty()
    assertThat(runtimeQueries.map { it.artifactType })
      .containsExactly(
        ArtifactType.AAR_OR_JAR.type,
        ArtifactType.EXPLODED_AAR_OR_ASAR_INTERFACE_DESCRIPTOR.type,
        ArtifactType.LINT.type,
      )
      .inOrder()
    assertThat(resolved).hasSize(1)
    assertThat(resolved.single().componentIdentifier).isEqualTo(runtimeOwner)
    assertThat(resolved.single().dependencyType).isEqualTo(DependencyType.JAVA)
    PathSubject.assertThat(resolved.single().artifactFile?.toPath()).isEqualTo(runtimeJar.toPath())
  }

  private fun testSuiteContainer(
    compileClasspath: Configuration,
    ideModelV2: Boolean,
    runtimeClasspath: Configuration = mock(),
  ): TestSuiteSourceContainer {
    val options = if (ideModelV2) mapOf(BooleanOption.IDE_BUILD_MODEL_ONLY_V2.propertyName to "true") else emptyMap()
    val projectOptions = ProjectOptions(FakeProviderFactory(FakeProviderFactory.factory, options))
    val suiteClasspath =
      TestSuiteSourceClasspath(
        compileClasspath = compileClasspath,
        runtimeClasspath = runtimeClasspath,
        hostRuntimeClasspath = mock(),
        enginesClasspath = mock<NamedDomainObjectProvider<Configuration>>(),
        layoutlibConsumerId = "debugSuite",
        objectFactory = FakeObjectFactory.factory,
        projectOptions = projectOptions,
      )
    val container = mock<TestSuiteSourceContainer>()
    whenever(container.suiteSourceClasspath).thenReturn(suiteClasspath)
    return container
  }

  private fun mockConfiguration(
    recordedQueries: MutableList<RecordedQuery>,
    artifactsByType: Map<String, List<ResolvedArtifactResult>>,
    failuresByType: Map<String, List<Throwable>> = emptyMap(),
  ): Configuration {
    val configuration = mock<Configuration>()
    val incoming = mock<ResolvableDependencies>()
    whenever(configuration.incoming).thenReturn(incoming)
    whenever(incoming.artifactView(any<Action<in ArtifactView.ViewConfiguration>>())).thenAnswer { invocation ->
      val action = invocation.getArgument<Action<ArtifactView.ViewConfiguration>>(0)
      val attributes = MutableAttributeContainer()
      var filter: Spec<ComponentIdentifier>? = null
      var lenient: Boolean? = null

      val viewConfig = mock<ArtifactView.ViewConfiguration>()
      doAnswer { attrInvocation ->
          val attrAction = attrInvocation.getArgument<Action<AttributeContainer>>(0)
          attrAction.execute(attributes)
          viewConfig
        }
        .whenever(viewConfig)
        .attributes(any<Action<in AttributeContainer>>())
      doAnswer { filterInvocation ->
          @Suppress("UNCHECKED_CAST")
          filter = filterInvocation.getArgument<Spec<ComponentIdentifier>>(0)
          viewConfig
        }
        .whenever(viewConfig)
        .componentFilter(any())
      doAnswer { lenientInvocation ->
          lenient = lenientInvocation.getArgument<Boolean>(0)
          viewConfig
        }
        .whenever(viewConfig)
        .lenient(any())

      action.execute(viewConfig)

      val artifactType = attributes.getAttribute(AndroidArtifacts.ARTIFACT_TYPE)
      recordedQueries.add(RecordedQuery(artifactType, filter, lenient))

      val matchingArtifacts =
        artifactsByType[artifactType].orEmpty().filter { artifact ->
          filter?.isSatisfiedBy(artifact.variant.owner) ?: true
        }
      val failures = failuresByType[artifactType].orEmpty()

      val view = mock<ArtifactView>()
      whenever(view.artifacts).thenReturn(TestArtifactCollection(matchingArtifacts.toMutableSet(), failures.toMutableList()))
      view
    }
    return configuration
  }

  private fun resolvedArtifactResult(
    owner: ComponentIdentifier,
    artifactType: ArtifactType,
    file: File,
  ): ResolvedArtifactResult {
    val attributes = MutableAttributeContainer().apply { attribute(AndroidArtifacts.ARTIFACT_TYPE, artifactType.type) }
    val variant =
      FakeResolvedVariantResult(
        owner = owner,
        attributes = attributes,
        displayName = owner.displayName,
        capabilities = mutableListOf(),
      )
    return TestResolvedArtifactResult(file = file, owner = owner, variant = variant)
  }

  private class TestArtifactCollection(
    private val resolvedArtifacts: MutableSet<ResolvedArtifactResult>,
    private val failures: MutableCollection<Throwable>,
  ) : ArtifactCollection {
    override fun getArtifactFiles(): FileCollection = mock()

    override fun getArtifacts(): MutableSet<ResolvedArtifactResult> = resolvedArtifacts

    override fun getResolvedArtifacts(): Provider<Set<ResolvedArtifactResult>> = FakeProviderFactory.factory.provider { resolvedArtifacts }

    override fun getFailures(): MutableCollection<Throwable> = failures

    override fun iterator(): MutableIterator<ResolvedArtifactResult> = resolvedArtifacts.iterator()
  }

  private class TestResolvedArtifactResult(
    private val file: File,
    private val owner: ComponentIdentifier,
    private val variant: ResolvedVariantResult,
  ) : ResolvedArtifactResult {
    override fun getFile(): File = file

    override fun getType(): Class<out Artifact> = Artifact::class.java

    override fun getId(): ComponentArtifactIdentifier =
      object : ComponentArtifactIdentifier {
        override fun getComponentIdentifier(): ComponentIdentifier = owner

        override fun getDisplayName(): String = owner.displayName
      }

    override fun getVariant(): ResolvedVariantResult = variant

    override fun getAttributes(): AttributeContainer = variant.attributes

    override fun getCapabilities(): Collection<out Capability> = variant.capabilities
  }

  private data class TestProjectComponentIdentifier(
    private val projectPath: String,
    private val buildId: BuildIdentifier = FakeBuildIdentifier(),
  ) : ProjectComponentIdentifier {
    override fun getDisplayName(): String = "project $projectPath"

    override fun getBuild(): BuildIdentifier = buildId

    override fun getProjectPath(): String = projectPath

    override fun getProjectName(): String = projectPath.substringAfterLast(':')

    override fun getBuildTreePath(): String = projectPath
  }

  private class MutableAttributeContainer : AttributeContainer {
    private val map = linkedMapOf<Attribute<*>, Any>()

    override fun getAttributes(): AttributeContainer = this

    override fun keySet(): MutableSet<Attribute<*>> = map.keys

    override fun <T : Any> attribute(key: Attribute<T>, value: T): AttributeContainer {
      map[key] = value
      return this
    }

    @Suppress("UNCHECKED_CAST") override fun <T : Any> getAttribute(key: Attribute<T>): T? = map[key] as? T

    override fun isEmpty(): Boolean = map.isEmpty()

    override fun contains(key: Attribute<*>): Boolean = map.containsKey(key)

    override fun <T : Any> attributeProvider(key: Attribute<T>, provider: Provider<out T>): AttributeContainer {
      map[key] = provider.get()
      return this
    }

    override fun addAllLater(other: AttributeContainer): AttributeContainer {
      for (key in other.keySet()) {
        @Suppress("UNCHECKED_CAST") val value = other.getAttribute(key as Attribute<Any>)
        if (value != null) {
          map[key] = value
        }
      }
      return this
    }

    override fun <T : Named> named(type: Class<T>, name: String): T = FakeObjectFactory.factory.named(type, name)
  }
}
