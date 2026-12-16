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

package com.android.build.gradle.internal.publishing

import com.android.build.gradle.internal.scope.ArtifactBuiltBy
import com.android.build.gradle.internal.scope.publishArtifactToConfiguration
import com.google.common.truth.Truth.assertThat
import kotlin.test.assertFailsWith
import org.gradle.api.Project
import org.gradle.api.artifacts.Configuration
import org.gradle.api.artifacts.type.ArtifactTypeDefinition
import org.gradle.api.attributes.Category
import org.gradle.api.attributes.CompatibilityCheckDetails
import org.gradle.api.attributes.MultipleCandidatesDetails
import org.gradle.api.attributes.Usage
import org.gradle.api.plugins.JavaBasePlugin
import org.gradle.testfixtures.ProjectBuilder
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Tests for publishing data per test suite: [publishArtifactsByTestSuite] and the rules of [TEST_SUITE_ATTRIBUTE]. */
class TestSuitePublishingTest {

  @get:Rule val temporaryFolder = TemporaryFolder()

  private val rootProject: Project by lazy { ProjectBuilder.builder().withProjectDir(temporaryFolder.newFolder("root")).build() }

  /** The module that publishes. */
  private val project: Project by lazy { ProjectBuilder.builder().withName("module").withParent(rootProject).build() }

  /** A module that depends on [project]. */
  private val consumer: Project by lazy { ProjectBuilder.builder().withName("consumer").withParent(rootProject).build() }

  private val elements: Configuration by lazy {
    project.configurations.create("debugRuntimeElements") {
      it.isCanBeConsumed = true
      it.isCanBeResolved = false
    }
  }

  @Test
  fun publishArtifactsByTestSuite_publishesAVariantPerTestSuite_andOneWithTheArtifactsOfAllOfThem() {
    publishArtifactsByTestSuite(
      elements,
      AndroidArtifacts.ArtifactType.TEST_RESULTS,
      mapOf("UnitTest" to listOf(project.file("unitTest")), "foo" to listOf(project.file("fooHost"), project.file("fooDevice"))),
    )

    val variants = elements.outgoing.variants.associateBy { it.attributes.getAttribute(TEST_SUITE_ATTRIBUTE) }
    assertThat(variants.keys).containsExactly("UnitTest", "foo", ALL_TEST_SUITES)
    assertThat(variants.mapValues { (_, variant) -> variant.artifacts.map { it.file.name } })
      .containsExactly(
        "UnitTest",
        listOf("unitTest"),
        "foo",
        listOf("fooHost", "fooDevice"),
        ALL_TEST_SUITES,
        listOf("unitTest", "fooHost", "fooDevice"),
      )
    for (variant in variants.values) {
      assertThat(variant.artifacts.map { it.type }.distinct()).containsExactly(AndroidArtifacts.ArtifactType.TEST_RESULTS.type)
    }
  }

  @Test
  fun publishArtifactsByTestSuite_withoutArtifacts_publishesNothing() {
    publishArtifactsByTestSuite(elements, AndroidArtifacts.ArtifactType.TEST_RESULTS, emptyMap())

    assertThat(elements.outgoing.variants).isEmpty()
  }

  @Test
  fun publishArtifactsByTestSuite_publishesAnArtifactThatTestSuitesShareOnceInTheVariantOfAllOfThem() {
    // The classes that computing code coverage needs are the same for every test suite of a variant.
    val classes = project.file("classes")
    publishArtifactsByTestSuite(
      elements,
      AndroidArtifacts.ArtifactType.COVERAGE_CLASSES,
      mapOf("UnitTest" to listOf(classes), "foo" to listOf(classes)),
    )

    val variants = elements.outgoing.variants.associateBy { it.attributes.getAttribute(TEST_SUITE_ATTRIBUTE) }
    assertThat(variants.mapValues { (_, variant) -> variant.artifacts.map { it.file.name } })
      .containsExactly("UnitTest", listOf("classes"), "foo", listOf("classes"), ALL_TEST_SUITES, listOf("classes"))
  }

