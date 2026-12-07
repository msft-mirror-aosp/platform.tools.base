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

package com.android.manifmerger

import com.android.utils.XmlUtils
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.w3c.dom.Element

/** Tests for the node id functions in NodeKeys.kt. */
class NodeKeysTest {

  private val model = ManifestModel()

  private val manifest =
    XmlUtils.parseDocument(
      """
      <manifest xmlns:android="http://schemas.android.com/apk/res/android"
          xmlns:dist="http://schemas.android.com/apk/distribution"
          package="com.example">
        <dist:module />
        <uses-feature android:glEsVersion="0x00020000" />
        <queries>
          <provider android:authorities="com.example.auth" />
        </queries>
        <application>
          <activity android:name="com.example.Absolute" />
          <activity android:name=".Relative" />
          <activity android:name="" />
          <activity android:name="com.example.Flagged" android:featureFlag="!my_flag" />
          <activity android:name="com.example.WithFilter">
            <intent-filter>
              <data android:scheme="https" />
              <category android:name="android.intent.category.DEFAULT" />
              <action android:name="android.intent.action.VIEW" />
            </intent-filter>
          </activity>
        </application>
      </manifest>
      """
        .trimIndent(),
      true,
    )

  private fun elements(tagName: String): List<Element> {
    val nodes = manifest.getElementsByTagName(tagName)
    return (0 until nodes.length).map { nodes.item(it) as Element }
  }

  private fun idOf(element: Element): String = nodeIdOf(element, model).toString()

  @Test
  fun noKeyType_idIsTagName() {
    assertThat(idOf(elements("application").single())).isEqualTo("application")
  }

  @Test
  fun attributeKeyedType_appendsKey() {
    assertThat(idOf(elements("activity")[0])).isEqualTo("activity#com.example.Absolute")
  }

  @Test
  fun relativeName_isQualifiedWithPackage() {
    assertThat(idOf(elements("activity")[1])).isEqualTo("activity#com.example.Relative")
  }

  @Test
  fun emptyKey_idIsTagName() {
    assertThat(nodeKeyOf(elements("activity")[2], ManifestModel.NodeTypes.ACTIVITY)).isNull()
    assertThat(idOf(elements("activity")[2])).isEqualTo("activity")
  }

  @Test
  fun featureFlag_isAppendedAfterKey() {
    assertThat(idOf(elements("activity")[3])).isEqualTo("activity#com.example.Flagged#!my_flag")
  }

  @Test
  fun intentFilter_keyIsSortedChildAttributes() {
    assertThat(idOf(elements("intent-filter").single()))
      .isEqualTo(
        "intent-filter#" +
          "action:name:android.intent.action.VIEW" +
          "+category:name:android.intent.category.DEFAULT" +
          "+data:scheme:https"
      )
  }

  @Test
  fun providerInQueries_isKeyedByAuthorities() {
    assertThat(idOf(elements("provider").single())).isEqualTo("provider#com.example.auth")
  }

  @Test
  fun usesFeatureWithoutName_isKeyedByGlEsVersion() {
    assertThat(idOf(elements("uses-feature").single())).isEqualTo("uses-feature#0x00020000")
  }

  @Test
  fun prefixedTag_typeIgnoresPrefixAndIdKeepsIt() {
    val module = elements("dist:module").single()
    assertThat(nodeTypeOf(module, model)).isEqualTo(ManifestModel.NodeTypes.MODULE)
    assertThat(idOf(module)).isEqualTo("dist:module")
  }

  @Test
  fun nodeKeyFromXmlAndOrphanXmlElement_matchNodeIdOf() {
    val all = elements("*")
    assertThat(all).isNotEmpty()
    for (element in all) {
      val expected = nodeIdOf(element, model)
      assertThat(XmlNode.NodeKey.fromXml(element, model)).isEqualTo(expected)
      assertThat(OrphanXmlElement(element, model).id).isEqualTo(expected)
    }
  }
}
