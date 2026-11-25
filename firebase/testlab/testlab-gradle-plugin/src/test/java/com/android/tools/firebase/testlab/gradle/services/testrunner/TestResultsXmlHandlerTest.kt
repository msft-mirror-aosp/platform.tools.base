/*
 * Copyright (C) 2023 The Android Open Source Project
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

package com.android.tools.firebase.testlab.gradle.services.testrunner

import com.google.common.truth.Truth.assertThat
import java.io.File
import javax.xml.XMLConstants
import javax.xml.transform.TransformerConfigurationException
import javax.xml.transform.TransformerFactory
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mock
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.junit.MockitoJUnit
import org.mockito.junit.MockitoRule
import org.xml.sax.SAXParseException

class TestResultsXmlHandlerTest {

  @get:Rule val mockitoJUnitRule: MockitoRule = MockitoJUnit.rule()

  @get:Rule val temporaryFolderRule = TemporaryFolder()

  @Mock lateinit var device: TestDeviceData

  lateinit var xml: File

  @Before
  fun setup() {
    `when`(device.name).thenReturn("this_is_my_device")

    xml = temporaryFolderRule.newFile()
  }

  @Test
  fun test_updateXml() {
    xml.writeText(
      """
      <?xml version='1.0' encoding='UTF-8'?>
      <testsuite name='' hostname='localhost' tests='1' failures='0' skipped='0' errors='0' time='0.024' timestamp='2023-06-09T17:23:51'>
        <properties />
        <testcase name='testMethod' classname='package.name.ClassName' time='0.024' />
      </testsuite>
      """
        .trimIndent()
    )

    TestRunner.getDefaultHandler(device).updateXml(xml, "variant", "project")

    val expectedFile =
      temporaryFolderRule.newFile().apply {
        writeText(
          """
          <?xml version="1.0" encoding="UTF-8" standalone="no"?><testsuite errors="0" failures="0" hostname="localhost" name="" skipped="0" tests="1" time="0.024" timestamp="2023-06-09T17:23:51">
            <properties><property name="device" value="this_is_my_device"/><property name="flavor" value="variant"/><property name="project" value="project"/></properties>
            <testcase classname="package.name.ClassName" name="testMethod" time="0.024"/>
          </testsuite>
          """
            .trimIndent()
        )
      }

    assertThat(xml.readLines()).isEqualTo(expectedFile.readLines())
  }

  @Test
  fun test_updateXml_rejectsXxeDoctype() {
    val secretFile = temporaryFolderRule.newFile("secret.txt").apply { writeText("TOP_SECRET_TOKEN") }
    xml.writeText(
      """
      <?xml version='1.0' encoding='UTF-8'?>
      <!DOCTYPE testsuite [
        <!ENTITY xxe SYSTEM "${secretFile.toURI()}">
      ]>
      <testsuite name='&xxe;' tests='1'>
        <properties />
      </testsuite>
      """
        .trimIndent()
    )

    assertThrows(SAXParseException::class.java) {
      TestRunner.getDefaultHandler(device).updateXml(xml, "variant", "project")
    }
    assertThat(xml.readText()).doesNotContain("TOP_SECRET_TOKEN")
  }

  @Test
  fun test_configureSafeTransformerFactory_ignoresUnsupportedFeaturesAndAttributes() {
    val factory = mock(TransformerFactory::class.java)
    doThrow(TransformerConfigurationException("unsupported feature"))
      .`when`(factory)
      .setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
    doThrow(IllegalArgumentException("unsupported attribute"))
      .`when`(factory)
      .setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "")
    doThrow(IllegalArgumentException("unsupported attribute"))
      .`when`(factory)
      .setAttribute(XMLConstants.ACCESS_EXTERNAL_STYLESHEET, "")

    val configured = TestRunner.configureSafeTransformerFactory(factory)

    assertThat(configured).isSameInstanceAs(factory)
    verify(factory).setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
    verify(factory).setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "")
    verify(factory).setAttribute(XMLConstants.ACCESS_EXTERNAL_STYLESHEET, "")
  }
}