  @Test
  fun publishArtifactsByTestSuite_publishesAnArtifactBuiltByTheTaskOfAnotherProvider() {
    // The directory of the coverage file of the unit tests is published, built by the task of the file.
    val testTask = project.tasks.register("testDebugUnitTest")
    val coverageFile = testTask.map { project.file("coverage/testDebugUnitTest.exec") }
    publishArtifactsByTestSuite(
      elements,
      AndroidArtifacts.ArtifactType.TEST_COVERAGE_DATA,
      mapOf("UnitTest" to listOf(ArtifactBuiltBy(project.provider { project.file("coverage") }, coverageFile))),
    )

    for (variant in elements.outgoing.variants) {
      val artifact = variant.artifacts.single()
      assertThat(artifact.file.name).isEqualTo("coverage")
      assertThat(artifact.type).isEqualTo(AndroidArtifacts.ArtifactType.TEST_COVERAGE_DATA.type)
      assertThat(artifact.buildDependencies.getDependencies(null).map { it.name }).containsExactly("testDebugUnitTest")
    }
  }

  @Test
  fun publishArtifactsByTestSuite_withTheValueOfAllTheTestSuitesAsTheNameOfASuite_fails() {
    val exception =
      assertFailsWith<IllegalArgumentException> {
        publishArtifactsByTestSuite(
          elements,
          AndroidArtifacts.ArtifactType.TEST_RESULTS,
          mapOf(ALL_TEST_SUITES to listOf(project.file("x"))),
        )
      }

    assertThat(exception).hasMessageThat().isEqualTo("'*' isn't a valid test suite name.")
  }

  @Test
  fun registerTestSuiteAttributeRules_registersTheAttributeInTheSchema() {
    val schema = project.dependencies.attributesSchema
    assertThat(schema.hasAttribute(TEST_SUITE_ATTRIBUTE)).isFalse()

    // Each variant of a module publishes its test results, and registers the rules: only the first call adds them.
    registerTestSuiteAttributeRules(schema)
    registerTestSuiteAttributeRules(schema)

    assertThat(schema.hasAttribute(TEST_SUITE_ATTRIBUTE)).isTrue()
  }

  // The rules, as Gradle calls them. Gradle only calls the compatibility rule for values that differ, and takes values that the rule
  // doesn't decide on as incompatible.

  @Test
  fun compatibilityRule_matchesATestSuiteIgnoringCase() {
    assertThat(checkCompatibility(consumer = "unittest", producer = "UnitTest")).isTrue()
    assertThat(checkCompatibility(consumer = "FOO", producer = "foo")).isTrue()
  }

  @Test
  fun compatibilityRule_doesNotMatchAnotherTestSuite() {
    assertThat(checkCompatibility(consumer = "foo", producer = "UnitTest")).isNull()
    assertThat(checkCompatibility(consumer = "foo", producer = "fooBar")).isNull()
  }

  @Test
  fun compatibilityRule_doesNotMatchATestSuiteWithAllTheTestSuites() {
    // A module without the requested test suite doesn't contribute the data of all its test suites.
    assertThat(checkCompatibility(consumer = "foo", producer = ALL_TEST_SUITES)).isNull()
    // A consumer of all the test suites gets the variant of all of them, not one variant per test suite.
    assertThat(checkCompatibility(consumer = ALL_TEST_SUITES, producer = "foo")).isNull()
  }

  @Test
  fun disambiguationRule_forAConsumerWithoutATestSuite_selectsNothing() {
    assertThat(disambiguate(consumer = null, candidates = setOf("UnitTest", "foo", ALL_TEST_SUITES))).isNull()
    assertThat(disambiguate(consumer = null, candidates = setOf("UnitTest", "foo"))).isNull()
  }

  @Test
  fun disambiguationRule_selectsTheTestSuiteWithTheRequestedName_amongThoseThatMatchIgnoringCase() {
    assertThat(disambiguate(consumer = "foo", candidates = setOf("Foo", "foo"))).isEqualTo("foo")
    assertThat(disambiguate(consumer = "Foo", candidates = setOf("Foo", "foo"))).isEqualTo("Foo")
  }

  @Test
  fun disambiguationRule_selectsNothing_whenNoTestSuiteHasTheRequestedName() {
    // The test suites remain ambiguous, and Gradle reports them: the rule doesn't pick one of them arbitrarily.
    assertThat(disambiguate(consumer = "FOO", candidates = setOf("Foo", "foo"))).isNull()
  }

  // The rules, as Gradle applies them when a consumer resolves the artifacts of a module.

  @Test
  fun aConsumerOfATestSuite_getsTheArtifactsOfThatTestSuite() {
    publishTestResults("UnitTest" to listOf("unitTest"), "foo" to listOf("fooHost", "fooDevice"))

    assertThat(resolveTestResults(testSuite = "foo")).containsExactly("fooHost", "fooDevice")
    assertThat(resolveTestResults(testSuite = "UnitTest")).containsExactly("unitTest")
  }

  @Test
  fun aConsumerOfATestSuite_getsItsArtifacts_whateverTheCaseOfItsName() {
    publishTestResults("UnitTest" to listOf("unitTest"), "foo" to listOf("fooHost", "fooDevice"))

    assertThat(resolveTestResults(testSuite = "unittest")).containsExactly("unitTest")
    assertThat(resolveTestResults(testSuite = "FOO")).containsExactly("fooHost", "fooDevice")
  }

  @Test
  fun aConsumerOfATestSuiteThatTheModuleDoesNotHave_getsNothing() {
    publishTestResults("UnitTest" to listOf("unitTest"), "foo" to listOf("fooHost", "fooDevice"))

    // In particular, it doesn't get the artifacts of all the test suites, whose tasks it would then run.
    assertThat(resolveTestResults(testSuite = "bar")).isEmpty()
  }

  @Test
  fun aConsumerOfATestSuite_getsTheOneWithTheRequestedName_whenSeveralMatchIgnoringCase() {
    publishTestResults("foo" to listOf("lowerCase"), "Foo" to listOf("upperCase"))

    assertThat(resolveTestResults(testSuite = "foo")).containsExactly("lowerCase")
    assertThat(resolveTestResults(testSuite = "Foo")).containsExactly("upperCase")
  }

  @Test
  fun aConsumerOfAllTheTestSuites_getsTheArtifactsOfAllOfThem() {
    publishTestResults("UnitTest" to listOf("unitTest"), "foo" to listOf("fooHost", "fooDevice"))

    assertThat(resolveTestResults(testSuite = ALL_TEST_SUITES)).containsExactly("unitTest", "fooHost", "fooDevice")
  }

  @Test
  fun aConsumerWithoutATestSuite_doesNotSelectTestResults() {
    publishTestResults("UnitTest" to listOf("unitTest"), "foo" to listOf("fooHost", "fooDevice"))

    assertFailsWith<Exception> { resolveTestResults(testSuite = null) }
  }

  @Test
  fun aConsumerWithoutArtifactTypeOrTestSuite_doesNotSelectTestResults() {
    // Regression test for b/597476199: a consumer resolving by an unrelated attribute (e.g. a custom Category) with lenient(true) and no
    // artifactType/testSuite must not have TestSuiteDisambiguationRule eliminate non-test-suite variants and select TEST_RESULTS (*).
    project.plugins.apply(JavaBasePlugin::class.java)
    val apiElements =
      project.configurations.create("debugApiElements") {
        it.isCanBeConsumed = true
        it.isCanBeResolved = false
        it.attributes.attribute(Usage.USAGE_ATTRIBUTE, project.objects.named(Usage::class.java, Usage.JAVA_API))
      }
    publishArtifactToConfiguration(apiElements, project.file("apiClasses.jar"), AndroidArtifacts.ArtifactType.CLASSES_JAR)
    elements.attributes.attribute(Usage.USAGE_ATTRIBUTE, project.objects.named(Usage::class.java, Usage.JAVA_RUNTIME))
    publishArtifactToConfiguration(elements, project.file("classes.jar"), AndroidArtifacts.ArtifactType.CLASSES_JAR)
    publishArtifactToConfiguration(elements, project.file("AndroidManifest.xml"), AndroidArtifacts.ArtifactType.MANIFEST)
    publishTestResults("UnitTest" to listOf("unitTest"), "androidTest" to listOf("androidTest"))

    val dependency = consumer.dependencies.project(mapOf("path" to project.path))
    val consumerConfig =
      consumer.configurations.detachedConfiguration(dependency).apply {
        attributes.attribute(Category.CATEGORY_ATTRIBUTE, consumer.objects.named(Category::class.java, "custom-release-artifacts"))
      }
    val lenientView = consumerConfig.incoming.artifactView { it.lenient(true) }

    assertThat(lenientView.files.files).isEmpty()
    assertThat(lenientView.artifacts.failures).isNotEmpty()
  }

  @Test
  fun aConsumerThatDoesNotRegisterTheRules_getsTheArtifactsByTheRulesOfTheModule() {
    publishTestResults("UnitTest" to listOf("unitTest"), "foo" to listOf("fooHost", "fooDevice"))

    assertThat(resolveTestResults(testSuite = "unittest", consumerRegistersTheRules = false)).containsExactly("unitTest")
    assertThat(resolveTestResults(testSuite = "bar", consumerRegistersTheRules = false)).isEmpty()
    assertThat(resolveTestResults(testSuite = ALL_TEST_SUITES, consumerRegistersTheRules = false))
      .containsExactly("unitTest", "fooHost", "fooDevice")
  }

  @Test
  fun filterByTestSuites_matchesIgnoringCaseAndDeduplicatesAllSuites() {
    val bySuite = mapOf("UnitTest" to listOf("shared", "unit"), "hostSuite" to listOf("shared", "host"))

    assertThat(filterByTestSuites(bySuite, setOf("unittest"))).containsExactly("shared", "unit").inOrder()
    assertThat(filterByTestSuites(bySuite, setOf("HOSTSUITE"))).containsExactly("shared", "host").inOrder()
    assertThat(filterByTestSuites(bySuite, setOf(ALL_TEST_SUITES))).containsExactly("shared", "unit", "host").inOrder()
    assertThat(filterByTestSuites(bySuite, setOf("unknown"))).isEmpty()
  }

  /** Whether the compatibility rule finds [consumer] and [producer] compatible, or null if it doesn't decide. */
  private fun checkCompatibility(consumer: String, producer: String): Boolean? {
    var compatible: Boolean? = null
    TestSuiteCompatibilityRule()
      .execute(
        object : CompatibilityCheckDetails<String> {
          override fun getConsumerValue() = consumer

          override fun getProducerValue() = producer

          override fun compatible() {
            compatible = true
          }

          override fun incompatible() {
            compatible = false
          }
        }
      )
    return compatible
  }

  /** The value that the disambiguation rule selects among [candidates] for [consumer], or null if it selects none. */
  private fun disambiguate(consumer: String?, candidates: Set<String>): String? {
    var closestMatch: String? = null
    TestSuiteDisambiguationRule()
      .execute(
        object : MultipleCandidatesDetails<String> {
          override fun getConsumerValue() = consumer

          override fun getCandidateValues() = candidates

          override fun closestMatch(candidate: String) {
            closestMatch = candidate
          }
        }
      )
    return closestMatch
  }

  /** Publishes the test results of [testSuites] from the module, as its variants do: the rules of the attribute are registered in it. */
  private fun publishTestResults(vararg testSuites: Pair<String, List<String>>) {
    registerTestSuiteAttributeRules(project.dependencies.attributesSchema)
    publishArtifactsByTestSuite(
      elements,
      AndroidArtifacts.ArtifactType.TEST_RESULTS,
      testSuites.associate { (testSuite, files) -> testSuite to files.map { project.file(it) } },
    )
  }

  /** The names of the test results that the consumer gets from the module when it requests [testSuite], or no test suite if null. */
  private fun resolveTestResults(testSuite: String?, consumerRegistersTheRules: Boolean = true): List<String> {
    if (consumerRegistersTheRules) registerTestSuiteAttributeRules(consumer.dependencies.attributesSchema)
    val dependency = consumer.dependencies.project(mapOf("path" to project.path, "configuration" to elements.name))
    return consumer.configurations
      .detachedConfiguration(dependency)
      .incoming
      .artifactView { view ->
        view.attributes { attributes ->
          attributes.attribute(ArtifactTypeDefinition.ARTIFACT_TYPE_ATTRIBUTE, AndroidArtifacts.ArtifactType.TEST_RESULTS.type)
          if (testSuite != null) attributes.attribute(TEST_SUITE_ATTRIBUTE, testSuite)
        }
      }
      .files
      .map { it.name }
  }
}
