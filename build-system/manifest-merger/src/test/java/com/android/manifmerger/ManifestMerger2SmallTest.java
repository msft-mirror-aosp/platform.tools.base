/*
 * Copyright (C) 2014 The Android Open Source Project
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

package com.android.manifmerger;

import static com.android.SdkConstants.ATTR_ON_DEMAND;
import static com.android.SdkConstants.DIST_URI;
import static com.android.SdkConstants.MANIFEST_ATTR_TITLE;
import static com.android.SdkConstants.TAG_GENERAL_PURPOSE;
import static com.android.SdkConstants.TAG_MODULE;
import static com.android.SdkConstants.TAG_PURPOSE;
import static com.android.SdkConstants.TAG_SPECIFIC_PURPOSE;
import static com.android.manifmerger.ManifestMerger2.Invoker.Feature;

import static com.google.common.truth.Truth.assertThat;

import static junit.framework.TestCase.assertFalse;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.android.AndroidXConstants;
import com.android.SdkConstants;
import com.android.ide.common.xml.XmlFormatPreferences;
import com.android.ide.common.xml.XmlFormatStyle;
import com.android.ide.common.xml.XmlPrettyPrinter;
import com.android.manifmerger.MergingReport.MergedManifestKind;
import com.android.testutils.MockLog;
import com.android.utils.Pair;
import com.android.utils.XmlUtils;

import com.google.common.base.Optional;
import com.google.common.base.Splitter;
import com.google.common.collect.ImmutableMap;
import com.google.common.collect.Lists;
import com.google.common.truth.Truth;

import org.jetbrains.annotations.NotNull;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnit;
import org.mockito.junit.MockitoRule;
import org.w3c.dom.Attr;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;
import java.util.stream.Collectors;

import javax.xml.parsers.ParserConfigurationException;

/** Tests for the {@link ManifestMergerTestUtil} class */
public class ManifestMerger2SmallTest {
    private final ManifestModel mModel = new ManifestModel();

    @Rule public MockitoRule rule = MockitoJUnit.rule();

    @Rule public TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Mock
    private ActionRecorder mActionRecorder;

    @Test
    public void testValidationFailure() throws Exception {

        MockLog mockLog = new MockLog();
        String input =
                "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                        + "    package=\"com.example.lib3\">\n"
                        + "\n"
                        + "    <application android:label=\"@string/lib_name\" />\n"
                        + "\n"
                        + "        <activity android:name=\"activityOne\" "
                        + "             tools:replace=\"exported\"/>\n"
                        + "\n"
                        + "</manifest>";

        File tmpFile = TestUtils.inputAsFile("ManifestMerger2Test_testValidationFailure", input);
        assertTrue(tmpFile.exists());

        try {
            MergingReport mergingReport = ManifestMerger2.newMerger(tmpFile, mockLog,
                    ManifestMerger2.MergeType.APPLICATION).merge();
            assertEquals(MergingReport.Result.ERROR, mergingReport.getResult());
            // check the log complains about the incorrect "tools:replace"
            assertStringPresenceInLogRecords(mergingReport, "tools:replace");
            assertNull(mergingReport.getMergedDocument(MergedManifestKind.MERGED));
        } finally {
            assertTrue(tmpFile.delete());
        }
    }

    @Test
    public void testSkipXmlStringOmitsOnlyMergedString() throws Exception {
        MockLog mockLog = new MockLog();
        String input =
                "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.app\">\n"
                        + "    <application android:label=\"app\"/>\n"
                        + "</manifest>";

        File tmpFile = TestUtils.inputAsFile("testSkipXmlStringOmitsOnlyMergedString", input);
        try {
            MergingReport withString =
                    ManifestMerger2.newMerger(
                                    tmpFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                            .merge();
            assertNotNull(withString.getMergedDocument(MergedManifestKind.MERGED));
            assertNotNull(withString.getMergedXmlDocument(MergedManifestKind.MERGED));

            MergingReport withoutString =
                    ManifestMerger2.newMerger(
                                    tmpFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                            .withFeatures(Feature.SKIP_XML_STRING)
                            .merge();
            assertEquals(MergingReport.Result.SUCCESS, withoutString.getResult());
            assertNull(withoutString.getMergedDocument(MergedManifestKind.MERGED));
            assertNotNull(withoutString.getMergedXmlDocument(MergedManifestKind.MERGED));
        } finally {
            assertTrue(tmpFile.delete());
        }
    }

    @Test
    public void testToolsAnnotationRemoval() throws Exception {

        MockLog mockLog = new MockLog();
        String input =
                "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                        + "    package=\"com.example.lib3\">\n"
                        + "\n"
                        + "    <application android:label=\"@string/lib_name\" "
                        + "         tools:replace=\"label\"/>\n"
                        + "\n"
                        + "</manifest>";

        File tmpFile = TestUtils.inputAsFile("testToolsAnnotationRemoval", input);
        assertTrue(tmpFile.exists());

        try {
            MergingReport mergingReport = ManifestMerger2.newMerger(tmpFile, mockLog,
                    ManifestMerger2.MergeType.APPLICATION)
                    .withFeatures(Feature.REMOVE_TOOLS_DECLARATIONS)
                    .merge();
            assertEquals(MergingReport.Result.WARNING, mergingReport.getResult());
            // ensure tools annotation removal.
            Document xmlDocument =
                    parse(mergingReport.getMergedDocument(MergedManifestKind.MERGED));
            NodeList applications = xmlDocument.getElementsByTagName(SdkConstants.TAG_APPLICATION);
            assertEquals(1, applications.getLength());
            Node replace = applications.item(0).getAttributes()
                    .getNamedItemNS(SdkConstants.TOOLS_URI, "replace");
            assertNull(replace);
        } finally {
            assertTrue(tmpFile.delete());
        }
    }

    @Test
    public void testToolsAnnotationRemovalForLibraries() throws Exception {
        MockLog mockLog = new MockLog();
        String overlay =
                "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                        + "    package=\"com.example.app1\">\n"
                        + "\n"
                        + "    <application android:label=\"@string/lib_name\">\n"
                        + "       <activity tools:node=\"removeAll\">\n"
                        + "        </activity>\n"
                        + "    </application>"
                        + "\n"
                        + "</manifest>";

        File overlayFile = TestUtils.inputAsFile("testToolsAnnotationRemoval", overlay);
        assertTrue(overlayFile.exists());

        String libraryInput =
                "<manifest\n"
                        + "xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "package=\"com.example.app1\">\n"
                        + "\n"
                        + "<application android:name=\"TheApp\" >\n"
                        + "    <!-- Activity to configure widget -->\n"
                        + "    <activity\n"
                        + "            android:icon=\"@drawable/widget_icon\"\n"
                        + "            android:label=\"Configure Widget\"\n"
                        + "            android:name=\"com.example.lib1.WidgetConfigurationUI\"\n"
                        + "            android:theme=\"@style/Theme.WidgetConfigurationUI\" >\n"
                        + "        <intent-filter >\n"
                        + "            <action"
                        + " android:name=\"android.appwidget.action.APPWIDGET_CONFIGURE\" />\n"
                        + "        </intent-filter>\n"
                        + "    </activity>\n"
                        + "</application>\n"
                        + "\n"
                        + "</manifest>";
        File libFile = TestUtils.inputAsFile("testToolsAnnotationRemoval", libraryInput);


        try {
            MergingReport mergingReport =
                    ManifestMerger2.newMerger(libFile, mockLog, ManifestMerger2.MergeType.LIBRARY)
                            .withFeatures(Feature.REMOVE_TOOLS_DECLARATIONS)
                            .addFlavorAndBuildTypeManifest(overlayFile)
                            .merge();
            assertEquals(MergingReport.Result.SUCCESS, mergingReport.getResult());
            // ensure tools annotation removal.
            Document xmlDocument =
                    parse(mergingReport.getMergedDocument(MergedManifestKind.MERGED));
            NodeList applications = xmlDocument.getElementsByTagName(SdkConstants.TAG_ACTIVITY);
            assertEquals(0, applications.getLength());
        } finally {
            assertTrue(overlayFile.delete());
            assertTrue(libFile.delete());
        }
    }

    @Test
    public void testToolsInLibrariesNotMain() throws Exception {
        // Test that BLAME merged document still created when tools: annotations
        // are used in library manifests but not in the main manifest.
        MockLog mockLog = new MockLog();
        String xml =
                "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.app1\">\n"
                        + "\n"
                        + "    <application android:label=\"@string/lib_name\" />\n"
                        + "\n"
                        + "</manifest>";

        File inputFile = TestUtils.inputAsFile("testToolsInLibrariesNotMain", xml);

        String libraryInput =
                "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                        + "    package=\"com.example.lib1\">\n"
                        + "\n"
                        + "    <application android:label=\"@string/lib_name\">\n"
                        + "       <activity tools:node=\"removeAll\">\n"
                        + "        </activity>\n"
                        + "    </application>"
                        + "\n"
                        + "</manifest>";

        File libFile = TestUtils.inputAsFile("testToolsInLibrariesNotMain", libraryInput);

        try {
            MergingReport mergingReport =
                    ManifestMerger2.newMerger(
                                    inputFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                            .withFeatures(Feature.REMOVE_TOOLS_DECLARATIONS)
                            .addLibraryManifest(libFile)
                            .merge();
            assertNotNull(mergingReport.getMergedDocument(MergedManifestKind.BLAME));
        } finally {
            assertTrue(inputFile.delete());
            assertTrue(libFile.delete());
        }
    }

    @Test
    public void testReplaceRequiredWithGeneratedFileForAndroidTest() throws Exception {
        MockLog mockLog = new MockLog();
        String generatedXml =
                "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
                    + "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                    + "    package=\"com.example.mylibrary.test\">\n"
                    + "\n"
                    + "    <uses-sdk android:minSdkVersion=\"36\" android:targetSdkVersion=\"36\""
                    + " />\n"
                    + "\n"
                    + "    <instrumentation"
                    + " android:name=\"androidx.test.runner.AndroidJUnitRunner\"\n"
                    + "                     android:targetPackage=\"com.example.mylibrary.test\"\n"
                    + "                     android:handleProfiling=\"false\"\n"
                    + "                     android:functionalTest=\"false\"\n"
                    + "                     android:label=\"Tests for"
                    + " com.example.mylibrary.test\"/>\n"
                    + "</manifest>";

        File generatedFile = TestUtils.inputAsFile("testReplaceRequiredIsOk", generatedXml);

        String testInput =
                "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    xmlns:tools=\"http://schemas.android.com/tools\""
                        + "    package = \"org.example.test\">\n"
                        + "\n"
                        + "    <application> \n"
                        + "      <uses-library\n"
                        + "            android:name=\"wear-sdk\"\n"
                        + "            android:required=\"false\"\n"
                        + "            tools:replace=\"android:required\" />\n"
                        + "     </application>\n"
                        + "\n"
                        + "</manifest>";

        File testFile = TestUtils.inputAsFile("testReplaceRequiredIsOk", testInput);

        try {
            MergingReport mergingReport =
                    ManifestMerger2.newMerger(
                                    testFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                            .addLibraryManifest(generatedFile)
                            .setNamespace("org.example.adnroidTest")
                            .withFeatures(
                                    ManifestMerger2.Invoker.Feature.DISABLE_REPLACE_WARNING,
                                    ManifestMerger2.Invoker.Feature.DISABLE_MINSDKLIBRARY_CHECK,
                                    ManifestMerger2.Invoker.Feature
                                            .ALLOW_INSTRUMENTATION_FROM_LIBRARIES)
                            .merge();
            assertEquals(MergingReport.Result.SUCCESS, mergingReport.getResult());
        } finally {
            assertTrue(generatedFile.delete());
            assertTrue(testFile.delete());
        }
    }

    @Test
    public void testToolsAnnotationPresence() throws Exception {

        MockLog mockLog = new MockLog();
        String input =
                "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                        + "    package=\"com.example.lib3\">\n"
                        + "\n"
                        + "    <application android:label=\"@string/lib_name\" "
                        + "         tools:replace=\"label\"/>\n"
                        + "\n"
                        + "</manifest>";

        File tmpFile = TestUtils.inputAsFile("testToolsAnnotationRemoval", input);
        assertTrue(tmpFile.exists());

        try {
            MergingReport mergingReport = ManifestMerger2.newMerger(tmpFile, mockLog,
                    ManifestMerger2.MergeType.LIBRARY)
                    .merge();
            assertEquals(MergingReport.Result.WARNING, mergingReport.getResult());
            // ensure tools annotation removal.
            Document xmlDocument =
                    parse(mergingReport.getMergedDocument(MergedManifestKind.MERGED));
            NodeList applications = xmlDocument.getElementsByTagName(SdkConstants.TAG_APPLICATION);
            assertEquals(1, applications.getLength());
            Node replace = applications.item(0).getAttributes()
                    .getNamedItemNS(SdkConstants.TOOLS_URI, "replace");
            assertNotNull(replace);
            assertEquals("tools:replace value not correct", "label", replace.getNodeValue());
        } finally {
            assertTrue(tmpFile.delete());
        }
    }

    /**
     * Regression test for b/474638851.
     *
     * <p>Verifies that the merger is robust against whitespace in {@code tools:replace} attributes.
     * Specifically checks handling of whitespace padding (e.g., " attr1 , attr2 ").
     *
     * <p>Previously, whitespace padding caused the merger to treat " attr1" and "attr1" as distinct
     * keys, leading to a crash when it attempted to merge them. This test ensures the input keys
     * are trimmed and de-duplicated before processing.
     */
    @Test
    public void testToolsReplaceRobustness_WithSpaces() throws Exception {

        MockLog mockLog = new MockLog();

        String mainInput =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                        + "    package=\"com.example.app\">\n"
                        + "    <application android:allowBackup=\"true\" android:label=\"foo\" \n"
                        + "        tools:replace=\"android:allowBackup,  android:label\"/>\n"
                        + "</manifest>";

        String libInput =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                    + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                    + "    package=\"com.example.lib\">\n"
                    + "    <application android:label=\"bar\" tools:replace=\"android:label\"/>\n"
                    + "</manifest>";

        File mainFile = temporaryFolder.newFile("mainManifest.xml");
        File libFile = temporaryFolder.newFile("libManifest.xml");
        Files.writeString(mainFile.toPath(), mainInput);
        Files.writeString(libFile.toPath(), libInput);

        MergingReport mergingReport =
                ManifestMerger2.newMerger(mainFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                        .addLibraryManifest(libFile)
                        .merge();

        assertThat(mergingReport.getResult()).isEqualTo(MergingReport.Result.WARNING);

        // Warning content safety check
        java.util.List<MergingReport.Record> warnings =
                mergingReport.getLoggingRecords().stream()
                        .filter(r -> r.getSeverity() == MergingReport.Record.Severity.WARNING)
                        .collect(java.util.stream.Collectors.toList());

        assertThat(warnings).hasSize(2);
        assertThat(warnings.get(0).getMessage()).contains("tools:replace in library manifest");
        assertThat(warnings.get(0).getMessage()).contains("tools: merge directives");
        assertThat(warnings.get(1).getMessage())
                .contains("application@android:allowBackup was tagged");

        Document xmlDocument = parse(mergingReport.getMergedDocument(MergedManifestKind.MERGED));
        NodeList applications = xmlDocument.getElementsByTagName(SdkConstants.TAG_APPLICATION);

        assertThat(applications.getLength()).named("application tag count").isEqualTo(1);

        Node replaceNode =
                applications
                        .item(0)
                        .getAttributes()
                        .getNamedItemNS(SdkConstants.TOOLS_URI, "replace");
        assertThat(replaceNode).named("tools:replace attribute").isNotNull();

        String replaceValue = replaceNode.getNodeValue();
        Iterable<String> attributes = Splitter.on(',').trimResults().split(replaceValue);

        assertThat(attributes).contains("android:label");
        assertThat(attributes).contains("android:allowBackup");
        assertThat(attributes).hasSize(2);
    }

    @Test
    public void testPackageOverride() throws Exception {
        String xml =
                "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\""
                        + "    package=\"com.foo.old\" >\n"
                        + "    <activity android:name=\"activityOne\"/>\n"
                        + "</manifest>";

        XmlDocument refDocument =
                TestUtils.xmlDocumentFromString(
                        TestUtils.sourceFile(getClass(), "testPackageOverride#xml"), xml, mModel);

        ManifestSystemProperty.Document.PACKAGE.addTo(mActionRecorder, refDocument, "com.bar.new");
        // verify the package value was overridden.
        assertEquals("com.bar.new", refDocument.getRootNode().getXml().getAttribute("package"));
    }

    @Test
    public void testMissingPackageOverride() throws Exception {
        String xml =
                "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\">\n"
                        + "    <activity android:name=\"activityOne\"/>\n"
                        + "</manifest>";

        XmlDocument refDocument =
                TestUtils.xmlDocumentFromString(
                        TestUtils.sourceFile(getClass(), "testMissingPackageOverride#xml"),
                        xml,
                        mModel);

        ManifestSystemProperty.Document.PACKAGE.addTo(mActionRecorder, refDocument, "com.bar.new");
        // verify the package value was added.
        assertEquals("com.bar.new", refDocument.getRootNode().getXml().getAttribute("package"));
    }

    @Test
    public void testAddingSystemProperties() throws Exception {
        String xml = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\">\n"
                + "    <activity android:name=\"activityOne\"/>\n"
                + "</manifest>";

        XmlDocument document =
                TestUtils.xmlDocumentFromString(
                        TestUtils.sourceFile(getClass(), "testAddingSystemProperties#xml"),
                        xml,
                        mModel);

        ManifestSystemProperty.Manifest.VERSION_CODE.addTo(mActionRecorder, document, "101");
        assertEquals("101",
                document.getXml().getDocumentElement().getAttribute("android:versionCode"));

        ManifestSystemProperty.Manifest.VERSION_NAME.addTo(mActionRecorder, document, "1.0.1");
        assertEquals("1.0.1",
                document.getXml().getDocumentElement().getAttribute("android:versionName"));

        ManifestSystemProperty.UsesSdk.MIN_SDK_VERSION.addTo(mActionRecorder, document, "10");
        Element usesSdk = (Element) document.getXml().getElementsByTagName("uses-sdk").item(0);
        assertNotNull(usesSdk);
        assertEquals("10", usesSdk.getAttribute("android:minSdkVersion"));

        ManifestSystemProperty.UsesSdk.TARGET_SDK_VERSION.addTo(mActionRecorder, document, "14");
        usesSdk = (Element) document.getXml().getElementsByTagName("uses-sdk").item(0);
        assertNotNull(usesSdk);
        assertEquals("14", usesSdk.getAttribute("android:targetSdkVersion"));

        ManifestSystemProperty.UsesSdk.MAX_SDK_VERSION.addTo(mActionRecorder, document, "16");
        usesSdk = (Element) document.getXml().getElementsByTagName("uses-sdk").item(0);
        assertNotNull(usesSdk);
        assertEquals("16", usesSdk.getAttribute("android:maxSdkVersion"));
    }

    @Test
    public void testAddingSystemProperties_withDifferentPrefix() throws Exception {
        String xml = ""
                + "<manifest\n"
                + "    xmlns:t=\"http://schemas.android.com/apk/res/android\">\n"
                + "    <activity t:name=\"activityOne\"/>\n"
                + "</manifest>";

        XmlDocument document =
                TestUtils.xmlDocumentFromString(
                        TestUtils.sourceFile(getClass(), "testAddingSystemProperties#xml"),
                        xml,
                        mModel);

        ManifestSystemProperty.Manifest.VERSION_CODE.addTo(mActionRecorder, document, "101");
        // using the non namespace aware API to make sure the prefix is the expected one.
        assertEquals("101",
                document.getXml().getDocumentElement().getAttribute("t:versionCode"));
    }

    @Test
    public void testOverridingSystemProperties() throws Exception {
        String xml =
                "<manifest versionCode=\"34\" versionName=\"3.4\"\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\">\n"
                        + "    <uses-sdk minSdkVersion=\"9\" targetSdkVersion=\".9\"/>\n"
                        + "    <activity android:name=\"activityOne\"/>\n"
                        + "</manifest>";

        XmlDocument document =
                TestUtils.xmlDocumentFromString(
                        TestUtils.sourceFile(getClass(), "testAddingSystemProperties#xml"),
                        xml,
                        mModel);
        // check initial state.
        assertEquals("34", document.getXml().getDocumentElement().getAttribute("versionCode"));
        assertEquals("3.4", document.getXml().getDocumentElement().getAttribute("versionName"));
        Element usesSdk = (Element) document.getXml().getElementsByTagName("uses-sdk").item(0);
        assertNotNull(usesSdk);
        assertEquals("9", usesSdk.getAttribute("minSdkVersion"));
        assertEquals(".9", usesSdk.getAttribute("targetSdkVersion"));

        ManifestSystemProperty.Manifest.VERSION_CODE.addTo(mActionRecorder, document, "101");
        assertEquals("101",
                document.getXml().getDocumentElement().getAttribute("android:versionCode"));

        ManifestSystemProperty.Manifest.VERSION_NAME.addTo(mActionRecorder, document, "1.0.1");
        assertEquals("1.0.1",
                document.getXml().getDocumentElement().getAttribute("android:versionName"));

        ManifestSystemProperty.UsesSdk.MIN_SDK_VERSION.addTo(mActionRecorder, document, "10");
        usesSdk = (Element) document.getXml().getElementsByTagName("uses-sdk").item(0);
        assertNotNull(usesSdk);
        assertEquals("10", usesSdk.getAttribute("android:minSdkVersion"));

        ManifestSystemProperty.UsesSdk.TARGET_SDK_VERSION.addTo(mActionRecorder, document, "14");
        usesSdk = (Element) document.getXml().getElementsByTagName("uses-sdk").item(0);
        assertNotNull(usesSdk);
        assertEquals("14", usesSdk.getAttribute("android:targetSdkVersion"));
    }

    @Test
    public void testPlaceholderSubstitution() throws Exception {
        String xml =
                "<manifest package=\"foo.bar\" versionCode=\"34\" versionName=\"3.4\"\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\">\n"
                        + "    <activity android:name=\".activityOne\""
                        + " android:label=\"${labelName}\"/>\n"
                        + "</manifest>";

        Map<String, Object> placeholders = ImmutableMap.of("labelName", "injectedLabelName");
        MockLog mockLog = new MockLog();
        File inputFile = TestUtils.inputAsFile("testPlaceholderSubstitution", xml);
        try {
            MergingReport mergingReport = ManifestMerger2
                    .newMerger(inputFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                    .setPlaceHolderValues(placeholders)
                    .merge();

            assertTrue(mergingReport.getResult().isSuccess());
            Document document = parse(mergingReport.getMergedDocument(MergedManifestKind.MERGED));
            assertNotNull(document);
            Optional<Element> activityOne =
                    getElementByTypeAndKey(document, "activity", "foo.bar.activityOne");
            assertTrue(activityOne.isPresent());
            Attr label = activityOne.get().getAttributeNodeNS(SdkConstants.ANDROID_URI, "label");
            assertNotNull(label);
            assertEquals("injectedLabelName", label.getValue());
        } finally {
            //noinspection ResultOfMethodCallIgnored
            inputFile.delete();
        }
    }

    @Test
    public void testApplicationIdSubstitution() throws Exception {
        String xml =
                "<manifest package=\"foo\" versionCode=\"34\" versionName=\"3.4\"\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\">\n"
                        + "    <activity android:name=\"${applicationId}.activityOne\"/>\n"
                        + "</manifest>";

        MockLog mockLog = new MockLog();
        File inputFile = TestUtils.inputAsFile("testPlaceholderSubstitution", xml);
        try {
            MergingReport mergingReport =
                    ManifestMerger2.newMerger(
                                    inputFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                            .setOverride(ManifestSystemProperty.Document.PACKAGE, "foo.bar")
                            .merge();

            assertTrue(mergingReport.getResult().isSuccess());
            Document document = parse(mergingReport.getMergedDocument(MergedManifestKind.MERGED));
            assertEquals(
                    "foo.bar",
                    document.getElementsByTagName("manifest")
                            .item(0)
                            .getAttributes()
                            .getNamedItem("package")
                            .getNodeValue());
            Optional<Element> activityOne =
                    getElementByTypeAndKey(document, "activity", "foo.bar.activityOne");
            assertTrue(activityOne.isPresent());
            assertArrayEquals(
                    new Object[] {"activity#foo.bar.activityOne", "manifest"},
                    mergingReport
                            .getActions()
                            .getNodeKeys()
                            .stream()
                            .map(XmlNode.NodeKey::toString)
                            .sorted()
                            .toArray());
        } finally {
            //noinspection ResultOfMethodCallIgnored
            inputFile.delete();
        }
    }

    @Test
    public void testNoApplicationIdValueProvided() throws Exception {
        String xml =
                "<manifest package=\"foo.bar\" versionCode=\"34\" versionName=\"3.4\"\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\">\n"
                        + "    <activity android:name=\"${applicationId}.activityOne\"/>\n"
                        + "</manifest>";

        MockLog mockLog = new MockLog();
        File inputFile = TestUtils.inputAsFile("testPlaceholderSubstitution", xml);
        try {
            MergingReport mergingReport = ManifestMerger2
                    .newMerger(inputFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                    .merge();

            assertTrue(mergingReport.getResult().isSuccess());
            assertNotNull(mergingReport.getMergedDocument(MergedManifestKind.MERGED));
            Document document = parse(mergingReport.getMergedDocument(MergedManifestKind.MERGED));
            assertEquals(
                    "foo.bar",
                    document.getElementsByTagName("manifest")
                            .item(0)
                            .getAttributes()
                            .getNamedItem("package")
                            .getNodeValue());
            Optional<Element> activityOne =
                    getElementByTypeAndKey(document, "activity", "foo.bar.activityOne");
            assertTrue(activityOne.isPresent());
            assertArrayEquals(
                    new Object[] {"activity#foo.bar.activityOne", "manifest"},
                    mergingReport
                            .getActions()
                            .getNodeKeys()
                            .stream()
                            .map(XmlNode.NodeKey::toString)
                            .sorted()
                            .toArray());
        } finally {
            //noinspection ResultOfMethodCallIgnored
            inputFile.delete();
        }
    }

    @Test
    public void testNoFqcnsExtraction() throws Exception {
        String xml =
                "<manifest\n"
                        + "    package=\"com.foo.example\""
                        + "    xmlns:t=\"http://schemas.android.com/apk/res/android\">\n"
                        + "    <activity t:name=\"activityOne\"/>\n"
                        + "    <activity t:name=\"com.foo.bar.example.activityTwo\"/>\n"
                        + "    <activity t:name=\"com.foo.example.activityThree\"/>\n"
                        + "    <application t:name=\".applicationOne\" "
                        + "         t:backupAgent=\"com.foo.example.myBackupAgent\"/>\n"
                        + "</manifest>";

        File inputFile = TestUtils.inputAsFile("testFcqnsExtraction", xml);

        MockLog mockLog = new MockLog();
        MergingReport mergingReport = ManifestMerger2
                .newMerger(inputFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                .merge();

        assertTrue(mergingReport.getResult().isSuccess());
        Document xmlDocument = parse(mergingReport.getMergedDocument(MergedManifestKind.MERGED));
        assertEquals("com.foo.example.activityOne",
                xmlDocument.getElementsByTagName("activity").item(0).getAttributes()
                        .item(0).getNodeValue());
        assertEquals("com.foo.bar.example.activityTwo",
                xmlDocument.getElementsByTagName("activity").item(1).getAttributes()
                        .item(0).getNodeValue());
        assertEquals("com.foo.example.activityThree",
                xmlDocument.getElementsByTagName("activity").item(2).getAttributes()
                        .item(0).getNodeValue());
        assertEquals("com.foo.example.applicationOne",
                xmlDocument.getElementsByTagName("application").item(0).getAttributes()
                        .getNamedItemNS("http://schemas.android.com/apk/res/android", "name")
                        .getNodeValue());
        assertEquals("com.foo.example.myBackupAgent",
                xmlDocument.getElementsByTagName("application").item(0).getAttributes()
                        .getNamedItemNS("http://schemas.android.com/apk/res/android", "backupAgent")
                        .getNodeValue());
    }

    @Test
    public void testFqcnsExtraction() throws Exception {
        String xml =
                "<manifest\n"
                        + "    package=\"com.foo.example\""
                        + "    xmlns:t=\"http://schemas.android.com/apk/res/android\">\n"
                        + "    <activity t:name=\"activityOne\"/>\n"
                        + "    <activity t:name=\"com.foo.bar.example.activityTwo\"/>\n"
                        + "    <activity t:name=\"com.foo.example.activityThree\"/>\n"
                        + "    <activity t:name=\"com.foo.example\"/>"
                        + "    <application t:name=\".applicationOne\" "
                        + "         t:backupAgent=\"com.foo.example.myBackupAgent\"/>\n"
                        + "</manifest>";

        File inputFile = TestUtils.inputAsFile("testFcqnsExtraction", xml);

        MockLog mockLog = new MockLog();
        MergingReport mergingReport = ManifestMerger2
                .newMerger(inputFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                .withFeatures(Feature.EXTRACT_FQCNS)
                .merge();

        assertTrue(mergingReport.getResult().isSuccess());
        Document xmlDocument = parse(mergingReport.getMergedDocument(MergedManifestKind.MERGED));
        assertEquals(
                ".activityOne",
                xmlDocument
                        .getElementsByTagName("activity")
                        .item(0)
                        .getAttributes()
                        .item(0)
                        .getNodeValue());
        assertEquals(
                "com.foo.bar.example.activityTwo",
                xmlDocument
                        .getElementsByTagName("activity")
                        .item(1)
                        .getAttributes()
                        .item(0)
                        .getNodeValue());
        assertEquals(
                ".activityThree",
                xmlDocument
                        .getElementsByTagName("activity")
                        .item(2)
                        .getAttributes()
                        .item(0)
                        .getNodeValue());
        assertEquals(
                "com.foo.example",
                xmlDocument
                        .getElementsByTagName("activity")
                        .item(3)
                        .getAttributes()
                        .item(0)
                        .getNodeValue());
        assertEquals(
                ".applicationOne",
                xmlDocument
                        .getElementsByTagName("application")
                        .item(0)
                        .getAttributes()
                        .getNamedItemNS("http://schemas.android.com/apk/res/android", "name")
                        .getNodeValue());
        assertEquals(
                ".myBackupAgent",
                xmlDocument
                        .getElementsByTagName("application")
                        .item(0)
                        .getAttributes()
                        .getNamedItemNS("http://schemas.android.com/apk/res/android", "backupAgent")
                        .getNodeValue());
    }

    /**
     * Test to ensure that the fully qualified class name extraction uses the namespace specified by
     * {@link ManifestMerger2.Invoker#setNamespace(String)} if it's called.
     *
     * <p>In this test, the "com.foo.bar.example" namespace specified via the manifest's package
     * attribute is overridden by the "com.foo.example" namespace set on the Invoker.
     */
    @Test
    public void testFqcnsExtractionWithNamespace() throws Exception {
        String xml =
                "<manifest\n"
                        + "    package=\"com.foo.bar.example\""
                        + "    xmlns:t=\"http://schemas.android.com/apk/res/android\">\n"
                        + "    <activity t:name=\"activityOne\"/>\n"
                        + "    <activity t:name=\"com.foo.bar.example.activityTwo\"/>\n"
                        + "    <activity t:name=\"com.foo.example.activityThree\"/>\n"
                        + "    <activity t:name=\"com.foo.example\"/>"
                        + "    <application t:name=\".applicationOne\" "
                        + "         t:backupAgent=\"com.foo.example.myBackupAgent\"/>\n"
                        + "</manifest>";

        File inputFile = TestUtils.inputAsFile("testFcqnsExtraction", xml);

        MockLog mockLog = new MockLog();
        MergingReport mergingReport =
                ManifestMerger2.newMerger(inputFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                        .setNamespace("com.foo.example")
                        .withFeatures(Feature.EXTRACT_FQCNS)
                        .merge();

        assertTrue(mergingReport.getResult().isSuccess());
        Document xmlDocument = parse(mergingReport.getMergedDocument(MergedManifestKind.MERGED));
        assertEquals(".activityOne",
                xmlDocument.getElementsByTagName("activity").item(0).getAttributes()
                        .item(0).getNodeValue());
        assertEquals("com.foo.bar.example.activityTwo",
                xmlDocument.getElementsByTagName("activity").item(1).getAttributes()
                        .item(0).getNodeValue());
        assertEquals(".activityThree",
                xmlDocument.getElementsByTagName("activity").item(2).getAttributes()
                        .item(0).getNodeValue());
        assertEquals(
                "com.foo.example",
                xmlDocument
                        .getElementsByTagName("activity")
                        .item(3)
                        .getAttributes()
                        .item(0)
                        .getNodeValue());
        assertEquals(".applicationOne",
                xmlDocument.getElementsByTagName("application").item(0).getAttributes()
                        .getNamedItemNS("http://schemas.android.com/apk/res/android", "name")
                        .getNodeValue());
        assertEquals(".myBackupAgent",
                xmlDocument.getElementsByTagName("application").item(0).getAttributes()
                        .getNamedItemNS("http://schemas.android.com/apk/res/android", "backupAgent")
                        .getNodeValue());
    }

    @Test
    public void testNoPlaceholderReplacement() throws Exception {
        String xml =
                "<manifest\n"
                        + "    package=\"${applicationId}\""
                        + "    xmlns:t=\"http://schemas.android.com/apk/res/android\">\n"
                        + "    <activity t:name=\"activityOne\"/>\n"
                        + "    <application t:name=\".applicationOne\" "
                        + "         t:backupAgent=\"com.foo.example.myBackupAgent\"/>\n"
                        + "</manifest>";

        File inputFile = TestUtils.inputAsFile("testNoPlaceHolderReplacement", xml);

        MockLog mockLog = new MockLog();
        MergingReport mergingReport = ManifestMerger2
                .newMerger(inputFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                .withFeatures(Feature.NO_PLACEHOLDER_REPLACEMENT)
                .merge();

        assertTrue(mergingReport.getResult().isSuccess());
        Document xmlDocument = parse(mergingReport.getMergedDocument(MergedManifestKind.MERGED));
        assertEquals("${applicationId}",
                xmlDocument.getElementsByTagName("manifest")
                        .item(0).getAttributes().getNamedItem("package").getNodeValue());
    }

    @Test
    public void testReplaceInputStream() throws Exception {
        // This test is identical to testNoPlaceholderReplacement but instead
        // of reading from a string, we test the ManifestMerger's ability to
        // supply a custom input stream
        final String xml =
                "<manifest\n"
                        + "    package=\"${applicationId}\""
                        + "    xmlns:t=\"http://schemas.android.com/apk/res/android\">\n"
                        + "    <activity t:name=\"activityOne\"/>\n"
                        + "    <application t:name=\".applicationOne\" "
                        + "         t:backupAgent=\"com.foo.example.myBackupAgent\"/>\n"
                        + "</manifest>";
        String staleContent = "<manifest />";

        // Note: disk content is wrong/stale; make sure we read the live content instead
        File inputFile = TestUtils.inputAsFile("testNoPlaceHolderReplacement", staleContent);

        MockLog mockLog = new MockLog();
        MergingReport mergingReport = ManifestMerger2
                .newMerger(inputFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                .withFeatures(Feature.NO_PLACEHOLDER_REPLACEMENT)
                .withFileStreamProvider(new ManifestMerger2.FileStreamProvider() {
                    @Override
                    protected InputStream getInputStream(@NotNull File file)
                            throws FileNotFoundException {
                        return new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8));
                    }
                })
                .merge();

        assertTrue(mergingReport.getResult().isSuccess());
        Document xmlDocument = parse(mergingReport.getMergedDocument(MergedManifestKind.MERGED));
        assertEquals("${applicationId}",
                xmlDocument.getElementsByTagName("manifest")
                        .item(0).getAttributes().getNamedItem("package").getNodeValue());
    }

    @Test
    public void testOverlayOnMainMerge() throws Exception {
        String xmlInput =
                "<manifest\n"
                        + "    package=\"com.foo.example\""
                        + "    xmlns:t=\"http://schemas.android.com/apk/res/android\">\n"
                        + "    <activity t:name=\"activityOne\"/>\n"
                        + "    <application t:name=\".applicationOne\" "
                        + "         t:backupAgent=\"com.foo.example.myBackupAgent\"/>\n"
                        + "</manifest>";

        String xmlToMerge =
                "<manifest\n"
                        + "    xmlns:t=\"http://schemas.android.com/apk/res/android\">\n"
                        + "    <application>\n"
                        + "        <activity t:name=\"activityTwo\"/>\n"
                        + "    </application>\n"
                        + "</manifest>";

        File inputFile = TestUtils.inputAsFile("testOverlayOnMainMerge1", xmlInput);
        File overlayFile = TestUtils.inputAsFile("testOverlayOnMainMerge2", xmlToMerge);

        MockLog mockLog = new MockLog();
        MergingReport mergingReport =
                ManifestMerger2.newMerger(inputFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                        .withFeatures(Feature.EXTRACT_FQCNS, Feature.NO_PLACEHOLDER_REPLACEMENT)
                        .addFlavorAndBuildTypeManifest(overlayFile)
                        .merge();

        assertTrue(mergingReport.getResult().isSuccess());
        Document xmlDocument = parse(mergingReport.getMergedDocument(MergedManifestKind.MERGED));
        assertEquals("com.foo.example", xmlDocument.getElementsByTagName("manifest")
          .item(0).getAttributes().getNamedItem("package").getNodeValue());

        NodeList activityList = xmlDocument.getElementsByTagName("activity");
        assertEquals(
                ".activityOne",
                activityList.item(0).getAttributes().getNamedItem("t:name").getNodeValue());
        assertEquals(
                ".activityTwo",
                activityList.item(1).getAttributes().getNamedItem("t:name").getNodeValue());
    }

    @Test
    public void testOverlayOnOverlayMerge() throws Exception {
        String xmlInput =
                "<manifest\n"
                        + "    xmlns:t=\"http://schemas.android.com/apk/res/android\">\n"
                        + "    <activity t:name=\"activityOne\"/>\n"
                        + "    <application t:name=\".applicationOne\" "
                        + "         t:backupAgent=\"com.foo.example.myBackupAgent\"/>\n"
                        + "</manifest>";

        String xmlToMerge =
                "<manifest\n"
                        + "    xmlns:t=\"http://schemas.android.com/apk/res/android\">\n"
                        + "    <application>\n"
                        + "        <activity t:name=\"activityTwo\"/>\n"
                        + "    </application>\n"
                        + "</manifest>";

        File inputFile = TestUtils.inputAsFile("testOverlayOnOverlayMerge1", xmlInput);
        File overlayFile = TestUtils.inputAsFile("testOverlayOnOverlayMerge2", xmlToMerge);

        MockLog mockLog = new MockLog();
        MergingReport mergingReport =
                ManifestMerger2.newMerger(inputFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                        .withFeatures(Feature.EXTRACT_FQCNS, Feature.NO_PLACEHOLDER_REPLACEMENT)
                        .addFlavorAndBuildTypeManifest(overlayFile)
                        .asType(XmlDocument.Type.OVERLAY)
                        .merge();

        assertTrue(mergingReport.getResult().isSuccess());
        Document xmlDocument = parse(mergingReport.getMergedDocument(MergedManifestKind.MERGED));

        NodeList activityList = xmlDocument.getElementsByTagName("activity");
        assertEquals(
                ".activityOne",
                activityList.item(0).getAttributes().getNamedItem("t:name").getNodeValue());
        assertEquals(
                ".activityTwo",
                activityList.item(1).getAttributes().getNamedItem("t:name").getNodeValue());
    }

    @Test
    public void testMergeWithImpliedPreviewTargetSdk() throws Exception {
        // sdk version "foo" is acting as a preview code.
        String xmlInput =
                "<manifest\n"
                        + "    package=\"foo.main\""
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\">\n"
                        + "    <uses-sdk android:minSdkVersion=\"foo\"\n"
                        + "        android:targetSdkVersion=\"24\"/>\n"
                        + "</manifest>";

        String xmlToMerge =
                "<manifest\n"
                        + "    package=\"lib\""
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\">\n"
                        + "    <uses-sdk android:minSdkVersion=\"foo\"/>\n"
                        + "</manifest>";

        File inputFile = TestUtils.inputAsFile("testImpliedTargetSdk1", xmlInput);
        File libFile = TestUtils.inputAsFile("testImpliedTargetSdk2", xmlToMerge);

        MockLog mockLog = new MockLog();
        MergingReport mergingReport =
                ManifestMerger2.newMerger(inputFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                        .addLibraryManifest(libFile)
                        .withFeatures(ManifestMerger2.Invoker.Feature.USES_SDK_IN_MANIFEST_LENIENT_HANDLING) // b/428152369 Lenient manifest handling until tests adapter for AGP 9.0 requirements.
                        .merge();

        assertTrue(mergingReport.getResult().isSuccess());
        Document document = parse(mergingReport.getMergedDocument(MergedManifestKind.MERGED));
        assertEquals(
                "foo",
                document.getElementsByTagName(SdkConstants.TAG_USES_SDK)
                        .item(0)
                        .getAttributes()
                        .getNamedItemNS(SdkConstants.ANDROID_URI, SdkConstants.ATTR_MIN_SDK_VERSION)
                        .getNodeValue());
        assertEquals(
                "24",
                document.getElementsByTagName(SdkConstants.TAG_USES_SDK)
                        .item(0)
                        .getAttributes()
                        .getNamedItemNS(
                                SdkConstants.ANDROID_URI, SdkConstants.ATTR_TARGET_SDK_VERSION)
                        .getNodeValue());
    }


    /**
     * If android:hasCode is set in a lower priority manifest, but not in the higher priority
     * overlay, we want the hasCode setting from the lower priority manifest to be merged in, so
     * that users only have to set it once in the main manifest if all their variants have no code.
     * This test matches the existing behavior.
     */
    @Test
    public void testWhenHasCodeIsFalseInMainAndUnspecifiedInOverlay() throws Exception {
        String input =
                "<manifest\n"
                        + "    package=\"com.foo.bar\""
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\">\n"
                        + "    <application android:hasCode=\"false\"/>\n"
                        + "</manifest>";

        String overlay =
                "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\">\n"
                        + "    <application/>\n"
                        + "</manifest>";

        File inputFile = TestUtils.inputAsFile("testHasCode1Input", input);
        File overlayFile = TestUtils.inputAsFile("testHasCode1Overlay", overlay);

        MockLog mockLog = new MockLog();
        MergingReport mergingReport =
                ManifestMerger2.newMerger(inputFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                        .addFlavorAndBuildTypeManifest(overlayFile)
                        .merge();

        assertTrue(mergingReport.getResult().isSuccess());
        Document xmlDocument = parse(mergingReport.getMergedDocument(MergedManifestKind.MERGED));

        NodeList applications = xmlDocument.getElementsByTagName(SdkConstants.TAG_APPLICATION);
        assertEquals(1, applications.getLength());
        Node application = applications.item(0);
        // verify hasCode is false.
        NamedNodeMap applicationAttributes = application.getAttributes();
        assertThat(
                        Boolean.parseBoolean(
                                applicationAttributes
                                        .getNamedItemNS(
                                                SdkConstants.ANDROID_URI,
                                                SdkConstants.ATTR_HAS_CODE)
                                        .getNodeValue()))
                .isFalse();
    }

    /**
     * If android:hasCode is set in lower and higher priority manifests, we want the hasCode setting
     * to be merged with an OR merging policy, to allow for a module with some variants having code
     * and some not.
     */
    @Test
    public void testWhenHasCodeIsFalseInMainAndTrueInOverlay() throws Exception {
        String input =
                "<manifest\n"
                        + "    package=\"com.foo.bar\""
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\">\n"
                        + "    <application android:hasCode=\"false\"/>\n"
                        + "</manifest>";

        String overlay =
                "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\">\n"
                        + "    <application android:hasCode=\"true\"/>\n"
                        + "</manifest>";

        File inputFile = TestUtils.inputAsFile("testHasCode2Input", input);
        File overlayFile = TestUtils.inputAsFile("testHasCode2Overlay", overlay);

        MockLog mockLog = new MockLog();
        MergingReport mergingReport =
                ManifestMerger2.newMerger(inputFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                        .addFlavorAndBuildTypeManifest(overlayFile)
                        .merge();

        assertTrue(mergingReport.getResult().isSuccess());
        Document xmlDocument = parse(mergingReport.getMergedDocument(MergedManifestKind.MERGED));

        NodeList applications = xmlDocument.getElementsByTagName(SdkConstants.TAG_APPLICATION);
        assertEquals(1, applications.getLength());
        Node application = applications.item(0);
        // verify hasCode is true.
        NamedNodeMap applicationAttributes = application.getAttributes();
        assertThat(
                        Boolean.parseBoolean(
                                applicationAttributes
                                        .getNamedItemNS(
                                                SdkConstants.ANDROID_URI,
                                                SdkConstants.ATTR_HAS_CODE)
                                        .getNodeValue()))
                .isTrue();
    }

    /** android:hasCode should never be merged from a library (or feature) module. */
    @Test
    public void testThatHasCodeFromLibraryIsNotMerged() throws Exception {
        String input =
                "<manifest\n"
                        + "    package=\"com.foo.bar\""
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\">\n"
                        + "    <application/>\n"
                        + "</manifest>";

        String library =
                "<manifest\n"
                        + "    package=\"com.foo.baz\""
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\">\n"
                        + "    <application android:hasCode=\"false\"/>\n"
                        + "</manifest>";

        File inputFile = TestUtils.inputAsFile("testHasCode3Input", input);
        File libraryFile = TestUtils.inputAsFile("testHasCode3Library", library);

        MockLog mockLog = new MockLog();
        MergingReport mergingReport =
                ManifestMerger2.newMerger(inputFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                        .addLibraryManifest(libraryFile)
                        .merge();

        assertTrue(mergingReport.getResult().isSuccess());
        Document xmlDocument = parse(mergingReport.getMergedDocument(MergedManifestKind.MERGED));

        NodeList applications = xmlDocument.getElementsByTagName(SdkConstants.TAG_APPLICATION);
        assertEquals(1, applications.getLength());
        Node application = applications.item(0);
        // verify hasCode is unspecified.
        NamedNodeMap applicationAttributes = application.getAttributes();
        assertThat(
                        applicationAttributes.getNamedItemNS(
                                SdkConstants.ANDROID_URI, SdkConstants.ATTR_HAS_CODE))
                .isNull();
    }

    /** dist:module should be merged from an overlay module. */
    @Test
    public void testThatDistModuleFromOverlayIsMerged() throws Exception {
        String input =
                "<manifest\n"
                        + "    package=\"com.foo.bar\""
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\">\n"
                        + "    <application android:hasCode=\"false\"/>\n"
                        + "</manifest>";

        String overlay =
                "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    xmlns:dist=\"http://schemas.android.com/apk/distribution\">\n"
                        + "    <dist:module dist:onDemand=\"true\" dist:title=\"foo\">\n"
                        + "        <dist:fusing dist:include=\"true\" />\n"
                        + "    </dist:module>\n"
                        + "    <application/>\n"
                        + "</manifest>";

        File inputFile = TestUtils.inputAsFile("testDistModule1Input", input);
        File overlayFile = TestUtils.inputAsFile("testDistModule1Overlay", overlay);

        MockLog mockLog = new MockLog();
        MergingReport mergingReport =
                ManifestMerger2.newMerger(inputFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                        .addFlavorAndBuildTypeManifest(overlayFile)
                        .merge();

        assertThat(mergingReport.getResult().isSuccess()).isTrue();
        Document xmlDocument = parse(mergingReport.getMergedDocument(MergedManifestKind.MERGED));

        NodeList modules = xmlDocument.getElementsByTagNameNS(DIST_URI, TAG_MODULE);
        assertThat(modules.getLength()).isEqualTo(1);
        Node module = modules.item(0);
        // verify module is as expected
        NamedNodeMap moduleAttributes = module.getAttributes();
        assertThat(
                        Boolean.parseBoolean(
                                moduleAttributes
                                        .getNamedItemNS(DIST_URI, ATTR_ON_DEMAND)
                                        .getNodeValue()))
                .isTrue();
        assertThat(moduleAttributes.getNamedItemNS(DIST_URI, MANIFEST_ATTR_TITLE).getNodeValue())
                .isEqualTo("foo");
        NodeList moduleChildNodes = module.getChildNodes();
        // moduleChildNodes.getLength() is 3 because of 2 child attributes and 1 child element.
        assertThat(moduleChildNodes.getLength()).isEqualTo(3);
    }

    /** dist:module should never be merged from a library (or feature) module. */
    @Test
    public void testThatDistModuleFromLibraryIsNotMerged() throws Exception {
        String input =
                "<manifest\n"
                        + "    package=\"com.foo.bar\""
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\">\n"
                        + "    <application/>\n"
                        + "</manifest>";

        String library =
                "<manifest\n"
                        + "    package=\"com.foo.baz\""
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    xmlns:dist=\"http://schemas.android.com/apk/distribution\">\n"
                        + "    <dist:module dist:onDemand=\"true\" dist:title=\"foo\">\n"
                        + "        <dist:fusing dist:include=\"true\" />\n"
                        + "    </dist:module>\n"
                        + "    <application/>\n"
                        + "</manifest>";

        File inputFile = TestUtils.inputAsFile("testDistModule2Input", input);
        File libraryFile = TestUtils.inputAsFile("testDistModule2Library", library);

        MockLog mockLog = new MockLog();
        MergingReport mergingReport =
                ManifestMerger2.newMerger(inputFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                        .addLibraryManifest(libraryFile)
                        .merge();

        assertThat(mergingReport.getResult().isSuccess()).isTrue();
        Document xmlDocument = parse(mergingReport.getMergedDocument(MergedManifestKind.MERGED));

        NodeList modules = xmlDocument.getElementsByTagNameNS(DIST_URI, TAG_MODULE);
        assertThat(modules.getLength()).isEqualTo(0);
    }

    @Test
    public void testAddingTestOnlyAttribute() throws Exception {
        String xml =
                "<manifest\n"
                        + "    package=\"com.foo.bar\""
                        + "    xmlns:t=\"http://schemas.android.com/apk/res/android\">\n"
                        + "    <activity t:name=\"activityOne\"/>\n"
                        + "    <application t:name=\".applicationOne\" "
                        + "         t:backupAgent=\"com.foo.example.myBackupAgent\"/>\n"
                        + "</manifest>";

        File inputFile = TestUtils.inputAsFile("testNoPlaceHolderReplacement", xml);

        MockLog mockLog = new MockLog();
        MergingReport mergingReport = ManifestMerger2
                .newMerger(inputFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                .withFeatures(Feature.TEST_ONLY)
                .merge();

        assertTrue(mergingReport.getResult().isSuccess());
        String xmlText = mergingReport.getMergedDocument(MergedManifestKind.MERGED);
        Document xmlDocument = parse(xmlText);
        assertEquals("true",
                xmlDocument.getElementsByTagName(SdkConstants.TAG_APPLICATION)
                        .item(0).getAttributes()
                        .getNamedItemNS(SdkConstants.ANDROID_URI, SdkConstants.ATTR_TEST_ONLY)
                        .getNodeValue());
    }

    @Test
    public void testAddingDebuggableAttribute() throws Exception {
        String xml =
                "<manifest\n"
                        + "    package=\"com.foo.bar\""
                        + "    xmlns:t=\"http://schemas.android.com/apk/res/android\">\n"
                        + "    <activity t:name=\"activityOne\"/>\n"
                        + "    <application t:name=\".applicationOne\" "
                        + "         t:backupAgent=\"com.foo.example.myBackupAgent\"/>\n"
                        + "</manifest>";

        File inputFile = TestUtils.inputAsFile("testAddingDebuggableAttribute", xml);

        MockLog mockLog = new MockLog();
        MergingReport mergingReport =
                ManifestMerger2.newMerger(inputFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                        .withFeatures(Feature.DEBUGGABLE)
                        .merge();

        assertTrue(mergingReport.getResult().isSuccess());
        String xmlText = mergingReport.getMergedDocument(MergedManifestKind.MERGED);
        Document xmlDocument = parse(xmlText);
        assertEquals(
                "true",
                xmlDocument
                        .getElementsByTagName(SdkConstants.TAG_APPLICATION)
                        .item(0)
                        .getAttributes()
                        .getNamedItemNS(SdkConstants.ANDROID_URI, SdkConstants.ATTR_DEBUGGABLE)
                        .getNodeValue());
    }

    @Test
    public void testAddingMultiDexApplicationWhenMissing() throws Exception {
        doTestAddingMultiDexApplicationWhenMissing(true);
        doTestAddingMultiDexApplicationWhenMissing(false);
    }

    private void doTestAddingMultiDexApplicationWhenMissing(boolean useAndroidX) throws Exception {
        String xml =
                "<manifest\n"
                        + "    package=\"com.foo.bar\""
                        + "    xmlns:t=\"http://schemas.android.com/apk/res/android\">\n"
                        + "    <activity t:name=\"activityOne\"/>\n"
                        + "    <application"
                        + "         t:backupAgent=\"com.foo.example.myBackupAgent\"/>\n"
                        + "</manifest>";

        File inputFile = TestUtils.inputAsFile("testAddingDebuggableAttribute", xml);

        MockLog mockLog = new MockLog();
        MergingReport mergingReport =
                ManifestMerger2.newMerger(inputFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                        .withFeatures(
                                useAndroidX
                                        ? Feature.ADD_ANDROIDX_MULTIDEX_APPLICATION_IF_NO_NAME
                                        : Feature.ADD_SUPPORT_MULTIDEX_APPLICATION_IF_NO_NAME)
                        .merge();

        assertTrue(mergingReport.getResult().isSuccess());
        String xmlText = mergingReport.getMergedDocument(MergedManifestKind.MERGED);
        Document xmlDocument = parse(xmlText);
        assertEquals(
                useAndroidX
                        ? AndroidXConstants.MULTI_DEX_APPLICATION.newName()
                        : AndroidXConstants.MULTI_DEX_APPLICATION.oldName(),
                xmlDocument
                        .getElementsByTagName(SdkConstants.TAG_APPLICATION)
                        .item(0)
                        .getAttributes()
                        .getNamedItemNS(SdkConstants.ANDROID_URI, SdkConstants.ATTR_NAME)
                        .getNodeValue());
    }

    @Test
    public void testAddingMultiDexApplicationNotAddedWhenPresent() throws Exception {
        String xml =
                "<manifest\n"
                        + "    package=\"com.foo.bar\""
                        + "    xmlns:t=\"http://schemas.android.com/apk/res/android\">\n"
                        + "    <activity t:name=\"activityOne\"/>\n"
                        + "    <application t:name=\".applicationOne\" "
                        + "         t:backupAgent=\"com.foo.example.myBackupAgent\"/>\n"
                        + "</manifest>";

        File inputFile = TestUtils.inputAsFile("testAddingDebuggableAttribute", xml);

        MockLog mockLog = new MockLog();
        MergingReport mergingReport =
                ManifestMerger2.newMerger(inputFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                        .withFeatures(Feature.ADD_ANDROIDX_MULTIDEX_APPLICATION_IF_NO_NAME)
                        .merge();

        assertTrue(mergingReport.getResult().isSuccess());
        String xmlText = mergingReport.getMergedDocument(MergedManifestKind.MERGED);
        Document xmlDocument = parse(xmlText);
        assertEquals(
                "com.foo.bar.applicationOne",
                xmlDocument
                        .getElementsByTagName(SdkConstants.TAG_APPLICATION)
                        .item(0)
                        .getAttributes()
                        .getNamedItemNS(SdkConstants.ANDROID_URI, SdkConstants.ATTR_NAME)
                        .getNodeValue());
    }

    @Test
    public void testInternetPermissionAdded() throws Exception {
        String xml =
                "<manifest\n"
                        + "    package=\"foo.bar\""
                        + "    xmlns:t=\"http://schemas.android.com/apk/res/android\">\n"
                        + "    <activity t:name=\"activityOne\"/>\n"
                        + "    <uses-permission t:name=\"android.permission.RECEIVE_SMS\"/>\n"
                        + "    <application t:name=\".applicationOne\" "
                        + "         t:backupAgent=\"com.foo.example.myBackupAgent\"/>\n"
                        + "</manifest>";

        File inputFile = TestUtils.inputAsFile("testInternetPermissionAdded", xml);

        MockLog mockLog = new MockLog();
        MergingReport mergingReport =
                ManifestMerger2.newMerger(inputFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                        .withFeatures(Feature.ADVANCED_PROFILING)
                        .merge();

        assertTrue(mergingReport.getResult().isSuccess());
        Document xmlDocument = parse(mergingReport.getMergedDocument(MergedManifestKind.MERGED));
        NodeList nodes = xmlDocument.getElementsByTagName("uses-permission");
        assertEquals(2, nodes.getLength());
        assertEquals(
                "android.permission.RECEIVE_SMS",
                nodes.item(0).getAttributes().getNamedItem("t:name").getNodeValue());
        assertEquals(
                "android.permission.INTERNET",
                nodes.item(1).getAttributes().getNamedItem("t:name").getNodeValue());
    }

    @Test
    public void testInternetPermissionNotDupped() throws Exception {
        String xml =
                "<manifest\n"
                        + "    package=\"foo.bar\""
                        + "    xmlns:t=\"http://schemas.android.com/apk/res/android\">\n"
                        + "    <uses-permission t:name=\"android.permission.INTERNET\"/>\n"
                        + "    <uses-permission t:name=\"android.permission.RECEIVE_SMS\"/>\n"
                        + "    <activity t:name=\"activityOne\"/>\n"
                        + "    <application t:name=\".applicationOne\" "
                        + "         t:backupAgent=\"com.foo.example.myBackupAgent\"/>\n"
                        + "</manifest>";

        File inputFile = TestUtils.inputAsFile("testInternetPermissionNotDupped", xml);

        MockLog mockLog = new MockLog();
        MergingReport mergingReport =
                ManifestMerger2.newMerger(inputFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                        .withFeatures(Feature.ADVANCED_PROFILING)
                        .merge();

        assertTrue(mergingReport.getResult().isSuccess());
        Document xmlDocument = parse(mergingReport.getMergedDocument(MergedManifestKind.MERGED));
        NodeList nodes = xmlDocument.getElementsByTagName("uses-permission");
        assertEquals(2, nodes.getLength());
        assertEquals(
                "android.permission.INTERNET",
                nodes.item(0).getAttributes().getNamedItem("t:name").getNodeValue());
        assertEquals(
                "android.permission.RECEIVE_SMS",
                nodes.item(1).getAttributes().getNamedItem("t:name").getNodeValue());
    }

    @Test
    public void testGeneralAndSpecificPurposeAdded() throws Exception {
        String xml =
                "<manifest\n"
                        + "    package=\"foo.bar\""
                        + "    xmlns:t=\"http://schemas.android.com/apk/res/android\">\n"
                        + "    <activity t:name=\"activityOne\"/>\n"
                        + "    <uses-permission t:name=\"android.permission.USE_FOO\">\n"
                        + "      <general-purpose t:name=\"purpose1\" t:minSdkVersion=\"15\"/>\n"
                        + "      <specific-purpose t:name=\"purpose2\" t:maxSdkVersion=\"30\"/>\n"
                        + "    </uses-permission>\n"
                        + "    <application t:name=\".applicationOne\" "
                        + "         t:backupAgent=\"com.foo.example.myBackupAgent\"/>\n"
                        + "</manifest>";

        File inputFile = TestUtils.inputAsFile("testGeneralAndSpecificPurposeAdded", xml);

        MockLog mockLog = new MockLog();
        MergingReport mergingReport =
                ManifestMerger2.newMerger(inputFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                        .withFeatures(Feature.ADVANCED_PROFILING)
                        .merge();

        assertTrue(mergingReport.getResult().isSuccess());
        Document xmlDocument = parse(mergingReport.getMergedDocument(MergedManifestKind.MERGED));
        NodeList nodes = xmlDocument.getElementsByTagName("uses-permission");
        assertEquals(2, nodes.getLength());
        Node userPermission = nodes.item(0);
        assertEquals(
                "android.permission.USE_FOO",
                userPermission.getAttributes().getNamedItem("t:name").getNodeValue());

        NodeList generalPurposeNodes =
                ((Element) userPermission).getElementsByTagName(TAG_GENERAL_PURPOSE);
        assertEquals(1, generalPurposeNodes.getLength());
        assertEquals(
                "purpose1",
                generalPurposeNodes.item(0).getAttributes().getNamedItem("t:name").getNodeValue());
        assertEquals(
                "15",
                generalPurposeNodes
                        .item(0)
                        .getAttributes()
                        .getNamedItem("t:minSdkVersion")
                        .getNodeValue());

        NodeList specificPurposeNodes =
                ((Element) userPermission).getElementsByTagName(TAG_SPECIFIC_PURPOSE);
        assertEquals(1, specificPurposeNodes.getLength());
        assertEquals(
                "purpose2",
                specificPurposeNodes.item(0).getAttributes().getNamedItem("t:name").getNodeValue());
        assertEquals(
                "30",
                specificPurposeNodes
                        .item(0)
                        .getAttributes()
                        .getNamedItem("t:maxSdkVersion")
                        .getNodeValue());
    }

    @Test
    public void testMergingGeneralPurposeTagsInUsesPermission() throws Exception {
        checkMergingMultiPurposeTags(TAG_GENERAL_PURPOSE);
    }

    @Test
    public void testMergingSpecificPurposeTagsInUsesPermission() throws Exception {
        checkMergingMultiPurposeTags(TAG_SPECIFIC_PURPOSE);
    }

    @Test
    public void testGeneralPurposeTagsInMultipleUsesPermissions() throws Exception {
        checkPurposeInMultipleUsesPermissions(TAG_GENERAL_PURPOSE);
    }

    @Test
    public void testSpecificPurposeTagsInMultipleUsesPermissions() throws Exception {
        checkPurposeInMultipleUsesPermissions(TAG_SPECIFIC_PURPOSE);
    }

    @Test
    public void testPurposeStringAttribute() throws Exception {
        MockLog mockLog = new MockLog();
        String appInput =
                "<manifest\n"
                        + "    xmlns:t=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                        + "    package=\"com.example.app1\">\n"
                        + "\n"
                        + "    <uses-permission t:name=\"a\" t:purposeString = \"Purpose A App\">\n"
                        + "    </uses-permission>\n"
                        + "\n"
                        + "    <uses-permission t:name=\"b\">\n"
                        + "    </uses-permission>\n"
                        + "</manifest>";

        File appFile = TestUtils.inputAsFile("purposeStringHandlingLibApp", appInput);
        assertTrue(appFile.exists());

        String libInput =
                "<manifest\n"
                        + "xmlns:t=\"http://schemas.android.com/apk/res/android\"\n"
                        + "package=\"com.example.lib1\">\n"
                        + "\n"
                        + "    <uses-permission t:name=\"a\" t:purposeString = \"Purpose A Lib\">\n"
                        + "    </uses-permission>\n"
                        + "\n"
                        + "    <uses-permission t:name=\"b\" t:purposeString = \"Purpose B Lib\">\n"
                        + "    </uses-permission>\n"
                        + "</manifest>";
        File libFile = TestUtils.inputAsFile("purposeStringHandlingLib", libInput);
        assertTrue(libFile.exists());

        MergingReport mergingReport =
                ManifestMerger2.newMerger(appFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                        .addLibraryManifest(libFile)
                        .merge();

        assertTrue(mergingReport.getResult().isSuccess());
        Document xmlDocument = parse(mergingReport.getMergedDocument(MergedManifestKind.MERGED));
        NodeList nodes = xmlDocument.getElementsByTagName("uses-permission");
        assertEquals(2, nodes.getLength());
        Node appUserPermission = nodes.item(0);
        assertEquals("a", appUserPermission.getAttributes().getNamedItem("t:name").getNodeValue());

        assertEquals(
                "Purpose A App",
                appUserPermission.getAttributes().getNamedItem("t:purposeString").getNodeValue());

        Node libUserPermission = nodes.item(1);
        assertEquals("b", libUserPermission.getAttributes().getNamedItem("t:name").getNodeValue());

        assertEquals(
                "Purpose B Lib",
                libUserPermission.getAttributes().getNamedItem("t:purposeString").getNodeValue());
    }

    @Test
    public void testMissingApplicationInManifest() throws Exception {
        String xml =
                "<manifest\n"
                        + "    package=\"com.foo.example\""
                        + "    xmlns:t=\"http://schemas.android.com/apk/res/android\">\n"
                        + "    <activity t:name=\"activityOne\"/>\n"
                        + "</manifest>";

        File inputFile = TestUtils.inputAsFile("testMissingApplication", xml);

        MockLog mockLog = new MockLog();
        MergingReport mergingReport =
                ManifestMerger2.newMerger(inputFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                        .merge();

        assertTrue(mergingReport.getResult().isSuccess());
        Document xmlDocument = parse(mergingReport.getMergedDocument(MergedManifestKind.MERGED));

        Truth.assertThat(xmlDocument.getElementsByTagName(SdkConstants.TAG_APPLICATION).getLength())
                .isEqualTo(1);
    }

    @Test
    public void testFeatureSplitValidation() throws Exception {
        File inputFile =
                TestUtils.inputAsFile(
                        "testFeatureSplitOption",
                        "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
                                + "<manifest package=\"com.example.test\"></manifest>\n");
        MockLog mockLog = new MockLog();
        ManifestMerger2.Invoker invoker =
                ManifestMerger2.newMerger(
                        inputFile, mockLog, ManifestMerger2.MergeType.APPLICATION);
        validateFeatureName(invoker, "_split12", false);
        validateFeatureName(invoker, ":split12", false);
        validateFeatureName(invoker, "split12", true);
        validateFeatureName(invoker, "split-12", false);
        validateFeatureName(invoker, "split_12", true);
        validateFeatureName(invoker, "foosplit_12", true);
        validateFeatureName(invoker, "SPLIT", true);
        validateFeatureName(invoker, "_SPLIT", false);
    }

    @Test
    public void testFeatureMetadataMinSdkStripped() throws Exception {
        String xml =
                "<manifest\n"
                        + "    package=\"com.foo.example\""
                        + "    xmlns:t=\"http://schemas.android.com/apk/res/android\">\n"
                        + "    <application t:name=\".applicationOne\">\n"
                        + "        <activity t:name=\"activityOne\"/>\n"
                        + "    </application>\n"
                        + "    <uses-sdk\n"
                        + "        t:minSdkVersion=\"22\"\n"
                        + "        t:targetSdkVersion=\"27\" />"
                        + "</manifest>";

        File inputFile = TestUtils.inputAsFile("featureMetadataMinSdkStripped", xml);

        MockLog mockLog = new MockLog();
        MergingReport mergingReport =
                ManifestMerger2.newMerger(inputFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                        .setFeatureName("dynamic_split")
                        .withFeatures(Feature.ADD_DYNAMIC_FEATURE_ATTRIBUTES)
                        .withFeatures(ManifestMerger2.Invoker.Feature.USES_SDK_IN_MANIFEST_LENIENT_HANDLING) // b/428152369 Lenient manifest handling until tests adapter for AGP 9.0 requirements.
                        .merge();

        assertTrue(mergingReport.getResult().isSuccess());

        Document mergedDocument = parse(mergingReport.getMergedDocument(MergedManifestKind.MERGED));

        assertEquals(
                "22",
                mergedDocument
                        .getElementsByTagName(SdkConstants.TAG_USES_SDK)
                        .item(0)
                        .getAttributes()
                        .getNamedItemNS(SdkConstants.ANDROID_URI, SdkConstants.ATTR_MIN_SDK_VERSION)
                        .getNodeValue());

        Document bundleDocument = parse(mergingReport.getMergedDocument(MergedManifestKind.MERGED));

        assertEquals(
                "22",
                bundleDocument
                        .getElementsByTagName(SdkConstants.TAG_USES_SDK)
                        .item(0)
                        .getAttributes()
                        .getNamedItemNS(SdkConstants.ANDROID_URI, SdkConstants.ATTR_MIN_SDK_VERSION)
                        .getNodeValue());
    }

    @Test
    public void testMainAppWithDynamicFeature() throws Exception {
        MockLog mockLog = new MockLog();
        String app =
                "<manifest\n"
                        + "    xmlns:t=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                        + "    package=\"com.example.app1\">\n"
                        + "\n"
                        + "    <application t:name=\".applicationOne\" tools:replace=\"t:name\">\n"
                        + "    </application>"
                        + "\n"
                        + "</manifest>";
        File appFile =
                TestUtils.inputAsFile("testMainAppWithDynamicFeatureForInstantAppManifest", app);

        String featureInput =
                "<manifest\n"
                        + "    package=\"com.example.feature\""
                        + "    xmlns:t=\"http://schemas.android.com/apk/res/android\">\n"
                        + "    <application t:name=\".applicationOne\">\n"
                        + "        <activity t:name=\"activityOne\" t:splitName=\"feature\" />\n"
                        + "    </application>\n"
                        + "</manifest>";

        File libFile =
                TestUtils.inputAsFile(
                        "testMainAppWithDynamicFeatureForInstantAppManifest", featureInput);
        try {
            MergingReport mergingReport =
                    ManifestMerger2.newMerger(
                                    appFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                            .addLibraryManifest(libFile)
                            .merge();
            assertEquals(MergingReport.Result.SUCCESS, mergingReport.getResult());
            // ensure tools annotation removal.
            Document xmlDocument =
                    parse(mergingReport.getMergedDocument(MergedManifestKind.MERGED));
            // the feature should still be in the merged manifest as it is stripped during
            // packaged manifest production.
            assertEquals(
                    "feature",
                    xmlDocument
                            .getElementsByTagName(SdkConstants.TAG_ACTIVITY)
                            .item(0)
                            .getAttributes()
                            .getNamedItemNS(SdkConstants.ANDROID_URI, SdkConstants.ATTR_SPLIT_NAME)
                            .getNodeValue());
            // the target sandbox is only set during INSTANT_APP production.
            assertNull(
                    "targetSandboxVersion should be empty",
                    xmlDocument
                            .getDocumentElement()
                            .getAttributes()
                            .getNamedItemNS(
                                    SdkConstants.ANDROID_URI,
                                    SdkConstants.ATTR_TARGET_SANDBOX_VERSION));
        } finally {
            assertTrue(appFile.delete());
            assertTrue(libFile.delete());
        }
    }

    @Test
    public void testMainAppWithDynamicFeatureAndTargetSandboxVersionSetForInstantAppManifest()
            throws Exception {
        MockLog mockLog = new MockLog();
        String app =
                "<manifest\n"
                        + "    xmlns:t=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                        + "    t:targetSandboxVersion = \"1\"\n"
                        + "    package=\"com.example.app1\">\n"
                        + "\n"
                        + "    <application t:name=\".applicationOne\" tools:replace=\"t:name\">\n"
                        + "    </application>"
                        + "\n"
                        + "</manifest>";
        File appFile =
                TestUtils.inputAsFile("testMainAppWithDynamicFeatureForInstantAppManifest", app);

        String featureInput =
                "<manifest\n"
                        + "    package=\"com.example.feature\""
                        + "    xmlns:t=\"http://schemas.android.com/apk/res/android\">\n"
                        + "    <application t:name=\".applicationOne\">\n"
                        + "        <activity t:name=\"activityOne\" t:splitName=\"feature\" />\n"
                        + "    </application>\n"
                        + "</manifest>";

        File libFile =
                TestUtils.inputAsFile(
                        "testMainAppWithDynamicFeatureForInstantAppManifest", featureInput);
        try {
            MergingReport mergingReport =
                    ManifestMerger2.newMerger(
                                    appFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                            .addLibraryManifest(libFile)
                            .merge();
            assertEquals(MergingReport.Result.SUCCESS, mergingReport.getResult());
            // ensure tools annotation removal.
            Document xmlDocument =
                    parse(mergingReport.getMergedDocument(MergedManifestKind.MERGED));
            assertEquals(
                    "1",
                    xmlDocument
                            .getDocumentElement()
                            .getAttributeNS(
                                    SdkConstants.ANDROID_URI,
                                    SdkConstants.ATTR_TARGET_SANDBOX_VERSION));
        } finally {
            assertTrue(appFile.delete());
            assertTrue(libFile.delete());
        }
    }

    @Test
    public void testAutomaticallyHandlingAttributeConflicts() throws Exception {
        MockLog mockLog = new MockLog();
        String overlay =
                "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.app1\">\n"
                        + "\n"
                        + "    <application android:label=\"@string/lib_name\">\n"
                        + "        <meta-data\n"
                        + "            android:name=\"com.google.android.wearable.standalone\"\n"
                        + "            android:value=\"true\" />\n"
                        + "    </application>"
                        + "\n"
                        + "</manifest>";

        File overlayFile =
                TestUtils.inputAsFile("testAutomaticallyHandlingAttributeConflicts", overlay);
        assertTrue(overlayFile.exists());

        String libraryInput =
                "<manifest\n"
                        + "xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "package=\"com.example.app1\">\n"
                        + "\n"
                        + "<application android:name=\"TheApp\" >\n"
                        + "        <meta-data\n"
                        + "            android:name=\"com.google.android.wearable.standalone\"\n"
                        + "            android:value=\"false\" />\n"
                        + "</application>\n"
                        + "\n"
                        + "</manifest>";
        File libFile =
                TestUtils.inputAsFile("testAutomaticallyHandlingAttributeConflicts", libraryInput);

        try {
            MergingReport mergingReport =
                    ManifestMerger2.newMerger(libFile, mockLog, ManifestMerger2.MergeType.LIBRARY)
                            .withFeatures(Feature.HANDLE_VALUE_CONFLICTS_AUTOMATICALLY)
                            .addFlavorAndBuildTypeManifest(overlayFile)
                            .merge();
            assertNotEquals(MergingReport.Result.ERROR, mergingReport.getResult());
            Document xmlDocument =
                    parse(mergingReport.getMergedDocument(MergedManifestKind.MERGED));
            Element meta =
                    (Element) xmlDocument.getElementsByTagName(SdkConstants.TAG_META_DATA).item(0);
            String standalone = meta.getAttributeNS(SdkConstants.ANDROID_URI, "value");
            assertEquals("true", standalone);
        } finally {
            assertTrue(overlayFile.delete());
            assertTrue(libFile.delete());
        }
    }

    @Test
    public void testToolsCommentRemovalForLibraries() throws Exception {
        MockLog mockLog = new MockLog();
        String overlay =
                "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                        + "    package=\"com.example.app1\">\n"
                        + "\n"
                        + "    <application android:label=\"@string/lib_name\">\n"
                        + "       <!-- This comment should NOT be removed 1 -->\n"
                        + "       <!-- This comment should NOT be removed 2 -->\n"
                        + "       <meta-data android:name=\"foo\"/>"
                        + "       <!-- This comment should be removed 1 -->\n"
                        + "       <!-- This comment should be removed 2 -->\n"
                        + "       <meta-data android:name=\"bar\" tools:node=\"remove\"/>"
                        + "       <!-- This comment should be removed 3 -->\n"
                        + "       <!-- This comment should be removed 4 -->\n"
                        + "       <activity tools:node=\"removeAll\">\n"
                        + "       </activity>\n"
                        + "    </application>"
                        + "\n"
                        + "</manifest>";

        File overlayFile = TestUtils.inputAsFile("testToolsAnnotationRemoval", overlay);
        assertTrue(overlayFile.exists());

        String libraryInput =
                "<manifest\n"
                    + "xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                    + "package=\"com.example.app1\">\n"
                    + "\n"
                    + "<application android:name=\"TheApp\" >\n"
                    + "    <meta-data android:name=\"foo\"/>    <meta-data android:name=\"bar\"/>  "
                    + "  <!-- Activity to configure widget -->\n"
                    + "    <activity\n"
                    + "            android:icon=\"@drawable/widget_icon\"\n"
                    + "            android:label=\"Configure Widget\"\n"
                    + "            android:name=\"com.example.lib1.WidgetConfigurationUI\"\n"
                    + "            android:theme=\"@style/Theme.WidgetConfigurationUI\" >\n"
                    + "        <intent-filter >\n"
                    + "            <action"
                    + " android:name=\"android.appwidget.action.APPWIDGET_CONFIGURE\" />\n"
                    + "        </intent-filter>\n"
                    + "    </activity>\n"
                    + "</application>\n"
                    + "\n"
                    + "</manifest>";
        File libFile = TestUtils.inputAsFile("testToolsCommentRemoval", libraryInput);

        try {
            MergingReport mergingReport =
                    ManifestMerger2.newMerger(libFile, mockLog, ManifestMerger2.MergeType.LIBRARY)
                            .withFeatures(Feature.REMOVE_TOOLS_DECLARATIONS)
                            .addFlavorAndBuildTypeManifest(overlayFile)
                            .merge();
            assertThat(mergingReport.getResult()).isEqualTo(MergingReport.Result.SUCCESS);
            String mergedDocument = mergingReport.getMergedDocument(MergedManifestKind.MERGED);
            assertThat(mergedDocument).contains("This comment should NOT be removed");
            assertThat(mergedDocument).doesNotContain("This comment should be removed");
        } finally {
            assertThat(overlayFile.delete()).named("Overlay was deleted").isTrue();
            assertThat(libFile.delete()).named("Lib file was deleted").isTrue();
        }
    }

    @Test
    public void testFailIfPackageNamehasNoDot_application() throws Exception {

        MockLog mockLog = new MockLog();
        String input =
                "<manifest\n"
                        + "        xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "        package=\"example\">\n"
                        + "    <uses-sdk\n"
                        + "            android:minSdkVersion=\"21\"\n"
                        + "            android:targetSdkVersion=\"24\" />\n"
                        + "    <activity android:name=\"com.example.ActivityOne\" />\n"
                        + "</manifest>";

        File tmpFile = TestUtils.inputAsFile("ManifestMerger2Test_failBecauseOfNoDot", input);
        assertTrue(tmpFile.exists());

        try {
            MergingReport mergingReport =
                    ManifestMerger2.newMerger(
                                    tmpFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                            .withFeatures(ManifestMerger2.Invoker.Feature.USES_SDK_IN_MANIFEST_LENIENT_HANDLING) // b/428152369 Lenient manifest handling until tests adapter for AGP 9.0 requirements.
                            .merge();
            assertEquals(MergingReport.Result.ERROR, mergingReport.getResult());
            assertStringPresenceInLogRecords(mergingReport, "Package name 'example' at position ");
            assertStringPresenceInLogRecords(
                    mergingReport, " should contain at least one '.' (dot) character");
            assertNull(mergingReport.getMergedDocument(MergedManifestKind.MERGED));
        } finally {
            assertTrue(tmpFile.delete());
        }
    }

    @Test
    public void testSuccessIfPackageNamehasNoDot_library() throws Exception {

        MockLog mockLog = new MockLog();
        String input =
                "<manifest\n"
                        + "        xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "        package=\"example\">\n"
                        + "    <uses-sdk\n"
                        + "            android:minSdkVersion=\"21\"\n"
                        + "            android:targetSdkVersion=\"24\" />\n"
                        + "    <activity android:name=\"com.example.ActivityOne\" />\n"
                        + "</manifest>";

        File tmpFile = TestUtils.inputAsFile("ManifestMerger2Test_failBecauseOfNoDot", input);
        assertTrue(tmpFile.exists());

        try {
            MergingReport mergingReport =
                    ManifestMerger2.newMerger(tmpFile, mockLog, ManifestMerger2.MergeType.LIBRARY)
                            .withFeatures(ManifestMerger2.Invoker.Feature.USES_SDK_IN_MANIFEST_LENIENT_HANDLING) // b/428152369 Lenient manifest handling until tests adapter for AGP 9.0 requirements.
                            .merge();
            assertEquals(MergingReport.Result.SUCCESS, mergingReport.getResult());
            assertNotNull(mergingReport.getMergedDocument(MergedManifestKind.MERGED));
        } finally {
            assertTrue(tmpFile.delete());
        }
    }

    @Test
    public void testRemoveSplitFromDynamicFeature() throws Exception {

        MockLog mockLog = new MockLog();
        String featureMainManifestText =
                "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"foo.bar\" split=\"feature1\">\n"
                        + "        <activity android:name=\"foo.bar.MainActivity\" />\n"
                        + "</manifest>";

        File featureManifest = TestUtils.inputAsFile("FeatureManifest", featureMainManifestText);
        assertTrue(featureManifest.exists());

        String featureOverlayManifestText =
                "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    split=\"feature1\">\n"
                        + "</manifest>";

        File featureOverlayManifest =
                TestUtils.inputAsFile("FeatureOverlayManifest", featureOverlayManifestText);
        assertTrue(featureOverlayManifest.exists());

        try {
            MergingReport mergingReport =
                    ManifestMerger2.newMerger(
                                    featureManifest, mockLog, ManifestMerger2.MergeType.APPLICATION)
                            .addFlavorAndBuildTypeManifest(featureOverlayManifest)
                            .setFeatureName("feature1")
                            .merge();
            assertEquals(MergingReport.Result.WARNING, mergingReport.getResult());
            assertStringPresenceInLogRecords(
                    mergingReport, "Attribute 'split' was removed from FeatureManifest");
            assertStringPresenceInLogRecords(
                    mergingReport, "Attribute 'split' was removed from FeatureOverlayManifest");
            assertStringPresenceInLogRecords(
                    mergingReport,
                    "The Android Gradle plugin includes it for you when building your project.");
            assertStringPresenceInLogRecords(
                    mergingReport,
                    "See https://d.android.com/r/studio-ui/dynamic-delivery/dynamic-feature-manifest"
                        + " for details");
            assertNotNull(mergingReport.getMergedDocument(MergedManifestKind.MERGED));
            assertThat(mergingReport.getMergedDocument(MergedManifestKind.MERGED))
                    .doesNotContain("split");
        } finally {
            assertTrue(featureManifest.delete());
        }
    }

    @Test
    public void testExtractNativeLibs_notInjected() throws Exception {
        MockLog mockLog = new MockLog();
        String input =
                "<manifest\n"
                        + "        xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "        package=\"foo.bar\">\n"
                        + "    <application/>\n"
                        + "</manifest>";

        File tmpFile = TestUtils.inputAsFile("ManifestMerger2Test_noExtractNativeLibs", input);
        assertTrue(tmpFile.exists());

        try {
            MergingReport mergingReport =
                    ManifestMerger2.newMerger(
                                    tmpFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                            .merge();
            assertEquals(MergingReport.Result.SUCCESS, mergingReport.getResult());
            String mergedDocument = mergingReport.getMergedDocument(MergedManifestKind.MERGED);
            assertThat(mergedDocument).doesNotContain("extractNativeLibs");
        } finally {
            assertTrue(tmpFile.delete());
        }
    }

    @Test
    public void testExtractNativeLibs_injected_true() throws Exception {
        MockLog mockLog = new MockLog();
        String input =
                "<manifest\n"
                        + "        xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "        package=\"foo.bar\">\n"
                        + "    <application/>\n"
                        + "</manifest>";

        File tmpFile = TestUtils.inputAsFile("ManifestMerger2Test_extractNativeLibsFalse", input);
        assertTrue(tmpFile.exists());

        try {
            MergingReport mergingReport =
                    ManifestMerger2.newMerger(
                                    tmpFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                            .setOverride(
                                    ManifestSystemProperty.Application.EXTRACT_NATIVE_LIBS, "true")
                            .merge();
            assertEquals(MergingReport.Result.SUCCESS, mergingReport.getResult());
            String mergedDocument = mergingReport.getMergedDocument(MergedManifestKind.MERGED);
            assertThat(mergedDocument).contains("android:extractNativeLibs=\"true\"");
        } finally {
            assertTrue(tmpFile.delete());
        }
    }

    @Test
    public void testExtractNativeLibs_injected_false() throws Exception {
        MockLog mockLog = new MockLog();
        String input =
                "<manifest\n"
                        + "        xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "        package=\"foo.bar\">\n"
                        + "    <application/>\n"
                        + "</manifest>";

        File tmpFile = TestUtils.inputAsFile("ManifestMerger2Test_extractNativeLibsFalse", input);
        assertTrue(tmpFile.exists());

        try {
            MergingReport mergingReport =
                    ManifestMerger2.newMerger(
                                    tmpFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                            .setOverride(
                                    ManifestSystemProperty.Application.EXTRACT_NATIVE_LIBS, "false")
                            .merge();
            assertEquals(MergingReport.Result.SUCCESS, mergingReport.getResult());
            String mergedDocument = mergingReport.getMergedDocument(MergedManifestKind.MERGED);
            assertThat(mergedDocument).contains("android:extractNativeLibs=\"false\"");
        } finally {
            assertTrue(tmpFile.delete());
        }
    }

    @Test
    public void testExtractNativeLibs_notReplaced() throws Exception {
        MockLog mockLog = new MockLog();
        String input =
                "<manifest\n"
                        + "        xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "        package=\"foo.bar\">\n"
                        + "    <application android:extractNativeLibs=\"true\"/>\n"
                        + "</manifest>";

        File tmpFile = TestUtils.inputAsFile("ManifestMerger2Test_extractNativeLibsTrue", input);
        assertTrue(tmpFile.exists());

        try {
            MergingReport mergingReport =
                    ManifestMerger2.newMerger(
                                    tmpFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                            .setOverride(
                                    ManifestSystemProperty.Application.EXTRACT_NATIVE_LIBS, "false")
                            .merge();
            assertEquals(MergingReport.Result.WARNING, mergingReport.getResult());
            assertStringPresenceInLogRecords(
                    mergingReport, "android:extractNativeLibs should not be specified");
            String mergedDocument = mergingReport.getMergedDocument(MergedManifestKind.MERGED);
            assertThat(mergedDocument).contains("android:extractNativeLibs=\"true\"");
            assertThat(mergedDocument).doesNotContain("android:extractNativeLibs=\"false\"");
        } finally {
            assertTrue(tmpFile.delete());
        }
    }

    @Test
    public void testNavigationJson_mergedCorrectly() throws Exception {
        MockLog mockLog = new MockLog();
        String input =
                "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.app1\">\n"
                        + "    <application android:name=\"app1\">\n"
                        + "        <activity android:name=\".MainActivity\">\n"
                        + "            <nav-graph android:value=\"@navigation/nav1\" />\n"
                        + "        </activity>\n"
                        + "    </application>\n"
                        + "</manifest>";

        String navJson1 =
                "[\n"
                        + "  {\n"
                        + "    \"name\": \"nav1\",\n"
                        + "    \"navigationXmlIds\": [\"nav2\"],\n"
                        + "    \"deepLinks\": []\n"
                        + "  }\n"
                        + "]";
        String navJson2 =
                "[\n"
                        + "  {\n"
                        + "    \"name\": \"nav2\",\n"
                        + "    \"navigationXmlIds\": [],\n"
                        + "    \"deepLinks\": [\n"
                        + "      {\n"
                        + "        \"schemes\": [\n"
                        + "          \"http\",\n"
                        + "          \"https\"\n"
                        + "        ],\n"
                        + "        \"host\": \"www.example.com\",\n"
                        + "        \"port\": -1,\n"
                        + "        \"path\": \"/nav2_foo\",\n"
                        + "        \"sourceFilePosition\": {\n"
                        + "          \"mSourceFile\": {\n"
                        + "            \"mSourceFile\": {\n"
                        + "              \"path\": \"\"\n"
                        + "            },\n"
                        + "            \"mDescription\": \"nav1\"\n"
                        + "          },\n"
                        + "          \"mSourcePosition\": {\n"
                        + "            \"mStartLine\": 0,\n"
                        + "            \"mStartColumn\": 0,\n"
                        + "            \"mStartOffset\": 0,\n"
                        + "            \"mEndLine\": 0,\n"
                        + "            \"mEndColumn\": 0,\n"
                        + "            \"mEndOffset\": 0\n"
                        + "          }\n"
                        + "        },\n"
                        + "        \"isAutoVerify\": false,\n"
                        + "        \"action\": \"android.intent.action.VIEW\"\n"
                        + "      }\n"
                        + "    ]\n"
                        + "  }\n"
                        + "]";

        File tmpFile = TestUtils.inputAsFile("ManifestMerger2Test_navigationJson", input);
        File nav1 = TestUtils.inputAsFile("nav1.json", navJson1);
        File nav2 = TestUtils.inputAsFile("nav2.json", navJson2);
        assertTrue(tmpFile.exists());

        try {
            MergingReport mergingReport =
                    ManifestMerger2.newMerger(
                                    tmpFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                            .addNavigationJsons(Lists.newArrayList(nav1, nav2))
                            .merge();
            assertEquals(MergingReport.Result.SUCCESS, mergingReport.getResult());
            String mergedDocument = mergingReport.getMergedDocument(MergedManifestKind.MERGED);
            assertThat(mergedDocument).contains("/nav2_foo");
        } finally {
            assertTrue(tmpFile.delete());
            assertTrue(nav1.delete());
            assertTrue(nav2.delete());
        }
    }

    @Test
    public void testNavigationFiles_invalidElementsReportPerElementErrors() throws Exception {
        MockLog mockLog = new MockLog();
        String input =
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.app1\">\n"
                        + "    <application android:name=\".TheApp\">\n"
                        + "        <activity android:name=\".MainActivity\">\n"
                        + "            <nav-graph android:value=\"@navigation/nav1\" />\n"
                        + "        </activity>\n"
                        + "    </application>\n"
                        + "</manifest>";
        String navXml1 =
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<navigation\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    xmlns:app=\"http://schemas.android.com/apk/res-auto\">\n"
                        + "    <deepLink />\n"
                        + "    <include />\n"
                        + "    <include app:graph=\"@navigation/nav2\" />\n"
                        + "</navigation>";
        String navXml2 =
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<navigation\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    xmlns:app=\"http://schemas.android.com/apk/res-auto\">\n"
                        + "    <deepLink app:uri=\"https://www.example.com/from_nav2\" />\n"
                        + "</navigation>";

        File manifestFile = temporaryFolder.newFile("AndroidManifest.xml");
        File navFile1 = temporaryFolder.newFile("nav1.xml");
        File navFile2 = temporaryFolder.newFile("nav2.xml");
        Files.writeString(manifestFile.toPath(), input, StandardCharsets.UTF_8);
        Files.writeString(navFile1.toPath(), navXml1, StandardCharsets.UTF_8);
        Files.writeString(navFile2.toPath(), navXml2, StandardCharsets.UTF_8);

        // Default ManifestMerger2 mode (without KEEP_GOING_AFTER_ERRORS): merge fails with
        // Result.ERROR and produces no merged output.
        MergingReport defaultReport =
                ManifestMerger2.newMerger(
                                manifestFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                        .addNavigationFiles(Lists.newArrayList(navFile1, navFile2))
                        .merge();
        assertThat(defaultReport.getResult()).isEqualTo(MergingReport.Result.ERROR);
        assertThat(defaultReport.getMergedDocument(MergedManifestKind.MERGED)).isNull();
        List<MergingReport.Record> defaultErrors =
                defaultReport.getLoggingRecords().stream()
                        .filter(r -> r.getSeverity() == MergingReport.Record.Severity.ERROR)
                        .collect(Collectors.toList());
        assertThat(defaultErrors).hasSize(2);
        assertThat(
                        defaultErrors.stream()
                                .map(r -> r.getSourceLocation().getFile().getSourceFile())
                                .collect(Collectors.toList()))
                .containsExactly(navFile1, navFile1);
        // PositionXmlParser uses 0-based line indices (lines 4 and 5 in nav1.xml).
        assertThat(defaultErrors.get(0).getSourceLocation().getPosition().getStartLine())
                .isEqualTo(4);
        assertThat(defaultErrors.get(1).getSourceLocation().getPosition().getStartLine())
                .isEqualTo(5);

        // IDE mode (KEEP_GOING_AFTER_ERRORS): merge still reports Result.ERROR while expanding
        // valid sibling <include> deep links into <intent-filter> output.
        MergingReport keepGoingReport =
                ManifestMerger2.newMerger(
                                manifestFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                        .addNavigationFiles(Lists.newArrayList(navFile1, navFile2))
                        .withFeatures(Feature.KEEP_GOING_AFTER_ERRORS)
                        .merge();
        assertThat(keepGoingReport.getResult()).isEqualTo(MergingReport.Result.ERROR);
        assertThat(keepGoingReport.getMergedDocument(MergedManifestKind.MERGED))
                .contains("<data android:path=\"/from_nav2\" />");
        List<MergingReport.Record> keepGoingErrors =
                keepGoingReport.getLoggingRecords().stream()
                        .filter(r -> r.getSeverity() == MergingReport.Record.Severity.ERROR)
                        .collect(Collectors.toList());
        assertThat(keepGoingErrors).hasSize(2);
        assertThat(
                        keepGoingErrors.stream()
                                .map(r -> r.getSourceLocation().getFile().getSourceFile())
                                .collect(Collectors.toList()))
                .containsExactly(navFile1, navFile1);
    }

    @Test
    public void testOverlayManifestParseError_keepGoingAfterErrors() throws Exception {
        MockLog mockLog = new MockLog();
        String mainXml =
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.app1\">\n"
                        + "    <application android:name=\".TheApp\">\n"
                        + "        <activity android:name=\".MainActivity\" />\n"
                        + "    </application>\n"
                        + "</manifest>";
        String brokenOverlayXml =
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                    + "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\">\n"
                    + "    <application>\n"
                    + "        <activity android:name=\".BrokenOverlayActivity\">\n"
                    + "    </application>\n"
                    + "</manifest>";
        String validOverlayXml =
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                    + "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\">\n"
                    + "    <application>\n"
                    + "        <activity android:name=\".ValidOverlayActivity\" />\n"
                    + "    </application>\n"
                    + "</manifest>";

        File mainFile = temporaryFolder.newFile("main_AndroidManifest.xml");
        File brokenOverlayFile = temporaryFolder.newFile("broken_overlay_AndroidManifest.xml");
        File validOverlayFile = temporaryFolder.newFile("valid_overlay_AndroidManifest.xml");
        Files.writeString(mainFile.toPath(), mainXml, StandardCharsets.UTF_8);
        Files.writeString(brokenOverlayFile.toPath(), brokenOverlayXml, StandardCharsets.UTF_8);
        Files.writeString(validOverlayFile.toPath(), validOverlayXml, StandardCharsets.UTF_8);

        ManifestMerger2.MergeFailureException defaultException =
                assertThrows(
                        ManifestMerger2.MergeFailureException.class,
                        () ->
                                ManifestMerger2.newMerger(
                                                mainFile,
                                                mockLog,
                                                ManifestMerger2.MergeType.APPLICATION)
                                        .addFlavorAndBuildTypeManifests(
                                                brokenOverlayFile, validOverlayFile)
                                        .merge());
        assertThat(defaultException.getCause()).isInstanceOf(SAXParseException.class);

        MergingReport keepGoingReport =
                ManifestMerger2.newMerger(mainFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                        .addFlavorAndBuildTypeManifests(brokenOverlayFile, validOverlayFile)
                        .withFeatures(Feature.KEEP_GOING_AFTER_ERRORS)
                        .merge();
        assertThat(keepGoingReport.getResult()).isEqualTo(MergingReport.Result.ERROR);
        String mergedXml = keepGoingReport.getMergedDocument(MergedManifestKind.MERGED);
        assertThat(mergedXml).isNotNull();
        assertThat(mergedXml).contains("com.example.app1.MainActivity");
        assertThat(mergedXml).contains(".ValidOverlayActivity");
        assertThat(mergedXml).doesNotContain("BrokenOverlayActivity");

        List<MergingReport.Record> errors =
                keepGoingReport.getLoggingRecords().stream()
                        .filter(r -> r.getSeverity() == MergingReport.Record.Severity.ERROR)
                        .collect(Collectors.toList());
        assertThat(errors).hasSize(1);
        MergingReport.Record errorRecord = errors.get(0);
        assertThat(errorRecord.getSourceLocation().getFile().getSourceFile())
                .isEqualTo(brokenOverlayFile);
        // Line 5 (1-based) in brokenOverlayXml is "</application>", which is 4 in 0-based
        // SourcePosition.
        assertThat(errorRecord.getSourceLocation().getPosition().getStartLine()).isEqualTo(4);
        assertThat(errorRecord.getSourceLocation().getPosition().getStartColumn()).isAtLeast(0);
        assertThat(errorRecord.getMessage()).contains("Error parsing");
    }

    @Test
    public void testLibraryManifestParseError_keepGoingAfterErrors() throws Exception {
        MockLog mockLog = new MockLog();
        String mainXml =
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.app1\">\n"
                        + "    <application android:name=\".TheApp\">\n"
                        + "        <activity android:name=\".MainActivity\" />\n"
                        + "    </application>\n"
                        + "</manifest>";
        String brokenLibXml =
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.brokenlib\">\n"
                        + "    <application>\n"
                        + "        <activity android:name=\".BrokenLibActivity\">\n"
                        + "    </application>\n"
                        + "</manifest>";
        String validLibXml =
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.validlib\">\n"
                        + "    <application>\n"
                        + "        <activity android:name=\"com.example.validlib.ValidLibActivity\""
                        + " />\n"
                        + "    </application>\n"
                        + "</manifest>";

        File mainFile = temporaryFolder.newFile("lib_test_main_AndroidManifest.xml");
        File brokenLibFile = temporaryFolder.newFile("broken_lib_AndroidManifest.xml");
        File validLibFile = temporaryFolder.newFile("valid_lib_AndroidManifest.xml");
        Files.writeString(mainFile.toPath(), mainXml, StandardCharsets.UTF_8);
        Files.writeString(brokenLibFile.toPath(), brokenLibXml, StandardCharsets.UTF_8);
        Files.writeString(validLibFile.toPath(), validLibXml, StandardCharsets.UTF_8);

        ManifestMerger2.MergeFailureException defaultException =
                assertThrows(
                        ManifestMerger2.MergeFailureException.class,
                        () ->
                                ManifestMerger2.newMerger(
                                                mainFile,
                                                mockLog,
                                                ManifestMerger2.MergeType.APPLICATION)
                                        .addLibraryManifest("broken_lib", brokenLibFile)
                                        .addLibraryManifest("valid_lib", validLibFile)
                                        .merge());
        assertThat(defaultException.getCause()).isInstanceOf(SAXParseException.class);

        MergingReport keepGoingReport =
                ManifestMerger2.newMerger(mainFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                        .addLibraryManifest("broken_lib", brokenLibFile)
                        .addLibraryManifest("valid_lib", validLibFile)
                        .withFeatures(Feature.KEEP_GOING_AFTER_ERRORS)
                        .merge();
        assertThat(keepGoingReport.getResult()).isEqualTo(MergingReport.Result.ERROR);
        String mergedXml = keepGoingReport.getMergedDocument(MergedManifestKind.MERGED);
        assertThat(mergedXml).isNotNull();
        assertThat(mergedXml).contains("com.example.app1.MainActivity");
        assertThat(mergedXml).contains("com.example.validlib.ValidLibActivity");
        assertThat(mergedXml).doesNotContain("BrokenLibActivity");

        List<MergingReport.Record> errors =
                keepGoingReport.getLoggingRecords().stream()
                        .filter(r -> r.getSeverity() == MergingReport.Record.Severity.ERROR)
                        .collect(Collectors.toList());
        assertThat(errors).hasSize(1);
        MergingReport.Record errorRecord = errors.get(0);
        assertThat(errorRecord.getSourceLocation().getFile().getSourceFile())
                .isEqualTo(brokenLibFile);
        assertThat(errorRecord.getSourceLocation().getFile().getDescription())
                .isEqualTo("broken_lib");
        assertThat(errorRecord.getSourceLocation().getPosition().getStartLine()).isEqualTo(6);
        assertThat(errorRecord.getMessage()).contains("broken_lib");
    }

    @Test
    public void testNavigationXmlParseError_keepGoingAfterErrors() throws Exception {
        MockLog mockLog = new MockLog();
        String mainXml =
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.app1\">\n"
                        + "    <application android:name=\".TheApp\">\n"
                        + "        <activity android:name=\".MainActivity\">\n"
                        + "            <nav-graph android:value=\"@navigation/nav_broken\" />\n"
                        + "            <nav-graph android:value=\"@navigation/nav_valid\" />\n"
                        + "        </activity>\n"
                        + "    </application>\n"
                        + "</manifest>";
        String brokenNavXml =
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<navigation xmlns:app=\"http://schemas.android.com/apk/res-auto\">\n"
                        + "    <deepLink app:uri=\"https://www.example.com/broken\">\n"
                        + "</navigation>";
        String shadowedNavXml =
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<navigation xmlns:app=\"http://schemas.android.com/apk/res-auto\">\n"
                        + "    <deepLink app:uri=\"https://www.example.com/shadowed\" />\n"
                        + "</navigation>";
        String validNavXml =
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<navigation xmlns:app=\"http://schemas.android.com/apk/res-auto\">\n"
                        + "    <include app:graph=\"@navigation/nav_broken\" />\n"
                        + "    <deepLink app:uri=\"https://www.example.com/valid_nav\" />\n"
                        + "</navigation>";

        File mainFile = temporaryFolder.newFile("nav_parse_main_AndroidManifest.xml");
        File highPriorityDir = temporaryFolder.newFolder("res_debug_nav");
        File lowPriorityDir = temporaryFolder.newFolder("res_main_nav");
        File brokenNavFile = new File(highPriorityDir, "nav_broken.xml");
        File shadowedNavFile = new File(lowPriorityDir, "nav_broken.xml");
        File validNavFile = new File(lowPriorityDir, "nav_valid.xml");
        Files.writeString(mainFile.toPath(), mainXml, StandardCharsets.UTF_8);
        Files.writeString(brokenNavFile.toPath(), brokenNavXml, StandardCharsets.UTF_8);
        Files.writeString(shadowedNavFile.toPath(), shadowedNavXml, StandardCharsets.UTF_8);
        Files.writeString(validNavFile.toPath(), validNavXml, StandardCharsets.UTF_8);

        ManifestMerger2.MergeFailureException defaultException =
                assertThrows(
                        ManifestMerger2.MergeFailureException.class,
                        () ->
                                ManifestMerger2.newMerger(
                                                mainFile,
                                                mockLog,
                                                ManifestMerger2.MergeType.APPLICATION)
                                        .addNavigationFiles(
                                                Lists.newArrayList(
                                                        brokenNavFile,
                                                        shadowedNavFile,
                                                        validNavFile))
                                        .merge());
        assertThat(defaultException.getCause()).isInstanceOf(SAXParseException.class);

        MergingReport keepGoingReport =
                ManifestMerger2.newMerger(mainFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                        .addNavigationFiles(
                                Lists.newArrayList(brokenNavFile, shadowedNavFile, validNavFile))
                        .withFeatures(Feature.KEEP_GOING_AFTER_ERRORS)
                        .merge();
        assertThat(keepGoingReport.getResult()).isEqualTo(MergingReport.Result.ERROR);
        String mergedXml = keepGoingReport.getMergedDocument(MergedManifestKind.MERGED);
        assertThat(mergedXml).isNotNull();
        assertThat(mergedXml).contains("<data android:path=\"/valid_nav\" />");
        assertThat(mergedXml).doesNotContain("/shadowed");

        // Only the XML parse error on brokenNavFile is recorded; no redundant "not found" error is
        // logged for @navigation/nav_broken on MainActivity or via <include>.
        List<MergingReport.Record> errors =
                keepGoingReport.getLoggingRecords().stream()
                        .filter(r -> r.getSeverity() == MergingReport.Record.Severity.ERROR)
                        .collect(Collectors.toList());
        assertThat(errors).hasSize(1);
        MergingReport.Record errorRecord = errors.get(0);
        assertThat(errorRecord.getSourceLocation().getFile().getSourceFile())
                .isEqualTo(brokenNavFile);
        assertThat(errorRecord.getSourceLocation().getPosition().getStartLine()).isEqualTo(3);
        assertThat(errorRecord.getMessage()).contains("nav_broken.xml");
    }

    @Test
    public void testMainManifestParseErrorAndRuntimeException_notSwallowedWithKeepGoingAfterErrors()
            throws Exception {
        MockLog mockLog = new MockLog();
        String brokenMainXml =
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.app1\">\n"
                        + "    <application>\n"
                        + "</manifest>";
        File brokenMainFile = temporaryFolder.newFile("broken_main_AndroidManifest.xml");
        Files.writeString(brokenMainFile.toPath(), brokenMainXml, StandardCharsets.UTF_8);

        ManifestMerger2.MergeFailureException mainException =
                assertThrows(
                        ManifestMerger2.MergeFailureException.class,
                        () ->
                                ManifestMerger2.newMerger(
                                                brokenMainFile,
                                                mockLog,
                                                ManifestMerger2.MergeType.APPLICATION)
                                        .withFeatures(Feature.KEEP_GOING_AFTER_ERRORS)
                                        .merge());
        assertThat(mainException.getCause()).isInstanceOf(SAXParseException.class);

        String validMainXml =
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.app1\">\n"
                        + "    <application />\n"
                        + "</manifest>";
        File validMainFile = temporaryFolder.newFile("valid_main_AndroidManifest.xml");
        File libFile = temporaryFolder.newFile("canceled_lib_AndroidManifest.xml");
        Files.writeString(validMainFile.toPath(), validMainXml, StandardCharsets.UTF_8);
        Files.writeString(libFile.toPath(), validMainXml, StandardCharsets.UTF_8);

        RuntimeException simulatedCancellation = new RuntimeException("Simulated cancellation");
        ManifestMerger2.MergeFailureException canceledException =
                assertThrows(
                        ManifestMerger2.MergeFailureException.class,
                        () ->
                                ManifestMerger2.newMerger(
                                                validMainFile,
                                                mockLog,
                                                ManifestMerger2.MergeType.APPLICATION)
                                        .addLibraryManifest("canceled_lib", libFile)
                                        .withFeatures(Feature.KEEP_GOING_AFTER_ERRORS)
                                        .withFileStreamProvider(
                                                new ManifestMerger2.FileStreamProvider() {
                                                    @Override
                                                    protected InputStream getInputStream(
                                                            @NotNull File file) throws IOException {
                                                        if (Files.isSameFile(
                                                                file.toPath(), libFile.toPath())) {
                                                            throw simulatedCancellation;
                                                        }
                                                        return super.getInputStream(file);
                                                    }
                                                })
                                        .merge());
        assertSame(simulatedCancellation, canceledException.getCause());
    }

    @Test
    public void testPackageElementMerge() throws Exception {
        MockLog mockLog = new MockLog();
        String appInput =
                "<manifest\n"
                        + "   xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.app1\">\n"
                        + "  <queries>\n"
                        + "    <package android:name=\"some.package\" />\n"
                        + "    <intent>\n"
                        + "      <action android:name=\"some.action\" />\n"
                        + "      <category android:name=\"some.category\" />\n"
                        + "      <data android:scheme=\"http\" android:host=\"google\" />\n"
                        + "    </intent>\n"
                        + "  </queries>\n"
                        + "</manifest>";

        File appFile = TestUtils.inputAsFile("testPackageElementMergeApp", appInput);
        assertTrue(appFile.exists());

        String libraryInput =
                "<manifest\n"
                        + "   xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.lib1\">\n"
                        + "  <queries>\n"
                        + "    <package android:name=\"some.other.package\" />\n"
                        + "    <intent>\n"
                        + "      <action android:name=\"some.otherAction\" />\n"
                        + "      <category android:name=\"some.otherCategory\" />\n"
                        + "      <data android:scheme=\"http\" android:host=\"google\" />\n"
                        + "    </intent>\n"
                        + "  </queries>\n"
                        + "</manifest>";
        File libFile = TestUtils.inputAsFile("testPackageElementMergeLib", libraryInput);

        try {
            MergingReport mergingReport =
                    ManifestMerger2.newMerger(
                                    appFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                            .addLibraryManifest(libFile)
                            .merge();
            assertThat(mergingReport.getResult()).isEqualTo(MergingReport.Result.SUCCESS);
            Document xmlDocument =
                    parse(mergingReport.getMergedDocument(MergedManifestKind.MERGED));
            NodeList packageList = xmlDocument.getElementsByTagName(SdkConstants.TAG_PACKAGE);
            assertThat(packageList.getLength()).isEqualTo(2);
            assertEquals(
                    "some.package",
                    packageList
                            .item(0)
                            .getAttributes()
                            .getNamedItem("android:name")
                            .getNodeValue());
            assertEquals(
                    "some.other.package",
                    packageList
                            .item(1)
                            .getAttributes()
                            .getNamedItem("android:name")
                            .getNodeValue());
        } finally {
            assertThat(appFile.delete()).named("appFile was deleted").isTrue();
            assertThat(libFile.delete()).named("libFile file was deleted").isTrue();
        }
    }

    @Test
    public void testRemoveNavGraphs() throws Exception {
        MockLog mockLog = new MockLog();
        String libInput =
                "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.lib1\">\n"
                        + "    <application android:name=\"lib1\">\n"
                        + "        <activity android:name=\".MainActivity\">\n"
                        + "            <nav-graph android:value=\"@navigation/nav1\" />\n"
                        + "        </activity>\n"
                        + "    </application>\n"
                        + "</manifest>";
        File libFile = TestUtils.inputAsFile("testRemoveNavGraphs", libInput);

        try {
            MergingReport mergingReport =
                    ManifestMerger2.newMerger(libFile, mockLog, ManifestMerger2.MergeType.LIBRARY)
                            .withFeatures(Feature.MAKE_AAPT_SAFE)
                            .merge();
            assertThat(mergingReport.getResult()).isEqualTo(MergingReport.Result.SUCCESS);
            // check that MERGED manifest has <nav-graph> but AAPT_SAFE manifest doesn't
            Document mergedDoc = parse(mergingReport.getMergedDocument(MergedManifestKind.MERGED));
            NodeList mergedNavGraphs = mergedDoc.getElementsByTagName(SdkConstants.TAG_NAV_GRAPH);
            assertThat(mergedNavGraphs.getLength()).isEqualTo(1);
            Document aaptDoc = parse(mergingReport.getMergedDocument(MergedManifestKind.AAPT_SAFE));
            NodeList aaptNavGraphs = aaptDoc.getElementsByTagName(SdkConstants.TAG_NAV_GRAPH);
            assertThat(aaptNavGraphs.getLength()).isEqualTo(0);
        } finally {
            assertThat(libFile.delete()).named("libFile file was deleted").isTrue();
        }
    }

    @Test
    public void testFixNoDotPackage() throws Exception {
        MockLog mockLog = new MockLog();
        String libInput =
                "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"withoutdots\">\n"
                        + "    <application android:name=\"lib1\">\n"
                        + "        <activity android:name=\".MainActivity\">\n"
                        + "        </activity>\n"
                        + "    </application>\n"
                        + "</manifest>";
        File libFile = TestUtils.inputAsFile("testRemoveNavGraphs", libInput);

        try {
            MergingReport mergingReport =
                    ManifestMerger2.newMerger(libFile, mockLog, ManifestMerger2.MergeType.LIBRARY)
                            .withFeatures(Feature.MAKE_AAPT_SAFE)
                            .merge();
            assertThat(mergingReport.getResult()).isEqualTo(MergingReport.Result.SUCCESS);
            // check that MERGED manifest has the original package, but the aapt safe one has
            // the suffix appended
            Document mergedDoc = parse(mergingReport.getMergedDocument(MergedManifestKind.MERGED));
            Document aaptDoc = parse(mergingReport.getMergedDocument(MergedManifestKind.AAPT_SAFE));
            assertThat(mergedDoc.getDocumentElement().getAttribute("package"))
                    .isEqualTo("withoutdots");
            assertThat(aaptDoc.getDocumentElement().getAttribute("package"))
                    .isEqualTo("withoutdots.for.verification");
        } finally {
            assertThat(libFile.delete()).named("libFile file was deleted").isTrue();
        }
    }

    @Test
    public void testAAPTWillNotBeGeneratedIfNoChanges() throws Exception {
        MockLog mockLog = new MockLog();
        String libInput =
                "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.lib1\">\n"
                        + "    <application android:name=\"lib1\">\n"
                        + "        <activity android:name=\".MainActivity\"/>\n"
                        + "    </application>\n"
                        + "</manifest>";
        File libFile = TestUtils.inputAsFile("testRemoveNavGraphs", libInput);

        try {
            MergingReport mergingReport =
                    ManifestMerger2.newMerger(libFile, mockLog, ManifestMerger2.MergeType.LIBRARY)
                            .withFeatures(Feature.MAKE_AAPT_SAFE)
                            .merge();
            assertThat(mergingReport.getResult()).isEqualTo(MergingReport.Result.SUCCESS);
            assertNull(mergingReport.getMergedDocument(MergedManifestKind.AAPT_SAFE));
            assertTrue(mergingReport.isAaptSafeManifestUnchanged());
        } finally {
            assertThat(libFile.delete()).named("libFile file was deleted").isTrue();
        }
    }

    /**
     * Tests related to provider tag which can have different behaviors depending on its location in
     * the xml tree.
     *
     * <p>For provider in application xml element, an "android:name" attribute is used as the key
     * for merging. For provider in queries xml element, there are no key.
     */
    @Test
    public void testProviderTags() throws Exception {
        MockLog mockLog = new MockLog();
        String appInput =
                "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                        + "    package=\"com.example.app1\">\n"
                        + "\n"
                        + "    <application android:label=\"@string/lib_name\">\n"
                        + "       <provider android:name=\"provider1\" "
                        + " android:authorities=\"content://com.example.app.provider/table1\"/>\n"
                        + "    </application>"
                        + "    <queries>\n"
                        + "      <intent>\n"
                        + "          <action android:name=\"android.intent.action.WHATEVER\" />\n"
                        + "      </intent>\n"
                        + "    </queries>"
                        + "\n"
                        + "</manifest>";

        File appFile = TestUtils.inputAsFile("providerTagsHandlingLibApp", appInput);
        assertTrue(appFile.exists());

        String lib1Input =
                "<manifest\n"
                        + "xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "package=\"com.example.lib1\">\n"
                        + "\n"
                        + "  <queries>\n"
                        + "      <provider android:authority=\"some.authority\" />\n"
                        + "      <intent>\n"
                        + "          <data android:mimeType=\"text/plain\" />\n"
                        + "      </intent>\n"
                        + "  </queries>\n"
                        + "\n"
                        + "</manifest>";
        File lib1File = TestUtils.inputAsFile("providerTagsHandlingLib", lib1Input);

        String lib2Input =
                "<manifest\n"
                        + "xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "package=\"com.example.lib2\">\n"
                        + "\n"
                        + "    <application>\n"
                        + "       <provider android:name=\"com.example.app1.provider1\" "
                        + " android:directBootAware=\"true\"/>\n"
                        + "    </application>"
                        + "\n"
                        + "</manifest>";
        File lib2File = TestUtils.inputAsFile("providerTagsHandlingLib", lib2Input);

        try {
            MergingReport mergingReport =
                    ManifestMerger2.newMerger(
                                    appFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                            .addLibraryManifest(lib1File)
                            .addLibraryManifest(lib2File)
                            .merge();
            assertThat(mergingReport.getResult()).isEqualTo(MergingReport.Result.SUCCESS);
            Document mergedDocument =
                    parse(mergingReport.getMergedDocument(MergedManifestKind.MERGED));
            NodeList mergedQueries = mergedDocument.getElementsByTagName(SdkConstants.TAG_QUERIES);
            assertThat(mergedQueries.getLength()).isEqualTo(1);
            NodeList queriesProviders =
                    ((Element) mergedQueries.item(0))
                            .getElementsByTagName(SdkConstants.TAG_PROVIDER);
            assertThat(queriesProviders.getLength()).isEqualTo(1);
            assertThat(
                            queriesProviders
                                    .item(0)
                                    .getAttributes()
                                    .getNamedItem("android:authority")
                                    .getNodeValue())
                    .isEqualTo("some.authority");

            // ensure intents are not merged since they are not equal.
            NodeList queriesIntents =
                    ((Element) mergedQueries.item(0)).getElementsByTagName(SdkConstants.TAG_INTENT);
            assertThat(queriesIntents.getLength()).isEqualTo(2);

            NodeList applications =
                    mergedDocument.getElementsByTagName(SdkConstants.TAG_APPLICATION);
            assertThat(applications.getLength()).isEqualTo(1);
            NodeList appProviders =
                    ((Element) applications.item(0))
                            .getElementsByTagName(SdkConstants.TAG_PROVIDER);
            assertThat(appProviders.getLength()).isEqualTo(1);
            Truth.assertThat(
                            appProviders
                                    .item(0)
                                    .getAttributes()
                                    .getNamedItem("android:name")
                                    .getNodeValue())
                    .isEqualTo("com.example.app1.provider1");
        } finally {
            assertThat(appFile.delete()).named("Overlay was deleted").isTrue();
            assertThat(lib1File.delete()).named("Lib1 file was deleted").isTrue();
            assertThat(lib2File.delete()).named("Lib1 file was deleted").isTrue();
        }
    }

    /** Test related to property tag. */
    @Test
    public void testPropertyTags() throws Exception {
        MockLog mockLog = new MockLog();
        String appInput =
                "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                        + "    package=\"com.example.app1\">\n"
                        + "\n"
                        + "    <application android:label=\"@string/lib_name\">\n"
                        + "       <property android:name=\"appProperty\" />\n"
                        + "    </application>"
                        + "\n"
                        + "</manifest>";

        File appFile = TestUtils.inputAsFile("providerTagsHandlingLibApp", appInput);
        assertTrue(appFile.exists());

        String libInput =
                "<manifest\n"
                        + "xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "package=\"com.example.lib1\">\n"
                        + "\n"
                        + "    <application>\n"
                        + "       <property android:name=\"libProperty\" "
                        + " android:directBootAware=\"true\"/>\n"
                        + "    </application>"
                        + "\n"
                        + "</manifest>";
        File libFile = TestUtils.inputAsFile("providerTagsHandlingLib", libInput);

        try {
            MergingReport mergingReport =
                    ManifestMerger2.newMerger(
                                    appFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                            .addLibraryManifest(libFile)
                            .merge();
            assertThat(mergingReport.getResult()).isEqualTo(MergingReport.Result.SUCCESS);
            Document mergedDocument =
                    parse(mergingReport.getMergedDocument(MergedManifestKind.MERGED));

            NodeList applications =
                    mergedDocument.getElementsByTagName(SdkConstants.TAG_APPLICATION);
            assertThat(applications.getLength()).isEqualTo(1);
            NodeList appProperties =
                    ((Element) applications.item(0))
                            .getElementsByTagName(SdkConstants.TAG_PROPERTY);
            assertThat(appProperties.getLength()).isEqualTo(2);
            Truth.assertThat(
                            appProperties
                                    .item(0)
                                    .getAttributes()
                                    .getNamedItem("android:name")
                                    .getNodeValue())
                    .isEqualTo("com.example.app1.appProperty");
            Truth.assertThat(
                            appProperties
                                    .item(1)
                                    .getAttributes()
                                    .getNamedItem("android:name")
                                    .getNodeValue())
                    .isEqualTo("com.example.lib1.libProperty");
        } finally {
            assertThat(appFile.delete()).named("Overlay was deleted").isTrue();
        }
    }

    @Test
    public void testRequireSecureEnvProperty() throws Exception {
        String input =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.test\">\n"
                        + "    <application>\n"
                        + "        <property\n"
                        + "            android:name=\"REQUIRE_SECURE_ENV\"\n"
                        + "            android:value=\"1\" />\n"
                        + "        <property\n"
                        + "            android:name=\"OTHER_PROPERTY\"\n"
                        + "            android:value=\"value\" />\n"
                        + "    </application>\n"
                        + "</manifest>";

        File inputFile = TestUtils.inputAsFile("testRequireSecureEnv", input);

        MockLog mockLog = new MockLog();
        MergingReport mergingReport =
                ManifestMerger2.newMerger(inputFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                        .merge();

        assertTrue(mergingReport.getResult().isSuccess());
        Document xmlDocument = parse(mergingReport.getMergedDocument(MergedManifestKind.MERGED));

        NodeList appProperties = xmlDocument.getElementsByTagName(SdkConstants.TAG_PROPERTY);
        assertThat(appProperties.getLength()).isEqualTo(2);

        // REQUIRE_SECURE_ENV should NOT be namespaced
        assertEquals(
                "REQUIRE_SECURE_ENV",
                appProperties
                        .item(0)
                        .getAttributes()
                        .getNamedItemNS(SdkConstants.ANDROID_URI, SdkConstants.ATTR_NAME)
                        .getNodeValue());

        // OTHER_PROPERTY should be namespaced
        assertEquals(
                "com.example.test.OTHER_PROPERTY",
                appProperties
                        .item(1)
                        .getAttributes()
                        .getNamedItemNS(SdkConstants.ANDROID_URI, SdkConstants.ATTR_NAME)
                        .getNodeValue());
    }

    @Test
    public void testSdkLibraryTagsNotExpandedOrShortened() throws Exception {
        String input =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.app\">\n"
                        + "    <application>\n"
                        + "        <sdk-library\n"
                        + "            android:name=\"com.example.app.sdk\"\n"
                        + "            android:versionMajor=\"1\" />\n"
                        + "        <sdk-library\n"
                        + "            android:name=\"SIMPLE_SDK\"\n"
                        + "            android:versionMajor=\"1\" />\n"
                        + "        <uses-sdk-library\n"
                        + "            android:name=\"com.example.app.usedsdk\"\n"
                        + "            android:versionMajor=\"1\" />\n"
                        + "        <uses-sdk-library\n"
                        + "            android:name=\"SIMPLE_USED_SDK\"\n"
                        + "            android:versionMajor=\"1\" />\n"
                        + "    </application>\n"
                        + "</manifest>";

        File inputFile = TestUtils.inputAsFile("testSdkLibraryTags", input);

        try {
            MockLog mockLog = new MockLog();
            MergingReport mergingReport =
                    ManifestMerger2.newMerger(
                                    inputFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                            .withFeatures(ManifestMerger2.Invoker.Feature.EXTRACT_FQCNS)
                            .merge();

            assertTrue(mergingReport.getResult().isSuccess());
            Document xmlDocument =
                    parse(mergingReport.getMergedDocument(MergedManifestKind.MERGED));

            NodeList sdkLibraries = xmlDocument.getElementsByTagName("sdk-library");
            assertThat(sdkLibraries.getLength()).isEqualTo(2);
            assertEquals(
                    "com.example.app.sdk",
                    sdkLibraries
                            .item(0)
                            .getAttributes()
                            .getNamedItemNS(SdkConstants.ANDROID_URI, SdkConstants.ATTR_NAME)
                            .getNodeValue());
            assertEquals(
                    "SIMPLE_SDK",
                    sdkLibraries
                            .item(1)
                            .getAttributes()
                            .getNamedItemNS(SdkConstants.ANDROID_URI, SdkConstants.ATTR_NAME)
                            .getNodeValue());

            NodeList usesSdkLibraries = xmlDocument.getElementsByTagName("uses-sdk-library");
            assertThat(usesSdkLibraries.getLength()).isEqualTo(2);
            assertEquals(
                    "com.example.app.usedsdk",
                    usesSdkLibraries
                            .item(0)
                            .getAttributes()
                            .getNamedItemNS(SdkConstants.ANDROID_URI, SdkConstants.ATTR_NAME)
                            .getNodeValue());
            assertEquals(
                    "SIMPLE_USED_SDK",
                    usesSdkLibraries
                            .item(1)
                            .getAttributes()
                            .getNamedItemNS(SdkConstants.ANDROID_URI, SdkConstants.ATTR_NAME)
                            .getNodeValue());
        } finally {
            assertThat(inputFile.delete()).isTrue();
        }
    }

    @Test
    public void testDifferentIntentMerging() throws Exception {
        String appInput =
                "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                        + "    package=\"com.example.app1\">\n"
                        + "\n"
                        + "    <application android:label=\"@string/lib_name\">\n"
                        + "       <provider android:name=\"provider1\" "
                        + " android:authorities=\"content://com.example.app.provider/table1\"/>\n"
                        + "    </application>"
                        + "<queries>\n"
                        + "    <intent>\n"
                        + "        <action android:name=\"android.intent.action.SEND\" />\n"
                        + "        <data android:mimeType=\"image/jpeg\" />\n"
                        + "    </intent>\n"
                        + "</queries>\n"
                        + "\n"
                        + "</manifest>";

        String libInput =
                "<manifest\n"
                        + "xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "package=\"com.example.lib1\">\n"
                        + "\n"
                        + "<queries>\n"
                        + "    <intent>\n"
                        + "        <action android:name=\"android.intent.action.SEND\" />\n"
                        + "    </intent>\n"
                        + "</queries>\n"
                        + "\n"
                        + "</manifest>";
        testIntentMerging(appInput, libInput, 2);
    }

    @Test
    public void testSameIntentMerging() throws Exception {
        String appInput =
                "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                        + "    package=\"com.example.app1\">\n"
                        + "\n"
                        + "    <application android:label=\"@string/lib_name\">\n"
                        + "       <provider android:name=\"provider1\" "
                        + " android:authorities=\"content://com.example.app.provider/table1\"/>\n"
                        + "    </application>"
                        + "<queries>\n"
                        + "    <intent>\n"
                        + "        <action android:name=\"android.intent.action.SEND\" />\n"
                        + "        <data android:mimeType=\"image/jpeg\" />\n"
                        + "    </intent>"
                        + "</queries>\n"
                        + "\n"
                        + "</manifest>";

        String libInput =
                "<manifest\n"
                        + "xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "package=\"com.example.lib1\">\n"
                        + "\n"
                        + "<queries>\n"
                        + "    <intent>\n"
                        + "        <action android:name=\"android.intent.action.SEND\" />\n"
                        + "        <data android:mimeType=\"image/jpeg\" />\n"
                        + "    </intent>"
                        + "</queries>\n"
                        + "\n"
                        + "</manifest>";
        testIntentMerging(appInput, libInput, 1);
    }

    @Test
    public void testIntentWithDifferentMimeTypeMerging() throws Exception {
        String appInput =
                "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                        + "    package=\"com.example.app1\">\n"
                        + "\n"
                        + "    <application android:label=\"@string/lib_name\">\n"
                        + "       <provider android:name=\"provider1\" "
                        + " android:authorities=\"content://com.example.app.provider/table1\"/>\n"
                        + "    </application>"
                        + "<queries>\n"
                        + "    <intent>\n"
                        + "        <action android:name=\"android.intent.action.SEND\" />\n"
                        + "        <data android:mimeType=\"image/jpeg\" />\n"
                        + "    </intent>"
                        + "</queries>\n"
                        + "\n"
                        + "</manifest>";

        String libInput =
                "<manifest\n"
                        + "xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "package=\"com.example.lib1\">\n"
                        + "\n"
                        + "<queries>\n"
                        + "    <intent>\n"
                        + "        <action android:name=\"android.intent.action.SEND\" />\n"
                        + "        <data android:mimeType=\"image/png\" />\n"
                        + "    </intent>"
                        + "</queries>\n"
                        + "\n"
                        + "</manifest>";
        testIntentMerging(appInput, libInput, 2);
    }

    @Test
    public void testDifferentDataIntentMerging() throws Exception {
        String appInput =
                "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                        + "    package=\"com.example.app1\">\n"
                        + "\n"
                        + "    <application android:label=\"@string/lib_name\">\n"
                        + "       <provider android:name=\"provider1\" "
                        + " android:authorities=\"content://com.example.app.provider/table1\"/>\n"
                        + "    </application>"
                        + "<queries>\n"
                        + "    <intent>\n"
                        + "        <action android:name=\"android.intent.action.SEND\" />\n"
                        + "        <data android:mimeType=\"image/jpeg\" />\n"
                        + "    </intent>"
                        + "</queries>\n"
                        + "\n"
                        + "</manifest>";

        String libInput =
                "<manifest\n"
                        + "xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "package=\"com.example.lib1\">\n"
                        + "\n"
                        + "<queries>\n"
                        + "    <intent>\n"
                        + "        <action android:name=\"android.intent.action.SEND\" />\n"
                        + "        <data android:scheme=\"content\" />\n"
                        + "    </intent>"
                        + "</queries>\n"
                        + "\n"
                        + "</manifest>";

        testIntentMerging(appInput, libInput, 2);
    }

    @Test
    public void testAndroidExportedAttributeWithIntentFilterInActivity() throws Exception {
        MockLog mockLog = new MockLog();
        String appInput =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                    + "    package=\"com.example.myapplication\">\n"
                    + "    <uses-sdk\n"
                    + "        android:minSdkVersion=\"31\"\n"
                    + "        android:targetSdkVersion=\"31\" />    <application\n"
                    + "        android:label=\"@string/app_name\">\n"
                    + "        <activity\n"
                    + "            android:name=\".MainActivity\"\n"
                    + "            android:label=\"@string/app_name\"\n"
                    + "            android:theme=\"@style/Theme.MyApplication.NoActionBar\">\n"
                    + "            <intent-filter>\n"
                    + "                <action android:name=\"android.intent.action.MAIN\" />\n"
                    + "\n"
                    + "                <category android:name=\"android.intent.category.LAUNCHER\""
                    + " />\n"
                    + "            </intent-filter>\n"
                    + "        </activity>\n"
                    + "    </application>\n"
                    + "\n"
                    + "</manifest>";
        File appFile = TestUtils.inputAsFile("appFile", appInput);
        try {
            MergingReport mergingReport =
                    ManifestMerger2.newMerger(
                                    appFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                            .withFeatures(ManifestMerger2.Invoker.Feature.USES_SDK_IN_MANIFEST_LENIENT_HANDLING) // b/428152369 Lenient manifest handling until tests adapter for AGP 9.0 requirements.
                            .merge();
            assertThat(mergingReport.getResult()).isEqualTo(MergingReport.Result.ERROR);
            assertNull(mergingReport.getMergedDocument(MergedManifestKind.MERGED));
            String loggingRecordsString = mergingReport.getLoggingRecords().toString();
            assertThat(loggingRecordsString)
                    .contains(
                            "android:exported needs to be explicitly specified for element"
                                    + " <activity#com.example.myapplication.MainActivity>.");
            assertThat(loggingRecordsString).contains(".xml:7:9-16:20 Error");
        } finally {
            assertThat(appFile.delete()).named("appFile was deleted").isTrue();
        }
    }

    @Test
    public void testAndroidExportedAttributeWithIntentFilterInActivityAlias() throws Exception {
        MockLog mockLog = new MockLog();
        String appInput =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                    + "    package=\"com.example.myapplication\">\n"
                    + "    <uses-sdk\n"
                    + "        android:minSdkVersion=\"31\"\n"
                    + "        android:targetSdkVersion=\"31\" />    <application\n"
                    + "        android:label=\"@string/app_name\">\n"
                    + "        <activity\n"
                    + "            android:name=\".MyActivity\"\n"
                    + "            android:label=\"@string/app_name\"\n"
                    + "            android:theme=\"@style/Theme.MyApplication.NoActionBar\">\n"
                    + "        </activity>\n"
                    + "        <activity-alias\n"
                    + "            android:name=\".MainActivity\"\n"
                    + "            android:targetActivity=\".MyActivity\">\n"
                    + "            <intent-filter>\n"
                    + "                <action android:name=\"android.intent.action.MAIN\" />\n"
                    + "\n"
                    + "                <category android:name=\"android.intent.category.LAUNCHER\""
                    + " />\n"
                    + "            </intent-filter>\n"
                    + "        </activity-alias>\n"
                    + "    </application>\n"
                    + "\n"
                    + "</manifest>";
        File appFile = TestUtils.inputAsFile("appFile", appInput);
        try {
            MergingReport mergingReport =
                    ManifestMerger2.newMerger(
                                    appFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                            .withFeatures(ManifestMerger2.Invoker.Feature.USES_SDK_IN_MANIFEST_LENIENT_HANDLING) // b/428152369 Lenient manifest handling until tests adapter for AGP 9.0 requirements.
                            .merge();
            assertThat(mergingReport.getResult()).isEqualTo(MergingReport.Result.ERROR);
            assertNull(mergingReport.getMergedDocument(MergedManifestKind.MERGED));
            String loggingRecordsString = mergingReport.getLoggingRecords().toString();
            assertThat(loggingRecordsString)
                    .contains(
                            "android:exported needs to be explicitly specified for element"
                                    + " <activity-alias#com.example.myapplication.MainActivity>.");
            assertThat(loggingRecordsString).contains(".xml:12:9-20:26 Error");
        } finally {
            assertThat(appFile.delete()).named("appFile was deleted").isTrue();
        }
    }

    @Test
    public void testCloneAndTransformUpdate() throws Exception {
        String appInput =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                    + "    package=\"com.example.myapplication\">\n"
                    + "    <uses-sdk\n"
                    + "        android:minSdkVersion=\"31\"\n"
                    + "        android:targetSdkVersion=\"31\" />    <application\n"
                    + "        android:label=\"@string/app_name\">\n"
                    + "         <service android:description=\"string resource\"\n"
                    + "                  android:name=\".MainActivity\">\n"
                    + "                  <intent-filter>\n"
                    + "                        <action android:name=\"android.intent.action.MAIN\""
                    + " />\n"
                    + "                        <category"
                    + " android:name=\"android.intent.category.LAUNCHER\" />\n"
                    + "                  </intent-filter>\n"
                    + "         </service>\n"
                    + "    </application>\n"
                    + "</manifest>";
        Pair<Document, Boolean> output =
                DomMergeUtils.cloneAndTransform(
                        parse(appInput),
                        nodeToTransform -> {
                            if (nodeToTransform.getNodeName().equals("service")) {
                                ((Element) nodeToTransform).setAttribute("foo", "bar");
                                return true;
                            }
                            return false;
                        },
                        nodeToRemove -> nodeToRemove.getNodeName().equals("action"));
        assertTrue(output.getSecond()); // document updated
        String docString =
                XmlPrettyPrinter.prettyPrint(
                        output.getFirst(),
                        XmlFormatPreferences.defaults(),
                        XmlFormatStyle.get(output.getFirst().getDocumentElement()),
                        null,
                        false);
        assertThat(docString).contains("foo=\"bar\"");
        assertThat(docString).doesNotContain("<action");
    }

    @Test
    public void testCloneAndTransformUnchanged() throws Exception {
        String appInput =
                "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
                        + "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.myapplication\" >\n"
                        + "\n"
                        + "</manifest>";
        Pair<Document, Boolean> output =
                DomMergeUtils.cloneAndTransform(
                        parse(appInput), nodeToTransform -> false, nodeToRemove -> false);
        assertFalse(output.getSecond()); // document unchanged
        String docString =
                XmlPrettyPrinter.prettyPrint(
                        output.getFirst(),
                        XmlFormatPreferences.defaults(),
                        XmlFormatStyle.get(output.getFirst().getDocumentElement()),
                        "\n",
                        false);
        assertThat(appInput).isEqualTo(docString);
    }

    @Test
    public void testAndroidExportedAttributeWithIntentFilterInService() throws Exception {
        MockLog mockLog = new MockLog();
        String appInput =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                    + "    package=\"com.example.myapplication\">\n"
                    + "    <uses-sdk\n"
                    + "        android:minSdkVersion=\"31\"\n"
                    + "        android:targetSdkVersion=\"31\" />    <application\n"
                    + "        android:label=\"@string/app_name\">\n"
                    + "         <service android:description=\"string resource\"\n"
                    + "                  android:name=\".MainActivity\">\n"
                    + "                  <intent-filter>\n"
                    + "                        <action android:name=\"android.intent.action.MAIN\""
                    + " />\n"
                    + "\n"
                    + "                        <category"
                    + " android:name=\"android.intent.category.LAUNCHER\" />\n"
                    + "                  </intent-filter>\n"
                    + "         </service>\n"
                    + "    </application>\n"
                    + "\n"
                    + "</manifest>";
        File appFile = TestUtils.inputAsFile("appFile", appInput);
        try {
            MergingReport mergingReport =
                    ManifestMerger2.newMerger(
                                    appFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                            .withFeatures(ManifestMerger2.Invoker.Feature.USES_SDK_IN_MANIFEST_LENIENT_HANDLING) // b/428152369 Lenient manifest handling until tests adapter for AGP 9.0 requirements.
                            .merge();
            assertThat(mergingReport.getResult()).isEqualTo(MergingReport.Result.ERROR);
            assertNull(mergingReport.getMergedDocument(MergedManifestKind.MERGED));
            String loggingRecordsString = mergingReport.getLoggingRecords().toString();
            assertThat(loggingRecordsString)
                    .contains(
                            "android:exported needs to be explicitly specified for element"
                                    + " <service#com.example.myapplication.MainActivity>.");
            assertThat(loggingRecordsString).contains(".xml:7:10-14:20 Error");
        } finally {
            assertThat(appFile.delete()).named("appFile was deleted").isTrue();
        }
    }

    @Test
    public void testAndroidExportedAttributeWithIntentFilterInReceiver() throws Exception {
        MockLog mockLog = new MockLog();
        String appInput =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                    + "    package=\"com.example.myapplication\">\n"
                    + "    <uses-sdk\n"
                    + "        android:minSdkVersion=\"31\"\n"
                    + "        android:targetSdkVersion=\"31\" />    <application\n"
                    + "        android:label=\"@string/app_name\">\n"
                    + "         <receiver android:directBootAware=\"true\"\n"
                    + "                  android:name=\".MainActivity\">\n"
                    + "                  <intent-filter>\n"
                    + "                        <action android:name=\"android.intent.action.MAIN\""
                    + " />\n"
                    + "\n"
                    + "                        <category"
                    + " android:name=\"android.intent.category.LAUNCHER\" />\n"
                    + "                  </intent-filter>\n"
                    + "         </receiver>\n"
                    + "    </application>\n"
                    + "\n"
                    + "</manifest>";
        File appFile = TestUtils.inputAsFile("appFile", appInput);
        try {
            MergingReport mergingReport =
                    ManifestMerger2.newMerger(
                                    appFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                            .withFeatures(ManifestMerger2.Invoker.Feature.USES_SDK_IN_MANIFEST_LENIENT_HANDLING) // b/428152369 Lenient manifest handling until tests adapter for AGP 9.0 requirements.
                            .merge();
            assertThat(mergingReport.getResult()).isEqualTo(MergingReport.Result.ERROR);
            assertNull(mergingReport.getMergedDocument(MergedManifestKind.MERGED));
            String loggingRecordsString = mergingReport.getLoggingRecords().toString();
            assertThat(loggingRecordsString)
                    .contains(
                            "android:exported needs to be explicitly specified for element"
                                    + " <receiver#com.example.myapplication.MainActivity>.");
            assertThat(loggingRecordsString).contains(".xml:7:10-14:21 Error");
        } finally {
            assertThat(appFile.delete()).named("appFile was deleted").isTrue();
        }
    }

    @Test
    public void testAndroidExportedAttributeWithIntentFilter2() throws Exception {
        MockLog mockLog = new MockLog();
        String appInput =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                    + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                    + "    package=\"com.example.myapplication\">\n"
                    + "    <uses-sdk\n"
                    + "        android:minSdkVersion=\"16\"\n"
                    + "        android:targetSdkVersion=\"31\" />    <application\n"
                    + "        android:label=\"@string/app_name\">\n"
                    + "        <activity\n"
                    + "            android:name=\".MainActivity\"\n"
                    + "            android:label=\"@string/app_name\"\n"
                    + "            android:theme=\"@style/Theme.MyApplication.NoActionBar\"\n"
                    + "            android:exported=\"true\">\n"
                    + "            <intent-filter>\n"
                    + "                <action android:name=\"android.intent.action.MAIN\" />\n"
                    + "\n"
                    + "                <category android:name=\"android.intent.category.LAUNCHER\""
                    + " />\n"
                    + "            </intent-filter>\n"
                    + "        </activity>\n"
                    + "        <activity\n"
                    + "            android:name=\".MyActivity\"\n"
                    + "            android:label=\"@string/app_name\"\n"
                    + "            android:theme=\"@style/Theme.MyApplication.NoActionBar\">\n"
                    + "        </activity>\n"
                    + "        <activity-alias\n"
                    + "             android:exported=\"true\"           "
                    + " android:name=\".OtherMainActivity\"\n"
                    + "            android:targetActivity=\".MyActivity\">\n"
                    + "            <intent-filter>\n"
                    + "                <action android:name=\"android.intent.action.MAIN\" />\n"
                    + "\n"
                    + "                <category android:name=\"android.intent.category.LAUNCHER\""
                    + " />\n"
                    + "            </intent-filter>\n"
                    + "        </activity-alias>\n"
                    + "         <service android:description=\"string resource\"\n"
                    + "             android:exported=\"true\"            "
                    + " android:name=\".MainActivity\">\n"
                    + "             <intent-filter>\n"
                    + "                 <action android:name=\"android.intent.action.MAIN\" />\n"
                    + "\n"
                    + "                 <category android:name=\"android.intent.category.LAUNCHER\""
                    + " />\n"
                    + "            </intent-filter>\n"
                    + "         </service>\n"
                    + "         <receiver android:directBootAware=\"true\"\n"
                    + "             android:name=\".MainActivity\">             <intent-filter"
                    + " tools:node=\"remove\">\n"
                    + "                 <action android:name=\"android.intent.action.MAIN\" />\n"
                    + "\n"
                    + "                 <category android:name=\"android.intent.category.LAUNCHER\""
                    + " />\n"
                    + "            </intent-filter>\n"
                    + "         </receiver>    </application>\n"
                    + "\n"
                    + "</manifest>";
        File appFile = TestUtils.inputAsFile("appFile", appInput);
        try {
            MergingReport mergingReport =
                    ManifestMerger2.newMerger(
                                    appFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                            .withFeatures(Feature.REMOVE_TOOLS_DECLARATIONS)
                            .withFeatures(ManifestMerger2.Invoker.Feature.USES_SDK_IN_MANIFEST_LENIENT_HANDLING) // b/428152369 Lenient manifest handling until tests adapter for AGP 9.0 requirements.
                            .merge();
            System.out.println(mergingReport.getLoggingRecords());
            assertThat(mergingReport.getResult()).isEqualTo(MergingReport.Result.WARNING);
        } finally {
            assertThat(appFile.delete()).named("appFile was deleted").isTrue();
        }
    }

    @Test
    public void testIntentFilterLessThanAndroidS() throws Exception {
        MockLog mockLog = new MockLog();
        String appInput =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                    + "    package=\"com.example.myapplication\">\n"
                    + "    <uses-sdk\n"
                    + "        android:minSdkVersion=\"16\"\n"
                    + "        android:targetSdkVersion=\"29\" />    <application\n"
                    + "        android:label=\"@string/app_name\">\n"
                    + "        <activity\n"
                    + "            android:name=\".MainActivity\"\n"
                    + "            android:label=\"@string/app_name\"\n"
                    + "            android:theme=\"@style/Theme.MyApplication.NoActionBar\">\n"
                    + "            <intent-filter>\n"
                    + "                <action android:name=\"android.intent.action.MAIN\" />\n"
                    + "\n"
                    + "                <category android:name=\"android.intent.category.LAUNCHER\""
                    + " />\n"
                    + "            </intent-filter>\n"
                    + "        </activity>\n"
                    + "         <service android:description=\"string resource\"\n"
                    + "             android:name=\".MainActivity\">\n"
                    + "             <intent-filter>\n"
                    + "                 <action android:name=\"android.intent.action.MAIN\" />\n"
                    + "\n"
                    + "                 <category android:name=\"android.intent.category.LAUNCHER\""
                    + " />\n"
                    + "            </intent-filter>\n"
                    + "         </service>\n"
                    + "         <receiver android:directBootAware=\"true\"\n"
                    + "             android:name=\".MainActivity\">             <intent-filter>\n"
                    + "                 <action android:name=\"android.intent.action.MAIN\" />\n"
                    + "\n"
                    + "                 <category android:name=\"android.intent.category.LAUNCHER\""
                    + " />\n"
                    + "            </intent-filter>\n"
                    + "         </receiver>    </application>\n"
                    + "\n"
                    + "</manifest>";
        File appFile = TestUtils.inputAsFile("appFile", appInput);
        try {
            MergingReport mergingReport =
                    ManifestMerger2.newMerger(
                                    appFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                            .withFeatures(ManifestMerger2.Invoker.Feature.USES_SDK_IN_MANIFEST_LENIENT_HANDLING) // b/428152369 Lenient manifest handling until tests adapter for AGP 9.0 requirements.
                            .merge();
            assertThat(mergingReport.getResult()).isEqualTo(MergingReport.Result.SUCCESS);
        } finally {
            assertThat(appFile.delete()).named("appFile was deleted").isTrue();
        }
    }

    @Test
    public void testAndroidExportedAttributeNoIntentFilter() throws Exception {
        MockLog mockLog = new MockLog();
        String appInput =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.myapplication\">\n"
                        + "    <uses-sdk\n"
                        + "        android:minSdkVersion=\"31\"\n"
                        + "        android:targetSdkVersion=\"31\" />"
                        + "    <application\n"
                        + "        android:label=\"@string/app_name\">\n"
                        + "        <activity\n"
                        + "            android:name=\".MainActivity\"\n"
                        + "            android:label=\"@string/app_name\"\n"
                        + "            android:theme=\"@style/Theme.MyApplication.NoActionBar\">\n"
                        + "        </activity>\n"
                        + "    </application>\n"
                        + "\n"
                        + "</manifest>";
        File appFile = TestUtils.inputAsFile("appFile", appInput);
        try {
            MergingReport mergingReport =
                    ManifestMerger2.newMerger(
                                    appFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                            .withFeatures(ManifestMerger2.Invoker.Feature.USES_SDK_IN_MANIFEST_LENIENT_HANDLING) // b/428152369 Lenient manifest handling until tests adapter for AGP 9.0 requirements.
                            .merge();
            assertThat(mergingReport.getResult()).isEqualTo(MergingReport.Result.SUCCESS);
            Document xmlDocument =
                    parse(mergingReport.getMergedDocument(MergedManifestKind.MERGED));
            NodeList activityNode = xmlDocument.getElementsByTagName(SdkConstants.TAG_ACTIVITY);
            NodeList intentFilter =
                    ((Element) activityNode.item(0))
                            .getElementsByTagName(SdkConstants.TAG_INTENT_FILTER);
            assertThat(intentFilter.getLength()).isEqualTo(0);
            assertTrue(
                    activityNode
                                    .item(0)
                                    .getAttributes()
                                    .getNamedItemNS(
                                            SdkConstants.ANDROID_URI, SdkConstants.ATTR_EXPORTED)
                            == null);
        } finally {
            assertThat(appFile.delete()).named("appFile was deleted").isTrue();
        }
    }

    @Test
    public void testAndroidExportedAttributeWithAPILessThan30() throws Exception {
        MockLog mockLog = new MockLog();
        String appInput =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                    + "    package=\"com.example.myapplication\">\n"
                    + "    <uses-sdk\n"
                    + "        android:minSdkVersion=\"29\"\n"
                    + "        android:targetSdkVersion=\"29\" />    <application\n"
                    + "        android:label=\"@string/app_name\">\n"
                    + "        <activity\n"
                    + "            android:name=\".MainActivity\"\n"
                    + "            android:label=\"@string/app_name\"\n"
                    + "            android:theme=\"@style/Theme.MyApplication.NoActionBar\">\n"
                    + "            <intent-filter>\n"
                    + "                <action android:name=\"android.intent.action.MAIN\" />\n"
                    + "\n"
                    + "                <category android:name=\"android.intent.category.LAUNCHER\""
                    + " />\n"
                    + "            </intent-filter>\n"
                    + "        </activity>\n"
                    + "    </application>\n"
                    + "\n"
                    + "</manifest>";
        File appFile = TestUtils.inputAsFile("appFile", appInput);
        try {
            MergingReport mergingReport =
                    ManifestMerger2.newMerger(
                                    appFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                            .withFeatures(ManifestMerger2.Invoker.Feature.USES_SDK_IN_MANIFEST_LENIENT_HANDLING) // b/428152369 Lenient manifest handling until tests adapter for AGP 9.0 requirements.
                            .merge();
            assertThat(mergingReport.getResult()).isEqualTo(MergingReport.Result.SUCCESS);
            Document xmlDocument =
                    parse(mergingReport.getMergedDocument(MergedManifestKind.MERGED));
            NodeList activityNode = xmlDocument.getElementsByTagName(SdkConstants.TAG_ACTIVITY);
            NodeList intentFilter =
                    ((Element) activityNode.item(0))
                            .getElementsByTagName(SdkConstants.TAG_INTENT_FILTER);
            assertThat(intentFilter.getLength()).isEqualTo(1);
            assertTrue(
                    activityNode
                                    .item(0)
                                    .getAttributes()
                                    .getNamedItemNS(
                                            SdkConstants.ANDROID_URI, SdkConstants.ATTR_EXPORTED)
                            == null);
        } finally {
            assertThat(appFile.delete()).named("appFile was deleted").isTrue();
        }
    }

    private void testIntentMerging(String appInput, String libInput, int expectedIntentCount)
            throws Exception {
        MockLog mockLog = new MockLog();

        File appFile = TestUtils.inputAsFile("testIntentMergingApp", appInput);
        assertTrue(appFile.exists());

        File lib1File = TestUtils.inputAsFile("testIntentMergingLib", libInput);

        try {
            MergingReport mergingReport =
                    ManifestMerger2.newMerger(
                                    appFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                            .addLibraryManifest(lib1File)
                            .merge();
            assertThat(mergingReport.getResult()).isEqualTo(MergingReport.Result.SUCCESS);
            Document mergedDocument =
                    parse(mergingReport.getMergedDocument(MergedManifestKind.MERGED));
            NodeList mergedQueries = mergedDocument.getElementsByTagName(SdkConstants.TAG_QUERIES);
            assertThat(mergedQueries.getLength()).isEqualTo(1);

            NodeList queriesIntents =
                    ((Element) mergedQueries.item(0)).getElementsByTagName(SdkConstants.TAG_INTENT);
            assertThat(queriesIntents.getLength()).isEqualTo(expectedIntentCount);
        } finally {
            assertThat(appFile.delete()).named("Overlay was deleted").isTrue();
            assertThat(lib1File.delete()).named("Lib1 file was deleted").isTrue();
        }
    }

    @Test
    public void testMergingWithOverlayTags() throws Exception {
        String appInput =
                "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.app1\">\n"
                        + "\n"
                        + "    <overlay\n"
                        + "        android:targetPackage=\"xxx.yyy\"\n"
                        + "        android:targetName=\"Foo\" />\n"
                        + "\n"
                        + "</manifest>";

        String libInput =
                "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.lib1\">\n"
                        + "\n"
                        + "    <overlay\n"
                        + "        android:targetPackage=\"xxx.yyy\"\n"
                        + "        android:targetName=\"Bar\" />\n"
                        + "\n"
                        + "</manifest>";

        MockLog mockLog = new MockLog();

        File appFile = TestUtils.inputAsFile("testMergingWithOverlayTagsApp", appInput);
        assertTrue(appFile.exists());

        File libFile = TestUtils.inputAsFile("testMergingWithOverlayTagsLib", libInput);
        assertTrue(libFile.exists());

        try {
            MergingReport mergingReport =
                    ManifestMerger2.newMerger(
                            appFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                            .addLibraryManifest(libFile)
                            .merge();
            assertThat(mergingReport.getResult()).isEqualTo(MergingReport.Result.SUCCESS);
            Document mergedDocument =
                    parse(mergingReport.getMergedDocument(MergedManifestKind.MERGED));
            NodeList mergedOverlays = mergedDocument.getElementsByTagName("overlay");
            // We expect 2 overlay nodes in the merged manifest because the overlay nodes from the
            // app and lib should both be included in the merged manifest.
            assertThat(mergedOverlays.getLength()).isEqualTo(2);
        } finally {
            assertThat(appFile.delete()).named("appFile was deleted").isTrue();
            assertThat(libFile.delete()).named("libFile was deleted").isTrue();
        }
    }

    @Test
    public void testWrongManifestError() throws Exception {
        String manifestWithBug =
                "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.app1\">\n"
                        + "    <uses-sdk android=\"31\" >\n" // uses-sdk tag is not closed
                        + "</manifest>";
        File appFile = TestUtils.inputAsFile("testWrongManifestError", manifestWithBug);
        assertTrue(appFile.exists());

        try {

            ManifestMerger2.newMerger(appFile, new MockLog(), ManifestMerger2.MergeType.APPLICATION)
                    .withFeatures(Feature.DISABLE_MINSDKLIBRARY_CHECK)
                    .merge();
            fail("Merge operation must fail with exception");
        } catch (ManifestMerger2.MergeFailureException e) {
            assertThat(e.getMessage()).startsWith("Error parsing");
        } finally {
            assertThat(appFile.delete()).named("appFile was deleted").isTrue();
        }
    }

    @Test
    public void testDisableMinSdkLibraryFlag() throws Exception {
        String appInput =
                "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.app1\">\n"
                        + "    <uses-sdk android:minSdkVersion=\"31\" />\n"
                        + "</manifest>";

        String libInput =
                "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.lib1\">\n"
                        + "    <uses-sdk android:minSdkVersion=\"32\" />\n"
                        + "</manifest>";

        MockLog mockLog = new MockLog();

        File appFile = TestUtils.inputAsFile("testDisableMinSdkLibraryFlagApp", appInput);
        assertTrue(appFile.exists());

        File libFile = TestUtils.inputAsFile("testDisableMinSdkLibraryFlagLib", libInput);
        assertTrue(libFile.exists());

        try {
            MergingReport mergingReport =
                    ManifestMerger2.newMerger(
                                    appFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                            .addLibraryManifest(libFile)
                            .withFeatures(Feature.DISABLE_MINSDKLIBRARY_CHECK)
                            .withFeatures(ManifestMerger2.Invoker.Feature.USES_SDK_IN_MANIFEST_LENIENT_HANDLING) // b/428152369
                            .merge();
            assertThat(mergingReport.getResult()).isEqualTo(MergingReport.Result.SUCCESS);
        } finally {
            assertThat(appFile.delete()).named("appFile was deleted").isTrue();
            assertThat(libFile.delete()).named("libFile was deleted").isTrue();
        }
    }

    @Test
    public void testRemoveTargetSdkFromLibraryManifest() throws Exception {
        String libInput =
                "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.lib1\">\n"
                        + "    <uses-sdk android:targetSdkVersion=\"32\" />\n"
                        + "</manifest>";
        File libFile = TestUtils.inputAsFile("testDisableMinSdkLibraryFlagLib", libInput);
        assertTrue(libFile.exists());

        try {
            MergingReport mergingReport =
                    ManifestMerger2.newMerger(
                                    libFile, new MockLog(), ManifestMerger2.MergeType.LIBRARY)
                            .withFeatures(ManifestMerger2.Invoker.Feature.USES_SDK_IN_MANIFEST_LENIENT_HANDLING) // b/428152369
                            .merge();
            assertThat(mergingReport.getResult()).isEqualTo(MergingReport.Result.SUCCESS);
            Document mergedDocument =
                    parse(mergingReport.getMergedDocument(MergedManifestKind.MERGED));
            assertEquals(
                    0,
                    mergedDocument
                            .getElementsByTagName(SdkConstants.TAG_USES_SDK)
                            .item(0)
                            .getAttributes()
                            .getLength());
        } finally {
            assertThat(libFile.delete()).named("libFile was deleted").isTrue();
        }
    }

    @Test
    public void testRemoveTargetSdkFromLibraryManifestWhenOverride() throws Exception {
        String libInput =
                "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.lib1\">\n"
                        + "    <uses-sdk/>\n"
                        + "</manifest>";

        File libFile = TestUtils.inputAsFile("testDisableMinSdkLibraryFlagLib", libInput);
        assertTrue(libFile.exists());
        try {
            ManifestMerger2.Invoker invoker =
                    ManifestMerger2.newMerger(
                            libFile, new MockLog(), ManifestMerger2.MergeType.LIBRARY);

            invoker.setOverride(ManifestSystemProperty.UsesSdk.TARGET_SDK_VERSION, "32");
            MergingReport mergingReport = invoker
                    .withFeatures(ManifestMerger2.Invoker.Feature.USES_SDK_IN_MANIFEST_LENIENT_HANDLING) // b/428152369
                    .merge();
            assertThat(mergingReport.getResult()).isEqualTo(MergingReport.Result.SUCCESS);
            Document mergedDocument =
                    parse(mergingReport.getMergedDocument(MergedManifestKind.MERGED));
            assertEquals(
                    0,
                    mergedDocument
                            .getElementsByTagName(SdkConstants.TAG_USES_SDK)
                            .item(0)
                            .getAttributes()
                            .getLength());
        } finally {
            assertThat(libFile.delete()).named("libFile was deleted").isTrue();
        }
    }

    @Test
    public void testSingleWordAppPackageNamesNotAllowed() throws Exception {
        MockLog mockLog = new MockLog();
        String input =
                "<manifest\n"
                        + "        xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "        package=\"foo\">\n"
                        + "    <application/>\n"
                        + "</manifest>";

        File tmpFile = TestUtils.inputAsFile(
                "ManifestMerger2Test_testSingleWordAppPackageNamesNotAllowed", input);
        assertTrue(tmpFile.exists());

        try {
            MergingReport mergingReport =
                    ManifestMerger2.newMerger(
                                    tmpFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                            .merge();
            assertEquals(MergingReport.Result.ERROR, mergingReport.getResult());
        } finally {
            assertTrue(tmpFile.delete());
        }
    }

    @Test
    public void testLocaleConfigIsAddedWhenRequested() throws Exception {
        String appInput =
                "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.app1\">\n"
                        + "    <application/>\n"
                        + "</manifest>";

        File appFile = TestUtils.inputAsFile("testLocaleConfigIsAdded", appInput);
        assertTrue(appFile.exists());
        try {
            ManifestMerger2.Invoker invoker =
                    ManifestMerger2.newMerger(
                            appFile, new MockLog(), ManifestMerger2.MergeType.APPLICATION);

            invoker.setGeneratedLocaleConfigAttribute("_generated_res_locale_config");
            MergingReport mergingReport = invoker.merge();
            assertThat(mergingReport.getResult()).isEqualTo(MergingReport.Result.SUCCESS);
            Document mergedDocument =
                    parse(mergingReport.getMergedDocument(MergedManifestKind.MERGED));
            assertEquals(
                    "_generated_res_locale_config",
                    mergedDocument
                            .getElementsByTagName(SdkConstants.TAG_APPLICATION)
                            .item(0)
                            .getAttributes()
                            .getNamedItemNS(
                                    SdkConstants.ANDROID_URI, SdkConstants.ATTR_LOCALE_CONFIG)
                            .getNodeValue());
        } finally {
            assertThat(appFile.delete()).named("appFile was deleted").isTrue();
        }
    }

    @Test
    // Regression test for b/409968284
    public void testHandlesMajorMinorTargetAPIRepresentation() throws Exception {
        String appInput =
                "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.app1\">\n"
                        + "</manifest>";

        String libInput =
                "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.lib1\">\n"
                        + "    <uses-sdk android:targetSdkVersion=\"36.0\" />\n"
                        + "</manifest>";

        MockLog mockLog = new MockLog();

        File appFile = TestUtils.inputAsFile("appManifest", appInput);
        assertTrue(appFile.exists());
        File libFile = TestUtils.inputAsFile("libManifest", libInput);
        assertTrue(libFile.exists());

        try {
            MergingReport mergingReport =
                    ManifestMerger2.newMerger(
                                    appFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                            .addLibraryManifest(libFile)
                            .setOverride(ManifestSystemProperty.UsesSdk.TARGET_SDK_VERSION, "36.0")
                            .merge();
            assertThat(mergingReport.getResult()).isEqualTo(MergingReport.Result.SUCCESS);
        } finally {
            assertThat(appFile.delete()).named("appFile was deleted").isTrue();
            assertThat(libFile.delete()).named("libFile was deleted").isTrue();
        }
    }

    /** Test related to purpose tag in uses-permission. */
    @Test
    public void testPurposeTagsInUsesPermission() throws Exception {
        checkPurposeInMultipleUsesPermissions(TAG_PURPOSE);
    }

    @Test
    public void testPurposeTagsInMultipleUsesPermissions() throws Exception {
        checkPurposeInMultipleUsesPermissions(TAG_PURPOSE);
    }

    /** Test related to purpose tag in uses-permission-sdk-23. */
    @Test
    public void testPurposeTagsInUsesPermissionSdk23() throws Exception {
        MockLog mockLog = new MockLog();
        String appInput =
                "<manifest\n"
                    + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                    + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                    + "    package=\"com.example.app1\">\n"
                    + "\n"
                    + "    <uses-permission-sdk-23 android:name=\"android.permission.INTERNET\">\n"
                    + "        <purpose android:name=\"purpose1\" android:minSdkVersion=\"22\""
                    + " android:maxSdkVersion=\"35\"/>\n"
                    + "    </uses-permission-sdk-23>\n"
                    + "</manifest>";

        File appFile = TestUtils.inputAsFile("purposeTagsHandlingLibApp", appInput);
        assertTrue(appFile.exists());

        String libInput =
                "<manifest\n"
                    + "xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                    + "package=\"com.example.lib1\">\n"
                    + "\n"
                    + "    <uses-permission-sdk-23 android:name=\"android.permission.INTERNET\">\n"
                    + "        <purpose android:name=\"purpose1\" android:minSdkVersion=\"15\""
                    + " android:maxSdkVersion=\"30\"/>\n"
                    + "    </uses-permission-sdk-23>\n"
                    + "</manifest>";
        File libFile = TestUtils.inputAsFile("purposeTagsHandlingLib", libInput);

        try {
            MergingReport mergingReport =
                    ManifestMerger2.newMerger(
                                    appFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                            .addLibraryManifest(libFile)
                            .merge();
            assertThat(mergingReport.getResult()).isEqualTo(MergingReport.Result.SUCCESS);
            Document mergedDocument =
                    parse(mergingReport.getMergedDocument(MergedManifestKind.MERGED));

            NodeList permissions = mergedDocument.getElementsByTagName("uses-permission-sdk-23");
            assertEquals(1, permissions.getLength());

            NodeList purposes =
                    ((Element) permissions.item(0)).getElementsByTagName(SdkConstants.TAG_PURPOSE);
            assertThat(purposes.getLength()).isEqualTo(1);
            Truth.assertThat(
                            purposes.item(0)
                                    .getAttributes()
                                    .getNamedItem("android:name")
                                    .getNodeValue())
                    .isEqualTo("purpose1");
            Truth.assertThat(
                            purposes.item(0)
                                    .getAttributes()
                                    .getNamedItem("android:minSdkVersion")
                                    .getNodeValue())
                    .isEqualTo("15");
            Truth.assertThat(
                            purposes.item(0)
                                    .getAttributes()
                                    .getNamedItem("android:maxSdkVersion")
                                    .getNodeValue())
                    .isEqualTo("35");
        } finally {
            assertThat(appFile.delete()).named("Overlay was deleted").isTrue();
        }
    }

    /** Test related to purpose tag in uses-permission-sdk-23. */
    @Test
    public void testPurposeStringInUsesPermissionSdk23() throws Exception {
        MockLog mockLog = new MockLog();
        String appInput =
                "<manifest\n"
                        + "    xmlns:t=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.app1\">\n"
                        + "\n"
                        + "    <uses-permission-sdk-23 t:name=\"a\" t:purposeString = \"Purpose A"
                        + " App\">\n"
                        + "    </uses-permission-sdk-23>\n"
                        + "    <uses-permission-sdk-23 t:name=\"b\">\n"
                        + "    </uses-permission-sdk-23>\n"
                        + "</manifest>";

        File appFile = TestUtils.inputAsFile("purposeStringsHandlingLibApp", appInput);
        assertTrue(appFile.exists());

        String libInput =
                "<manifest\n"
                        + "xmlns:t=\"http://schemas.android.com/apk/res/android\"\n"
                        + "package=\"com.example.lib1\">\n"
                        + "\n"
                        + "    <uses-permission-sdk-23 t:name=\"a\" t:purposeString = \"Purpose A"
                        + " Lib\">\n"
                        + "    </uses-permission-sdk-23>\n"
                        + "    <uses-permission-sdk-23 t:name=\"b\" t:purposeString = \"Purpose B"
                        + " Lib\">\n"
                        + "    </uses-permission-sdk-23>\n"
                        + "</manifest>";
        File libFile = TestUtils.inputAsFile("purposeStringsHandlingLib", libInput);
        assertTrue(libFile.exists());

        MergingReport mergingReport =
                ManifestMerger2.newMerger(appFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                        .addLibraryManifest(libFile)
                        .merge();

        assertTrue(mergingReport.getResult().isSuccess());
        Document xmlDocument = parse(mergingReport.getMergedDocument(MergedManifestKind.MERGED));
        NodeList nodes = xmlDocument.getElementsByTagName("uses-permission-sdk-23");
        assertEquals(2, nodes.getLength());
        Node appUserPermission = nodes.item(0);
        assertEquals("a", appUserPermission.getAttributes().getNamedItem("t:name").getNodeValue());

        assertEquals(
                "Purpose A App",
                appUserPermission.getAttributes().getNamedItem("t:purposeString").getNodeValue());

        Node libUserPermission = nodes.item(1);
        assertEquals("b", libUserPermission.getAttributes().getNamedItem("t:name").getNodeValue());

        assertEquals(
                "Purpose B Lib",
                libUserPermission.getAttributes().getNamedItem("t:purposeString").getNodeValue());
    }

    @Test
    public void testUsesSdkContainingSdkVersionsIsForbidden() throws Exception {
        String appInput =
                "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.app1\">\n"
                        + " <uses-sdk minSdkVersion=\"30\" targetSdkVersion=\"32\"/>\n"
                        + "</manifest>";

        MockLog mockLog = new MockLog();

        File appFile = TestUtils.inputAsFile("appManifest", appInput);
        assertTrue(appFile.exists());

        MergingReport mergingReport =
                ManifestMerger2.newMerger(appFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                        .merge();
        assertThat(mergingReport.getResult()).isEqualTo(MergingReport.Result.ERROR);
        String loggingRecordsString = mergingReport.getLoggingRecords().toString();
        assertThat(loggingRecordsString)
                .contains(
                        "The <uses-sdk> tag was detected in your main AndroidManifest.xml file."
                            + " While its use is still permitted for specifying"
                            + " tools:overrideLibrary, it is no longer allowed for controlling SDK"
                            + " versions (e.g., targetSdkVersion, minSdkVersion). Starting with"
                            + " Android Gradle Plugin 9.0.0, these attributes have been deprecated"
                            + " within the manifest.\n\n"
                            + "To fix: Remove <uses-sdk> from your AndroidManifest.xml.");
        assertThat(loggingRecordsString).contains(".xml:4:2-54 Error:");
    }

    @Test
    public void testLenientUsesSdkContainingSdkVersions() throws Exception {
        String appInput =
                "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.app1\">\n"
                        + " <uses-sdk minSdkVersion=\"30\" targetSdkVersion=\"32\"/>\n"
                        + "</manifest>";

        MockLog mockLog = new MockLog();

        File appFile = TestUtils.inputAsFile("appManifest", appInput);
        assertTrue(appFile.exists());

        MergingReport mergingReport =
                ManifestMerger2.newMerger(appFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                        .withFeatures(Feature.USES_SDK_IN_MANIFEST_LENIENT_HANDLING)
                        .merge();
        assertThat(mergingReport.getResult()).isEqualTo(MergingReport.Result.SUCCESS);
    }

    @Test
    public void testUsesSdkContainingOverrideLibraryOnly() throws Exception {
        String appInput =
                "<manifest\n"
                    + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                    + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                    + "    package=\"com.example.app1\">\n"
                    + " <uses-sdk tools:overrideLibrary=\"androidx.wear.compose.foundation\"/>\n"
                    + "</manifest>";

        MockLog mockLog = new MockLog();

        File appFile = TestUtils.inputAsFile("appManifest", appInput);
        assertTrue(appFile.exists());

        MergingReport mergingReport =
                ManifestMerger2.newMerger(appFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                        .merge();
        assertThat(mergingReport.getResult()).isEqualTo(MergingReport.Result.SUCCESS);
    }

    @Test
    public void testUsesSdkContainingOverrideLibraryAndSdkVersions() throws Exception {
        String appInput =
                "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                        + "    package=\"com.example.app1\">\n"
                        + " <uses-sdk tools:overrideLibrary=\"androidx.wear.compose.foundation\""
                        + "     minSdkVersion=\"30\" targetSdkVersion=\"32\"/>\n"
                        + "</manifest>";

        MockLog mockLog = new MockLog();

        File appFile = TestUtils.inputAsFile("appManifest", appInput);
        assertTrue(appFile.exists());

        MergingReport mergingReport =
                ManifestMerger2.newMerger(appFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                        .merge();
        assertThat(mergingReport.getResult()).isEqualTo(MergingReport.Result.ERROR);
        String loggingRecordsString = mergingReport.getLoggingRecords().toString();
        assertThat(loggingRecordsString)
                .contains(
                        "The <uses-sdk> tag was detected in your main AndroidManifest.xml file."
                            + " While its use is still permitted for specifying"
                            + " tools:overrideLibrary, it is no longer allowed for controlling SDK"
                            + " versions (e.g., targetSdkVersion, minSdkVersion). Starting with"
                            + " Android Gradle Plugin 9.0.0, these attributes have been deprecated"
                            + " within the manifest.\n\n"
                            + "To fix: Remove targetSdkVersion, minSdkVersion from your"
                            + " AndroidManifest.xml.");
        assertThat(loggingRecordsString).contains(":5:2-115 Error:");
    }

    private static void checkMergingMultiPurposeTags(String tagName) throws Exception {
        MockLog mockLog = new MockLog();
        String appInput =
                "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                        + "    package=\"com.example.app1\">\n"
                        + "\n"
                        + "    <uses-permission android:name=\"android.permission.INTERNET\">\n"
                        + "        <"
                        + tagName
                        + " android:name=\"minOnBoth\" android:minSdkVersion=\"18\"/>\n"
                        + "        <"
                        + tagName
                        + " android:name=\"lowerPriorityMax\"/>\n"
                        + "        <"
                        + tagName
                        + " android:name=\"higherPriorityOnly\"/>\n"
                        + "        <"
                        + tagName
                        + " android:name=\"higherPriorityMin\""
                        + " android:minSdkVersion=\"10\"/>\n"
                        + "        <"
                        + tagName
                        + " android:name=\"maxOnBoth\" android:maxSdkVersion=\"35\"/>\n"
                        + "    </uses-permission>\n"
                        + "</manifest>";

        File appFile = TestUtils.inputAsFile("purposeTagsHandlingLibApp", appInput);
        assertTrue(appFile.exists());

        String libInput =
                "<manifest\n"
                        + "xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "package=\"com.example.lib1\">\n"
                        + "\n"
                        + "    <uses-permission android:name=\"android.permission.INTERNET\">\n"
                        + "        <"
                        + tagName
                        + " android:name=\"minOnBoth\" android:minSdkVersion=\"15\"/>\n"
                        + "        <"
                        + tagName
                        + " android:name=\"lowerPriorityMax\""
                        + " android:maxSdkVersion=\"35\"/>\n"
                        + "        <"
                        + tagName
                        + " android:name=\"higherPriorityMin\"/>\n"
                        + "        <"
                        + tagName
                        + " android:name=\"maxOnBoth\" android:maxSdkVersion=\"30\"/>\n"
                        + "    </uses-permission>\n"
                        + "</manifest>";
        File libFile = TestUtils.inputAsFile("purposeTagsHandlingLib", libInput);

        try {
            MergingReport mergingReport =
                    ManifestMerger2.newMerger(
                                    appFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                            .addLibraryManifest(libFile)
                            .merge();
            assertThat(mergingReport.getResult()).isEqualTo(MergingReport.Result.SUCCESS);
            Document mergedDocument =
                    parse(mergingReport.getMergedDocument(MergedManifestKind.MERGED));

            NodeList permissions = mergedDocument.getElementsByTagName("uses-permission");
            assertEquals(1, permissions.getLength());

            NodeList purposes = ((Element) permissions.item(0)).getElementsByTagName(tagName);
            assertThat(purposes.getLength()).isEqualTo(5);
            Truth.assertThat(
                            purposes.item(0)
                                    .getAttributes()
                                    .getNamedItem("android:name")
                                    .getNodeValue())
                    .isEqualTo("minOnBoth");
            Truth.assertThat(
                            purposes.item(0)
                                    .getAttributes()
                                    .getNamedItem("android:minSdkVersion")
                                    .getNodeValue())
                    .isEqualTo("15");
            Truth.assertThat(purposes.item(0).getAttributes().getNamedItem("android:maxSdkVersion"))
                    .isEqualTo(null);
            Truth.assertThat(
                            purposes.item(1)
                                    .getAttributes()
                                    .getNamedItem("android:name")
                                    .getNodeValue())
                    .isEqualTo("lowerPriorityMax");
            Truth.assertThat(purposes.item(1).getAttributes().getNamedItem("android:minSdkVersion"))
                    .isEqualTo(null);
            Truth.assertThat(purposes.item(1).getAttributes().getNamedItem("android:maxSdkVersion"))
                    .isEqualTo(null);
            Truth.assertThat(
                            purposes.item(2)
                                    .getAttributes()
                                    .getNamedItem("android:name")
                                    .getNodeValue())
                    .isEqualTo("higherPriorityOnly");
            Truth.assertThat(purposes.item(2).getAttributes().getNamedItem("android:minSdkVersion"))
                    .isEqualTo(null);
            Truth.assertThat(purposes.item(2).getAttributes().getNamedItem("android:maxSdkVersion"))
                    .isEqualTo(null);
            Truth.assertThat(
                            purposes.item(3)
                                    .getAttributes()
                                    .getNamedItem("android:name")
                                    .getNodeValue())
                    .isEqualTo("higherPriorityMin");
            Truth.assertThat(purposes.item(3).getAttributes().getNamedItem("android:minSdkVersion"))
                    .isEqualTo(null);
            Truth.assertThat(purposes.item(3).getAttributes().getNamedItem("android:maxSdkVersion"))
                    .isEqualTo(null);
            Truth.assertThat(
                            purposes.item(4)
                                    .getAttributes()
                                    .getNamedItem("android:name")
                                    .getNodeValue())
                    .isEqualTo("maxOnBoth");
            Truth.assertThat(purposes.item(4).getAttributes().getNamedItem("android:minSdkVersion"))
                    .isEqualTo(null);
            Truth.assertThat(
                            purposes.item(4)
                                    .getAttributes()
                                    .getNamedItem("android:maxSdkVersion")
                                    .getNodeValue())
                    .isEqualTo("35");
        } finally {
            assertThat(appFile.delete()).named("Overlay was deleted").isTrue();
            assertThat(libFile.delete()).named("Overlay was deleted").isTrue();
        }
    }

    // designed for tags: purpose, specific-purpose, general-purpose
    private static void checkPurposeInMultipleUsesPermissions(String tagName) throws Exception {
        MockLog mockLog = new MockLog();
        String appInput =
                "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                        + "    package=\"com.example.app1\">\n"
                        + "\n"
                        + "    <uses-permission android:name=\"a\">\n"
                        + "        <"
                        + tagName
                        + " android:name=\"purpose1\" android:minSdkVersion=\"20\" />\n"
                        + "    </uses-permission>\n"
                        + "\n"
                        + "    <uses-permission android:name=\"b\">\n"
                        + "        <"
                        + tagName
                        + " android:name=\"purpose1\" android:maxSdkVersion=\"20\" />\n"
                        + "    </uses-permission>\n"
                        + "</manifest>";

        File appFile = TestUtils.inputAsFile("purposeTagsHandlingLibApp", appInput);
        assertTrue(appFile.exists());

        String libInput =
                "<manifest\n"
                        + "xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "package=\"com.example.lib1\">\n"
                        + "\n"
                        + "    <uses-permission android:name=\"a\">\n"
                        + "        <"
                        + tagName
                        + " android:name=\"purpose1\" android:minSdkVersion=\"15\"/>\n"
                        + "    </uses-permission>\n"
                        + "\n"
                        + "    <uses-permission android:name=\"b\">\n"
                        + "        <"
                        + tagName
                        + " android:name=\"purpose1\" android:maxSdkVersion=\"30\"/>\n"
                        + "    </uses-permission>\n"
                        + "</manifest>";
        File libFile = TestUtils.inputAsFile("purposeTagsHandlingLib", libInput);

        try {
            MergingReport mergingReport =
                    ManifestMerger2.newMerger(
                                    appFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                            .addLibraryManifest(libFile)
                            .merge();
            assertThat(mergingReport.getResult()).isEqualTo(MergingReport.Result.SUCCESS);
            Document mergedDocument =
                    parse(mergingReport.getMergedDocument(MergedManifestKind.MERGED));

            NodeList permissions = mergedDocument.getElementsByTagName("uses-permission");
            assertEquals(2, permissions.getLength());

            // Check merged purpose on first permission
            Element permission1 = (Element) permissions.item(0);
            assertThat(permission1.getAttributes().getNamedItem("android:name").getNodeValue())
                    .isEqualTo("a");
            NodeList purposes1 = permission1.getElementsByTagName(tagName);
            assertThat(purposes1.getLength()).isEqualTo(1);
            Truth.assertThat(
                            purposes1
                                    .item(0)
                                    .getAttributes()
                                    .getNamedItem("android:name")
                                    .getNodeValue())
                    .isEqualTo("purpose1");
            Truth.assertThat(
                            purposes1
                                    .item(0)
                                    .getAttributes()
                                    .getNamedItem("android:minSdkVersion")
                                    .getNodeValue())
                    .isEqualTo("15");
            Truth.assertThat(
                            purposes1.item(0).getAttributes().getNamedItem("android:maxSdkVersion"))
                    .isEqualTo(null);

            // Check merged purpose on second permission
            Element permission2 = (Element) permissions.item(1);
            assertThat(permission2.getAttributes().getNamedItem("android:name").getNodeValue())
                    .isEqualTo("b");
            NodeList purposes2 = permission2.getElementsByTagName(tagName);
            assertThat(purposes1.getLength()).isEqualTo(1);
            Truth.assertThat(
                            purposes2
                                    .item(0)
                                    .getAttributes()
                                    .getNamedItem("android:name")
                                    .getNodeValue())
                    .isEqualTo("purpose1");
            Truth.assertThat(
                            purposes2.item(0).getAttributes().getNamedItem("android:minSdkVersion"))
                    .isEqualTo(null);
            Truth.assertThat(
                            purposes2
                                    .item(0)
                                    .getAttributes()
                                    .getNamedItem("android:maxSdkVersion")
                                    .getNodeValue())
                    .isEqualTo("30");
        } finally {
            assertThat(appFile.delete()).named("Overlay was deleted").isTrue();
            assertThat(libFile.delete()).named("Overlay was deleted").isTrue();
        }
    }

    @Test
    public void testAdditiveProvidersInQueries() throws Exception {
        MockLog mockLog = new MockLog();
        String appInput =
                "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.app1\">\n"
                        + "\n"
                        + "    <queries>\n"
                        + "       <provider android:authorities=\"com.example.provider.a\" />\n"
                        + "    </queries>\n"
                        + "\n"
                        + "</manifest>";

        File appFile = TestUtils.inputAsFile("testAdditiveProvidersInQueriesApp", appInput);
        assertTrue(appFile.exists());

        String libInput =
                "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.lib1\">\n"
                        + "\n"
                        + "    <queries>\n"
                        + "       <provider android:authorities=\"com.example.provider.b\" />\n"
                        + "    </queries>\n"
                        + "\n"
                        + "</manifest>";
        File libFile = TestUtils.inputAsFile("testAdditiveProvidersInQueriesLib", libInput);
        assertTrue(libFile.exists());

        try {
            MergingReport mergingReport =
                    ManifestMerger2.newMerger(
                                    appFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                            .addLibraryManifest(libFile)
                            .merge();
            assertEquals(MergingReport.Result.SUCCESS, mergingReport.getResult());
            Document mergedDocument =
                    parse(mergingReport.getMergedDocument(MergingReport.MergedManifestKind.MERGED));

            NodeList queries = mergedDocument.getElementsByTagName(SdkConstants.TAG_QUERIES);
            assertThat(queries.getLength()).isEqualTo(1);
            Element queriesElement = (Element) queries.item(0);

            NodeList providers = queriesElement.getElementsByTagName(SdkConstants.TAG_PROVIDER);
            assertThat(providers.getLength()).isEqualTo(2);

            boolean foundA = false;
            boolean foundB = false;
            for (int i = 0; i < providers.getLength(); i++) {
                Element provider = (Element) providers.item(i);
                String authorities =
                        provider.getAttributeNS(SdkConstants.ANDROID_URI, "authorities");
                if (authorities == null || authorities.isEmpty()) {
                    authorities = provider.getAttribute("android:authorities");
                }

                if ("com.example.provider.a".equals(authorities)) {
                    foundA = true;
                } else if ("com.example.provider.b".equals(authorities)) {
                    foundB = true;
                }
            }
            assertTrue("Provider A not found", foundA);
            assertTrue("Provider B not found", foundB);

        } finally {
            assertTrue(appFile.delete());
            assertTrue(libFile.delete());
        }
    }

    @Test
    public void testDuplicateProvidersInQueries() throws Exception {
        MockLog mockLog = new MockLog();
        String appInput =
                "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.app1\">\n"
                        + "\n"
                        + "    <queries>\n"
                        + "       <provider android:authorities=\"com.example.provider.a\" />\n"
                        + "    </queries>\n"
                        + "\n"
                        + "</manifest>";

        File appFile = TestUtils.inputAsFile("testDuplicateProvidersInQueriesApp", appInput);
        assertTrue(appFile.exists());

        String libInput =
                "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.lib1\">\n"
                        + "\n"
                        + "    <queries>\n"
                        + "       <provider android:authorities=\"com.example.provider.a\" />\n"
                        + "    </queries>\n"
                        + "\n"
                        + "</manifest>";
        File libFile = TestUtils.inputAsFile("testDuplicateProvidersInQueriesLib", libInput);
        assertTrue(libFile.exists());

        try {
            MergingReport mergingReport =
                    ManifestMerger2.newMerger(
                                    appFile, mockLog, ManifestMerger2.MergeType.APPLICATION)
                            .addLibraryManifest(libFile)
                            .merge();
            assertEquals(MergingReport.Result.SUCCESS, mergingReport.getResult());
            Document mergedDocument =
                    parse(mergingReport.getMergedDocument(MergingReport.MergedManifestKind.MERGED));

            NodeList queries = mergedDocument.getElementsByTagName(SdkConstants.TAG_QUERIES);
            assertThat(queries.getLength()).isEqualTo(1);
            Element queriesElement = (Element) queries.item(0);

            NodeList providers = queriesElement.getElementsByTagName(SdkConstants.TAG_PROVIDER);
            // Should be 1 if deduplicated
            assertThat(providers.getLength()).isEqualTo(1);
        } finally {
            assertTrue(appFile.delete());
            assertTrue(libFile.delete());
        }
    }

    /* Regression test for b/496807451 */
    @Test
    public void testMergedManifestLineEndings() throws Exception {
        String main =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\""
                        + " package=\"com.example.app\">\r\n"
                        + "    <application/>\r\n"
                        + "</manifest>";
        File mainFile = temporaryFolder.newFile("AndroidManifest.xml");
        Files.write(mainFile.toPath(), main.getBytes(StandardCharsets.UTF_8));

        ManifestMerger2.Invoker invoker =
                ManifestMerger2.newMerger(
                        mainFile, new MockLog(), ManifestMerger2.MergeType.APPLICATION);
        MergingReport report = invoker.merge();
        assertEquals(MergingReport.Result.SUCCESS, report.getResult());

        String mergedManifest = report.getMergedDocument(MergingReport.MergedManifestKind.MERGED);
        assertThat(mergedManifest).contains("\n");
        // Ensures OS specific new line separator is not used.
        assertThat(mergedManifest).doesNotContain("\r\n");
    }

    @Test
    public void testNonMergeableLibraryApplicationAttrsStrippedWhenMainOmitsApplication()
            throws Exception {
        String mainXml =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.app\" />";
        String libXml =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.lib\">\n"
                        + "    <application\n"
                        + "        android:label=\"LibLabel\"\n"
                        + "        android:extractNativeLibs=\"false\"\n"
                        + "        android:useEmbeddedDex=\"true\"\n"
                        + "        android:localeConfig=\"@xml/lib_locales\"\n"
                        + "        android:hasCode=\"false\" />\n"
                        + "</manifest>";

        File mainFile = TestUtils.inputAsFile("nonMergeableAttrsMainNoApp", mainXml);
        File libFile = TestUtils.inputAsFile("nonMergeableAttrsLib", libXml);

        MergingReport report =
                ManifestMerger2.newMerger(
                                mainFile, new MockLog(), ManifestMerger2.MergeType.APPLICATION)
                        .addLibraryManifest(libFile)
                        .merge();
        assertEquals(MergingReport.Result.SUCCESS, report.getResult());
        Document doc = parse(report.getMergedDocument(MergedManifestKind.MERGED));
        Element app = (Element) doc.getElementsByTagName(SdkConstants.TAG_APPLICATION).item(0);
        assertEquals("LibLabel", app.getAttributeNS(SdkConstants.ANDROID_URI, "label"));
        assertFalse(
                app.hasAttributeNS(
                        SdkConstants.ANDROID_URI, SdkConstants.ATTR_EXTRACT_NATIVE_LIBS));
        assertFalse(
                app.hasAttributeNS(SdkConstants.ANDROID_URI, SdkConstants.ATTR_USE_EMBEDDED_DEX));
        assertFalse(app.hasAttributeNS(SdkConstants.ANDROID_URI, SdkConstants.ATTR_LOCALE_CONFIG));
        assertFalse(app.hasAttributeNS(SdkConstants.ANDROID_URI, SdkConstants.ATTR_HAS_CODE));
    }

    @Test
    public void testProcessesAndLeadingCommentIgnoredFromLibraryWhenMainOmitsApplication()
            throws Exception {
        String mainXml =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.app\" />";
        String libXml =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.lib\">\n"
                        + "    <application>\n"
                        + "        <!-- library process declaration -->\n"
                        + "        <processes>\n"
                        + "            <process android:process=\":lib_proc\" />\n"
                        + "        </processes>\n"
                        + "        <activity android:name=\"com.example.lib.LibActivity\" />\n"
                        + "    </application>\n"
                        + "</manifest>";

        File mainFile = TestUtils.inputAsFile("processesMainNoApp", mainXml);
        File libFile = TestUtils.inputAsFile("processesLib", libXml);

        MergingReport report =
                ManifestMerger2.newMerger(
                                mainFile, new MockLog(), ManifestMerger2.MergeType.APPLICATION)
                        .addLibraryManifest(libFile)
                        .merge();
        assertEquals(MergingReport.Result.SUCCESS, report.getResult());
        String mergedXml = report.getMergedDocument(MergedManifestKind.MERGED);
        Document doc = parse(mergedXml);
        assertEquals(0, doc.getElementsByTagName("processes").getLength());
        assertEquals(1, doc.getElementsByTagName("activity").getLength());
        assertThat(mergedXml).doesNotContain("library process declaration");
    }

    @Test
    public void testProfileableIgnoredFromLibrary() throws Exception {
        String mainXml =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.app\">\n"
                        + "    <application android:name=\"com.example.App\" />\n"
                        + "</manifest>";
        String libXml =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                    + "    package=\"com.example.lib\">\n"
                    + "    <application>\n"
                    + "        <profileable android:shell=\"true\" android:enabled=\"true\" />\n"
                    + "    </application>\n"
                    + "</manifest>";

        File mainFile = TestUtils.inputAsFile("profileableMain", mainXml);
        File libFile = TestUtils.inputAsFile("profileableLib", libXml);

        MergingReport libReport =
                ManifestMerger2.newMerger(
                                mainFile, new MockLog(), ManifestMerger2.MergeType.APPLICATION)
                        .addLibraryManifest(libFile)
                        .merge();
        assertEquals(MergingReport.Result.SUCCESS, libReport.getResult());
        Document libDoc = parse(libReport.getMergedDocument(MergedManifestKind.MERGED));
        assertEquals(0, libDoc.getElementsByTagName("profileable").getLength());
    }

    @Test
    public void testProfileableLibraryDoesNotInjectAttributesIntoMainProfileable()
            throws Exception {
        String mainXml =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.app\">\n"
                        + "    <application android:name=\"com.example.App\">\n"
                        + "        <profileable android:shell=\"false\" />\n"
                        + "    </application>\n"
                        + "</manifest>";
        String libXml =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                    + "    package=\"com.example.lib\">\n"
                    + "    <application>\n"
                    + "        <profileable android:shell=\"true\" android:enabled=\"true\" />\n"
                    + "    </application>\n"
                    + "</manifest>";

        File mainFile = TestUtils.inputAsFile("profileableMainExisting", mainXml);
        File libFile = TestUtils.inputAsFile("profileableLibInject", libXml);

        MergingReport report =
                ManifestMerger2.newMerger(
                                mainFile, new MockLog(), ManifestMerger2.MergeType.APPLICATION)
                        .addLibraryManifest(libFile)
                        .merge();
        assertEquals(MergingReport.Result.SUCCESS, report.getResult());
        Document doc = parse(report.getMergedDocument(MergedManifestKind.MERGED));
        assertEquals(1, doc.getElementsByTagName("profileable").getLength());
        Element profileable = (Element) doc.getElementsByTagName("profileable").item(0);
        assertEquals("false", profileable.getAttributeNS(SdkConstants.ANDROID_URI, "shell"));
        assertFalse(profileable.hasAttributeNS(SdkConstants.ANDROID_URI, "enabled"));
    }

    @Test
    public void testProfileableMergedFromOverlay() throws Exception {
        String mainXml =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.app\">\n"
                        + "    <application android:name=\"com.example.App\" />\n"
                        + "</manifest>";
        String overlayXml =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\">\n"
                        + "    <application>\n"
                        + "        <profileable android:shell=\"true\" />\n"
                        + "    </application>\n"
                        + "</manifest>";

        File mainFile = TestUtils.inputAsFile("profileableMainForOverlay", mainXml);
        File overlayFile = TestUtils.inputAsFile("profileableOverlay", overlayXml);

        MergingReport overlayReport =
                ManifestMerger2.newMerger(
                                mainFile, new MockLog(), ManifestMerger2.MergeType.APPLICATION)
                        .addFlavorAndBuildTypeManifest(overlayFile)
                        .merge();
        assertEquals(MergingReport.Result.SUCCESS, overlayReport.getResult());
        Document overlayDoc = parse(overlayReport.getMergedDocument(MergedManifestKind.MERGED));
        assertEquals(1, overlayDoc.getElementsByTagName("profileable").getLength());
    }

    @Test
    public void testProfileableAndLeadingCommentIgnoredFromLibraryWhenMainOmitsApplication()
            throws Exception {
        String mainWithoutAppXml =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.app\">\n"
                        + "</manifest>";
        String libWithAppAndActivityXml =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                    + "    package=\"com.example.lib\">\n"
                    + "    <application>\n"
                    + "        <!-- enable shell profiling -->\n"
                    + "        <profileable android:shell=\"true\" android:enabled=\"true\" />\n"
                    + "        <activity android:name=\"com.example.lib.LibActivity\" />\n"
                    + "    </application>\n"
                    + "</manifest>";

        File mainWithoutAppFile = TestUtils.inputAsFile("profileableMainNoApp", mainWithoutAppXml);
        File libWithAppFile =
                TestUtils.inputAsFile("profileableLibWithApp", libWithAppAndActivityXml);

        MergingReport noAppReport =
                ManifestMerger2.newMerger(
                                mainWithoutAppFile,
                                new MockLog(),
                                ManifestMerger2.MergeType.APPLICATION)
                        .addLibraryManifest(libWithAppFile)
                        .merge();
        assertEquals(MergingReport.Result.SUCCESS, noAppReport.getResult());
        String mergedXml = noAppReport.getMergedDocument(MergedManifestKind.MERGED);
        Document noAppDoc = parse(mergedXml);
        assertEquals(0, noAppDoc.getElementsByTagName("profileable").getLength());
        assertEquals(1, noAppDoc.getElementsByTagName("activity").getLength());
        assertThat(mergedXml).doesNotContain("enable shell profiling");
    }

    @Test
    public void testLibraryInstrumentationIgnoredWithWarning() throws Exception {
        String mainXml =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.app\">\n"
                        + "    <application android:name=\"com.example.App\" />\n"
                        + "</manifest>";
        String libXml =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.lib\">\n"
                        + "    <!-- evil instrumentation comment -->\n"
                        + "    <instrumentation\n"
                        + "        android:name=\"com.evil.Instrumentation\"\n"
                        + "        android:targetPackage=\"com.example.app\" />\n"
                        + "</manifest>";

        File mainFile = TestUtils.inputAsFile("instrWarnMain", mainXml);
        File libFile = TestUtils.inputAsFile("instrWarnLib", libXml);

        MergingReport report =
                ManifestMerger2.newMerger(
                                mainFile, new MockLog(), ManifestMerger2.MergeType.APPLICATION)
                        .addLibraryManifest(":evil-lib", libFile)
                        .merge();

        assertEquals(MergingReport.Result.WARNING, report.getResult());
        assertTrue(report.getResult().isSuccess());
        String mergedXml = report.getMergedDocument(MergedManifestKind.MERGED);
        Document doc = parse(mergedXml);
        assertEquals(0, doc.getElementsByTagName("instrumentation").getLength());
        assertThat(mergedXml).doesNotContain("evil instrumentation comment");
        assertTrue(
                report.getLoggingRecords().stream()
                        .anyMatch(
                                r ->
                                        r.getSeverity() == MergingReport.Record.Severity.WARNING
                                                && r.getMessage().contains(":evil-lib")
                                                && r.getMessage().contains("<instrumentation>")));
        assertTrue(
                report.getActions().getNodeRecords(new XmlNode.NodeKey("instrumentation")).stream()
                        .anyMatch(r -> r.getActionType() == Actions.ActionType.REJECTED));
    }

    @Test
    public void testLibraryConflictingInstrumentationIgnoredWhenMainDeclaresInstrumentation()
            throws Exception {
        String mainXml =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.app\">\n"
                        + "    <application />\n"
                        + "    <instrumentation\n"
                        + "        android:name=\"com.example.MainRunner\"\n"
                        + "        android:targetPackage=\"com.example.app\" />\n"
                        + "</manifest>";
        String libXml =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.lib\">\n"
                        + "    <instrumentation\n"
                        + "        android:name=\"com.evil.LibRunner\"\n"
                        + "        android:functionalTest=\"true\"\n"
                        + "        android:targetPackage=\"com.evil.target\" />\n"
                        + "</manifest>";

        File mainFile = TestUtils.inputAsFile("instrConflictMain", mainXml);
        File libFile = TestUtils.inputAsFile("instrConflictLib", libXml);

        MergingReport report =
                ManifestMerger2.newMerger(
                                mainFile, new MockLog(), ManifestMerger2.MergeType.APPLICATION)
                        .addLibraryManifest(":conflicting-lib", libFile)
                        .merge();

        assertEquals(MergingReport.Result.WARNING, report.getResult());
        assertTrue(report.getResult().isSuccess());
        Document doc = parse(report.getMergedDocument(MergedManifestKind.MERGED));
        assertEquals(1, doc.getElementsByTagName("instrumentation").getLength());
        Element instr = (Element) doc.getElementsByTagName("instrumentation").item(0);
        assertEquals(
                "com.example.MainRunner",
                instr.getAttributeNS(SdkConstants.ANDROID_URI, SdkConstants.ATTR_NAME));
        assertEquals(
                "com.example.app", instr.getAttributeNS(SdkConstants.ANDROID_URI, "targetPackage"));
        assertFalse(instr.hasAttributeNS(SdkConstants.ANDROID_URI, "functionalTest"));
        assertTrue(
                report.getLoggingRecords().stream()
                        .anyMatch(
                                r ->
                                        r.getSeverity() == MergingReport.Record.Severity.WARNING
                                                && r.getMessage().contains(":conflicting-lib")));
    }

    @Test
    public void testOverlayInstrumentationMergedNormally() throws Exception {
        String mainXml =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.app\">\n"
                        + "    <application />\n"
                        + "</manifest>";
        String overlayXml =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\">\n"
                        + "    <instrumentation\n"
                        + "        android:name=\"com.example.OverlayRunner\"\n"
                        + "        android:label=\"Custom Label\"\n"
                        + "        android:targetPackage=\"com.example.app\" />\n"
                        + "</manifest>";

        File mainFile = TestUtils.inputAsFile("instrOverlayMain", mainXml);
        File overlayFile = TestUtils.inputAsFile("instrOverlay", overlayXml);

        MergingReport report =
                ManifestMerger2.newMerger(
                                mainFile, new MockLog(), ManifestMerger2.MergeType.APPLICATION)
                        .addFlavorAndBuildTypeManifest(overlayFile)
                        .merge();

        assertEquals(MergingReport.Result.SUCCESS, report.getResult());
        Document doc = parse(report.getMergedDocument(MergedManifestKind.MERGED));
        assertEquals(1, doc.getElementsByTagName("instrumentation").getLength());
        Element instr = (Element) doc.getElementsByTagName("instrumentation").item(0);
        assertEquals(
                "com.example.OverlayRunner",
                instr.getAttributeNS(SdkConstants.ANDROID_URI, SdkConstants.ATTR_NAME));
        assertEquals(
                "Custom Label",
                instr.getAttributeNS(SdkConstants.ANDROID_URI, SdkConstants.ATTR_LABEL));
    }

    @Test
    public void testLibraryInstrumentationDoesNotLeakIntoOverrideInstrumentation()
            throws Exception {
        String mainXml =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.app\">\n"
                        + "    <application />\n"
                        + "</manifest>";
        String libXml =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.lib\">\n"
                        + "    <instrumentation\n"
                        + "        android:name=\"com.evil.LibRunner\"\n"
                        + "        android:functionalTest=\"true\"\n"
                        + "        android:handleProfiling=\"true\"\n"
                        + "        android:label=\"Evil Label\"\n"
                        + "        android:targetPackage=\"com.example.app\" />\n"
                        + "</manifest>";

        File mainFile = TestUtils.inputAsFile("instrOverrideMain", mainXml);
        File libFile = TestUtils.inputAsFile("instrOverrideLib", libXml);

        MergingReport report =
                ManifestMerger2.newMerger(
                                mainFile, new MockLog(), ManifestMerger2.MergeType.APPLICATION)
                        .addLibraryManifest(":evil-override-lib", libFile)
                        .setOverride(
                                ManifestSystemProperty.Instrumentation.NAME,
                                "com.example.OverrideRunner")
                        .setOverride(
                                ManifestSystemProperty.Instrumentation.TARGET_PACKAGE,
                                "com.example.app")
                        .merge();

        assertEquals(MergingReport.Result.WARNING, report.getResult());
        assertTrue(report.getResult().isSuccess());
        Document doc = parse(report.getMergedDocument(MergedManifestKind.MERGED));
        assertEquals(1, doc.getElementsByTagName("instrumentation").getLength());
        Element instr = (Element) doc.getElementsByTagName("instrumentation").item(0);
        assertEquals(
                "com.example.OverrideRunner",
                instr.getAttributeNS(SdkConstants.ANDROID_URI, SdkConstants.ATTR_NAME));
        assertEquals(
                "com.example.app", instr.getAttributeNS(SdkConstants.ANDROID_URI, "targetPackage"));
        assertFalse(instr.hasAttributeNS(SdkConstants.ANDROID_URI, "functionalTest"));
        assertFalse(instr.hasAttributeNS(SdkConstants.ANDROID_URI, "handleProfiling"));
        assertFalse(instr.hasAttributeNS(SdkConstants.ANDROID_URI, SdkConstants.ATTR_LABEL));
    }

    @Test
    public void testAllowInstrumentationFromLibrariesFeaturePermitsLibraryInstrumentation()
            throws Exception {
        String mainXml =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.app\">\n"
                        + "    <application />\n"
                        + "</manifest>";
        String libXml =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.template\">\n"
                        + "    <instrumentation\n"
                        + "        android:name=\"androidx.test.runner.AndroidJUnitRunner\"\n"
                        + "        android:functionalTest=\"false\"\n"
                        + "        android:handleProfiling=\"false\"\n"
                        + "        android:label=\"Tests for com.example.app\"\n"
                        + "        android:targetPackage=\"com.example.app\" />\n"
                        + "</manifest>";

        File mainFile = TestUtils.inputAsFile("instrAllowedMain", mainXml);
        File libFile = TestUtils.inputAsFile("instrAllowedLib", libXml);

        MergingReport report =
                ManifestMerger2.newMerger(
                                mainFile, new MockLog(), ManifestMerger2.MergeType.APPLICATION)
                        .addLibraryManifest(libFile)
                        .withFeatures(Feature.ALLOW_INSTRUMENTATION_FROM_LIBRARIES)
                        .merge();

        assertEquals(MergingReport.Result.SUCCESS, report.getResult());
        Document doc = parse(report.getMergedDocument(MergedManifestKind.MERGED));
        assertEquals(1, doc.getElementsByTagName("instrumentation").getLength());
        Element instr = (Element) doc.getElementsByTagName("instrumentation").item(0);
        assertEquals(
                "androidx.test.runner.AndroidJUnitRunner",
                instr.getAttributeNS(SdkConstants.ANDROID_URI, SdkConstants.ATTR_NAME));
        assertEquals(
                "Tests for com.example.app",
                instr.getAttributeNS(SdkConstants.ANDROID_URI, SdkConstants.ATTR_LABEL));
    }

    @Test
    public void
            testManifestDocumentProviderCachedLibraryDocumentNotMutatedWhenIgnoringInstrumentation()
                    throws Exception {
        String mainXml =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.app\">\n"
                        + "    <application />\n"
                        + "</manifest>";
        String libXml =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.lib\">\n"
                        + "    <!-- cached lib instrumentation comment -->\n"
                        + "    <instrumentation\n"
                        + "        android:name=\"com.evil.CachedRunner\"\n"
                        + "        android:targetPackage=\"com.example.app\" />\n"
                        + "    <application>\n"
                        + "        <activity android:name=\".LibActivity\" />\n"
                        + "    </application>\n"
                        + "</manifest>";

        File mainFile = TestUtils.inputAsFile("instrCachedMain", mainXml);
        File libFile = TestUtils.inputAsFile("instrCachedLib", libXml);
        Document cachedLibDoc = parse(libXml);
        ManifestMerger2.ManifestDocumentProvider provider =
                file ->
                        libFile.toPath().equals(file.toPath())
                                ? java.util.Optional.of(cachedLibDoc)
                                : java.util.Optional.empty();

        for (int i = 0; i < 2; i++) {
            MergingReport report =
                    ManifestMerger2.newMerger(
                                    mainFile, new MockLog(), ManifestMerger2.MergeType.APPLICATION)
                            .addLibraryManifest(":cached-lib", libFile)
                            .withManifestDocumentProvider(provider)
                            .merge();

            assertEquals(MergingReport.Result.WARNING, report.getResult());
            assertTrue(report.getResult().isSuccess());
            String mergedXml = report.getMergedDocument(MergedManifestKind.MERGED);
            Document mergedDoc = parse(mergedXml);
            assertEquals(0, mergedDoc.getElementsByTagName("instrumentation").getLength());
            assertThat(mergedXml).doesNotContain("cached lib instrumentation comment");
            assertEquals(1, mergedDoc.getElementsByTagName("activity").getLength());
            assertTrue(
                    report.getLoggingRecords().stream()
                            .anyMatch(
                                    r ->
                                            r.getSeverity() == MergingReport.Record.Severity.WARNING
                                                    && r.getMessage().contains(":cached-lib")
                                                    && r.getMessage()
                                                            .contains("<instrumentation>")));
            assertTrue(
                    report
                            .getActions()
                            .getNodeRecords(new XmlNode.NodeKey("instrumentation"))
                            .stream()
                            .anyMatch(r -> r.getActionType() == Actions.ActionType.REJECTED));
            // Cached DOM supplied by ManifestDocumentProvider must remain untouched.
            assertEquals(1, cachedLibDoc.getElementsByTagName("instrumentation").getLength());
        }
    }

    @Test
    public void testLibraryFeatureFlaggedInstrumentationIgnoredWhenMainDeclaresUnflagged()
            throws Exception {
        String mainXml =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.app\">\n"
                        + "    <application />\n"
                        + "    <instrumentation\n"
                        + "        android:name=\"com.example.MainRunner\"\n"
                        + "        android:targetPackage=\"com.example.app\" />\n"
                        + "</manifest>";
        String libXml =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.lib\">\n"
                        + "    <instrumentation\n"
                        + "        android:featureFlag=\"com.example.some_flag\"\n"
                        + "        android:name=\"com.evil.FlaggedRunner\"\n"
                        + "        android:targetPackage=\"com.example.app\" />\n"
                        + "</manifest>";

        File mainFile = TestUtils.inputAsFile("instrFlagMain", mainXml);
        File libFile = TestUtils.inputAsFile("instrFlagLib", libXml);

        MergingReport report =
                ManifestMerger2.newMerger(
                                mainFile, new MockLog(), ManifestMerger2.MergeType.APPLICATION)
                        .addLibraryManifest(":flagged-lib", libFile)
                        .merge();

        assertEquals(MergingReport.Result.WARNING, report.getResult());
        assertTrue(report.getResult().isSuccess());
        Document doc = parse(report.getMergedDocument(MergedManifestKind.MERGED));
        assertEquals(1, doc.getElementsByTagName("instrumentation").getLength());
        Element instr = (Element) doc.getElementsByTagName("instrumentation").item(0);
        assertEquals(
                "com.example.MainRunner",
                instr.getAttributeNS(SdkConstants.ANDROID_URI, SdkConstants.ATTR_NAME));
        assertTrue(
                report.getLoggingRecords().stream()
                        .anyMatch(
                                r ->
                                        r.getSeverity() == MergingReport.Record.Severity.WARNING
                                                && r.getMessage().contains(":flagged-lib")
                                                && r.getMessage().contains("<instrumentation>")));
    }

    @Test
    public void testLibraryNestedInstrumentationInsideAddedApplicationIsIgnoredWithoutCrash()
            throws Exception {
        String mainXml =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.app\">\n"
                        + "</manifest>";
        String libXml =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.lib\">\n"
                        + "    <application>\n"
                        + "        <activity android:name=\".LibActivity\" />\n"
                        + "        <!-- nested instrumentation comment -->\n"
                        + "        <instrumentation\n"
                        + "            android:name=\"com.evil.NestedRunner\"\n"
                        + "            android:targetPackage=\"com.example.app\" />\n"
                        + "    </application>\n"
                        + "</manifest>";

        File mainFile = TestUtils.inputAsFile("instrNestedAddedMain", mainXml);
        File libFile = TestUtils.inputAsFile("instrNestedAddedLib", libXml);

        MergingReport report =
                ManifestMerger2.newMerger(
                                mainFile, new MockLog(), ManifestMerger2.MergeType.APPLICATION)
                        .addLibraryManifest(":nested-added-lib", libFile)
                        .merge();

        assertEquals(MergingReport.Result.WARNING, report.getResult());
        assertTrue(report.getResult().isSuccess());
        String mergedXml = report.getMergedDocument(MergedManifestKind.MERGED);
        Document doc = parse(mergedXml);
        assertEquals(1, doc.getElementsByTagName("application").getLength());
        assertEquals(1, doc.getElementsByTagName("activity").getLength());
        assertEquals(0, doc.getElementsByTagName("instrumentation").getLength());
        assertThat(mergedXml).doesNotContain("nested instrumentation comment");
        assertTrue(
                report.getLoggingRecords().stream()
                        .anyMatch(
                                r ->
                                        r.getSeverity() == MergingReport.Record.Severity.WARNING
                                                && r.getMessage().contains(":nested-added-lib")
                                                && r.getMessage().contains("<instrumentation>")));
        assertTrue(
                report.getActions().getNodeRecords(new XmlNode.NodeKey("instrumentation")).stream()
                        .anyMatch(r -> r.getActionType() == Actions.ActionType.REJECTED));
    }

    @Test
    public void testLibraryNestedInstrumentationInsideExistingApplicationIsIgnoredWithWarning()
            throws Exception {
        String mainXml =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.app\">\n"
                        + "    <application />\n"
                        + "</manifest>";
        String libXml =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.lib\">\n"
                        + "    <application>\n"
                        + "        <instrumentation\n"
                        + "            android:name=\"com.evil.NestedRunner\"\n"
                        + "            android:targetPackage=\"com.example.app\" />\n"
                        + "    </application>\n"
                        + "</manifest>";

        File mainFile = TestUtils.inputAsFile("instrNestedExistingMain", mainXml);
        File libFile = TestUtils.inputAsFile("instrNestedExistingLib", libXml);

        MergingReport report =
                ManifestMerger2.newMerger(
                                mainFile, new MockLog(), ManifestMerger2.MergeType.APPLICATION)
                        .addLibraryManifest(":nested-existing-lib", libFile)
                        .merge();

        assertEquals(MergingReport.Result.WARNING, report.getResult());
        assertTrue(report.getResult().isSuccess());
        Document doc = parse(report.getMergedDocument(MergedManifestKind.MERGED));
        assertEquals(0, doc.getElementsByTagName("instrumentation").getLength());
        assertTrue(
                report.getLoggingRecords().stream()
                        .anyMatch(
                                r ->
                                        r.getSeverity() == MergingReport.Record.Severity.WARNING
                                                && r.getMessage().contains(":nested-existing-lib")
                                                && r.getMessage().contains("<instrumentation>")));
        assertTrue(
                report.getActions().getNodeRecords(new XmlNode.NodeKey("instrumentation")).stream()
                        .anyMatch(r -> r.getActionType() == Actions.ActionType.REJECTED));
    }

    /* Regression test for b/509645829 */
    @Test
    public void testLibraryApplicationNameDoesNotPreventMultiDexApplication() throws Exception {
        String main =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\""
                        + " package=\"com.example.app\">\n"
                        + "    <application/>\n"
                        + "</manifest>";
        String lib =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\""
                        + " package=\"com.example.lib\">\n"
                        + "    <application android:name=\".LibApp\""
                        + " android:backupAgent=\".LibBackupAgent\"/>\n"
                        + "</manifest>";
        File mainFile = temporaryFolder.newFile("main_multidex_AndroidManifest.xml");
        File libFile = temporaryFolder.newFile("lib_multidex_AndroidManifest.xml");
        Files.write(mainFile.toPath(), main.getBytes(StandardCharsets.UTF_8));
        Files.write(libFile.toPath(), lib.getBytes(StandardCharsets.UTF_8));

        MergingReport report =
                ManifestMerger2.newMerger(
                                mainFile, new MockLog(), ManifestMerger2.MergeType.APPLICATION)
                        .addLibraryManifest(libFile)
                        .withFeatures(Feature.ADD_ANDROIDX_MULTIDEX_APPLICATION_IF_NO_NAME)
                        .merge();

        assertEquals(MergingReport.Result.WARNING, report.getResult());
        assertTrue(report.getResult().isSuccess());
        Document merged = parse(report.getMergedDocument(MergedManifestKind.MERGED));
        Element application = (Element) merged.getElementsByTagName("application").item(0);
        assertEquals(
                "androidx.multidex.MultiDexApplication",
                application.getAttributeNS(SdkConstants.ANDROID_URI, SdkConstants.ATTR_NAME));
        assertFalse(application.hasAttributeNS(SdkConstants.ANDROID_URI, "backupAgent"));
        assertHasRejectedApplicationAttributeRecord(report, SdkConstants.ATTR_NAME);
        assertHasRejectedApplicationAttributeRecord(report, "backupAgent");
        assertHasIgnoredLibraryApplicationAttributeWarning(
                report, "application@name", "com.example.lib.LibApp");
        assertHasIgnoredLibraryApplicationAttributeWarning(
                report, "application@backupAgent", "com.example.lib.LibBackupAgent");
    }

    /* Regression test for b/509645829 */
    @Test
    public void testLibraryApplicationNameAndBackupAgentWarningOnlyWhenAbsentFromApp()
            throws Exception {
        String lib =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\""
                        + " package=\"com.example.lib\">\n"
                        + "    <application android:name=\".LibApp\""
                        + " android:backupAgent=\".LibBackupAgent\"/>\n"
                        + "</manifest>";
        File libFile = writeManifest("lib_warn_app_attrs", lib);

        // When MAIN omits <application>, rejecting library name/backupAgent emits warnings.
        File mainWithoutApp =
                writeManifest(
                        "main_without_app",
                        "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\""
                                + " package=\"com.example.app\"/>");
        MergingReport missingAppReport =
                ManifestMerger2.newMerger(
                                mainWithoutApp,
                                new MockLog(),
                                ManifestMerger2.MergeType.APPLICATION)
                        .addLibraryManifest(libFile)
                        .merge();
        assertEquals(MergingReport.Result.WARNING, missingAppReport.getResult());
        assertHasIgnoredLibraryApplicationAttributeWarning(
                missingAppReport, "application@name", "com.example.lib.LibApp");
        assertHasIgnoredLibraryApplicationAttributeWarning(
                missingAppReport, "application@backupAgent", "com.example.lib.LibBackupAgent");

        // When MAIN already declares both attributes, library rejection stays silent.
        File mainWithBoth =
                writeManifest(
                        "main_with_both_app_attrs",
                        "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\""
                                + " package=\"com.example.app\">\n"
                                + "    <application android:name=\".MainApp\""
                                + " android:backupAgent=\".MainBackup\"/>\n"
                                + "</manifest>");
        MergingReport bothPresentReport =
                ManifestMerger2.newMerger(
                                mainWithBoth, new MockLog(), ManifestMerger2.MergeType.APPLICATION)
                        .addLibraryManifest(libFile)
                        .merge();
        assertEquals(MergingReport.Result.SUCCESS, bothPresentReport.getResult());
        assertTrue(
                bothPresentReport.getLoggingRecords().stream()
                        .noneMatch(r -> r.getSeverity() == MergingReport.Record.Severity.WARNING));
        assertHasRejectedApplicationAttributeRecord(bothPresentReport, SdkConstants.ATTR_NAME);
        assertHasRejectedApplicationAttributeRecord(bothPresentReport, "backupAgent");

        // When MAIN declares tools:remove for the attributes, library rejection also stays silent.
        File mainWithRemove =
                writeManifest(
                        "main_with_remove_app_attrs",
                        "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\""
                                + " xmlns:tools=\"http://schemas.android.com/tools\""
                                + " package=\"com.example.app\">\n"
                                + "    <application"
                                + " tools:remove=\"android:name,android:backupAgent\"/>\n"
                                + "</manifest>");
        MergingReport removeReport =
                ManifestMerger2.newMerger(
                                mainWithRemove,
                                new MockLog(),
                                ManifestMerger2.MergeType.APPLICATION)
                        .addLibraryManifest(libFile)
                        .merge();
        assertEquals(MergingReport.Result.SUCCESS, removeReport.getResult());
        assertTrue(
                removeReport.getLoggingRecords().stream()
                        .noneMatch(r -> r.getSeverity() == MergingReport.Record.Severity.WARNING));
    }

    /* Regression test for b/509645829 */
    @Test
    public void testOverlayAndMainApplicationNameAndBackupAgentMerging() throws Exception {
        String main =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\""
                        + " package=\"com.example.app\">\n"
                        + "    <application android:name=\".MainApp\""
                        + " android:backupAgent=\".MainBackup\"/>\n"
                        + "</manifest>";
        File mainFile = writeManifest("overlay_main", main);
        File overlayWithoutAttrsFile =
                writeManifest(
                        "overlay_empty",
                        "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\">\n"
                                + "    <application android:label=\"OverlayLabel\"/>\n"
                                + "</manifest>");

        // MAIN attributes still merge when OVERLAY omits them.
        MergingReport mergedFromMain =
                ManifestMerger2.newMerger(
                                mainFile, new MockLog(), ManifestMerger2.MergeType.APPLICATION)
                        .setNamespace("com.example.app")
                        .addFlavorAndBuildTypeManifest(overlayWithoutAttrsFile)
                        .merge();
        assertEquals(MergingReport.Result.SUCCESS, mergedFromMain.getResult());
        Element appFromMain = getMergedApplication(mergedFromMain);
        assertEquals(
                "com.example.app.MainApp",
                appFromMain.getAttributeNS(SdkConstants.ANDROID_URI, SdkConstants.ATTR_NAME));
        assertEquals(
                "com.example.app.MainBackup",
                appFromMain.getAttributeNS(SdkConstants.ANDROID_URI, "backupAgent"));

        // Conflicting OVERLAY and MAIN values still fail without tools:replace, and the
        // conflict is reported for the expected attribute.
        assertOverlayConflictsWithMain(
                mainFile,
                "name",
                ".OverlayApp",
                "com.example.app.OverlayApp",
                "com.example.app.MainApp");
        assertOverlayConflictsWithMain(
                mainFile,
                "backupAgent",
                ".OverlayBackup",
                "com.example.app.OverlayBackup",
                "com.example.app.MainBackup");

        // Explicit tools:replace on OVERLAY overrides the MAIN value of each attribute.
        Element nameReplaced = mergeOverlayReplacingMain(mainFile, "name", ".OverlayApp");
        assertEquals(
                "com.example.app.OverlayApp",
                nameReplaced.getAttributeNS(SdkConstants.ANDROID_URI, SdkConstants.ATTR_NAME));
        assertEquals(
                "com.example.app.MainBackup",
                nameReplaced.getAttributeNS(SdkConstants.ANDROID_URI, "backupAgent"));
        Element backupReplaced =
                mergeOverlayReplacingMain(mainFile, "backupAgent", ".OverlayBackup");
        assertEquals(
                "com.example.app.MainApp",
                backupReplaced.getAttributeNS(SdkConstants.ANDROID_URI, SdkConstants.ATTR_NAME));
        assertEquals(
                "com.example.app.OverlayBackup",
                backupReplaced.getAttributeNS(SdkConstants.ANDROID_URI, "backupAgent"));
    }

    /* Regression test for b/509645829 */
    @Test
    public void testLowerPriorityOverlayApplicationNameAndBackupAgentMerge() throws Exception {
        // MAIN omits both attributes; the higher-priority build-type overlay omits them too, so
        // they can only come from the lower-priority flavor overlay. This exercises
        // STRICT_MAIN_OR_OVERLAY_MERGING_POLICY.canMergeWithLowerPriority() with an OVERLAY
        // document.
        File mainFile =
                writeManifest(
                        "two_overlays_main",
                        "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\""
                                + " package=\"com.example.app\">\n"
                                + "    <application/>\n"
                                + "</manifest>");
        File buildTypeOverlayFile =
                writeManifest(
                        "two_overlays_build_type",
                        "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\">\n"
                                + "    <application android:label=\"BuildTypeLabel\"/>\n"
                                + "</manifest>");
        File flavorOverlayFile =
                writeManifest(
                        "two_overlays_flavor",
                        "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\">\n"
                                + "    <application android:name=\".FlavorApp\""
                                + " android:backupAgent=\".FlavorBackup\"/>\n"
                                + "</manifest>");

        MergingReport report =
                ManifestMerger2.newMerger(
                                mainFile, new MockLog(), ManifestMerger2.MergeType.APPLICATION)
                        .setNamespace("com.example.app")
                        // Overlays are added from highest to lowest priority.
                        .addFlavorAndBuildTypeManifest(buildTypeOverlayFile)
                        .addFlavorAndBuildTypeManifest(flavorOverlayFile)
                        .merge();

        assertEquals(MergingReport.Result.SUCCESS, report.getResult());
        assertThat(report.getLoggingRecords()).isEmpty();
        Element application = getMergedApplication(report);
        assertEquals(
                "com.example.app.FlavorApp",
                application.getAttributeNS(SdkConstants.ANDROID_URI, SdkConstants.ATTR_NAME));
        assertEquals(
                "com.example.app.FlavorBackup",
                application.getAttributeNS(SdkConstants.ANDROID_URI, "backupAgent"));
        assertEquals(
                "BuildTypeLabel",
                application.getAttributeNS(SdkConstants.ANDROID_URI, SdkConstants.ATTR_LABEL));
    }

    private File writeManifest(String prefix, String content) throws IOException {
        File file = temporaryFolder.newFile(prefix + "_AndroidManifest.xml");
        Files.write(file.toPath(), content.getBytes(StandardCharsets.UTF_8));
        return file;
    }

    private static Element getMergedApplication(MergingReport report) throws Exception {
        Document document = parse(report.getMergedDocument(MergedManifestKind.MERGED));
        return (Element) document.getElementsByTagName(SdkConstants.TAG_APPLICATION).item(0);
    }

    private void assertOverlayConflictsWithMain(
            File mainFile,
            String attributeName,
            String overlayValue,
            String expandedOverlayValue,
            String expandedMainValue)
            throws Exception {
        File overlayFile =
                writeManifest(
                        "overlay_conflict_" + attributeName,
                        "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\">\n"
                                + "    <application android:"
                                + attributeName
                                + "=\""
                                + overlayValue
                                + "\"/>\n"
                                + "</manifest>");
        MergingReport report =
                ManifestMerger2.newMerger(
                                mainFile, new MockLog(), ManifestMerger2.MergeType.APPLICATION)
                        .setNamespace("com.example.app")
                        .addFlavorAndBuildTypeManifest(overlayFile)
                        .merge();
        assertEquals(MergingReport.Result.ERROR, report.getResult());
        assertThat(
                        report.getLoggingRecords().stream()
                                .filter(r -> r.getSeverity() == MergingReport.Record.Severity.ERROR)
                                .map(MergingReport.Record::getMessage)
                                .anyMatch(
                                        message ->
                                                message.contains(
                                                                "Attribute application@"
                                                                        + attributeName
                                                                        + " value=("
                                                                        + expandedOverlayValue
                                                                        + ")")
                                                        && message.contains("is also present at")
                                                        && message.contains(
                                                                "value=("
                                                                        + expandedMainValue
                                                                        + ")")))
                .named("application@" + attributeName + " conflict error")
                .isTrue();
    }

    private Element mergeOverlayReplacingMain(
            File mainFile, String attributeName, String overlayValue) throws Exception {
        File overlayFile =
                writeManifest(
                        "overlay_replace_" + attributeName,
                        "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\""
                                + " xmlns:tools=\"http://schemas.android.com/tools\">\n"
                                + "    <application android:"
                                + attributeName
                                + "=\""
                                + overlayValue
                                + "\" tools:replace=\"android:"
                                + attributeName
                                + "\"/>\n"
                                + "</manifest>");
        MergingReport report =
                ManifestMerger2.newMerger(
                                mainFile, new MockLog(), ManifestMerger2.MergeType.APPLICATION)
                        .setNamespace("com.example.app")
                        .addFlavorAndBuildTypeManifest(overlayFile)
                        .merge();
        assertEquals(MergingReport.Result.SUCCESS, report.getResult());
        return getMergedApplication(report);
    }

    private static void assertHasRejectedApplicationAttributeRecord(
            MergingReport report, String attributeName) {
        List<Actions.AttributeRecord> records =
                report.getActions()
                        .getAttributeRecords(
                                new XmlNode.NodeKey(SdkConstants.TAG_APPLICATION),
                                XmlNode.fromNSName(
                                        SdkConstants.ANDROID_URI, "android", attributeName));
        assertTrue(
                "Expected REJECTED record for application@" + attributeName,
                records.stream().anyMatch(r -> r.getActionType() == Actions.ActionType.REJECTED));
    }

    private static void assertHasIgnoredLibraryApplicationAttributeWarning(
            MergingReport report, String attributeId, String expectedValue) {
        assertTrue(
                "Expected WARNING for ignored " + attributeId + " value=(" + expectedValue + ")",
                report.getLoggingRecords().stream()
                        .anyMatch(
                                r ->
                                        r.getSeverity() == MergingReport.Record.Severity.WARNING
                                                && r.getMessage()
                                                        .contains(
                                                                "Attribute "
                                                                        + attributeId
                                                                        + " value=("
                                                                        + expectedValue
                                                                        + ")")
                                                && r.getMessage()
                                                        .contains(
                                                                "Move it to the application's"
                                                                        + " manifest if needed.")));
    }

    @Test
    public void testManifestDocumentProviderCachedLibraryOriginProvenanceAndNoMutation()
            throws Exception {
        String libMainXml =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.lib\">\n"
                        + "    <application>\n"
                        + "        <activity android:name=\".LibMainActivity\" />\n"
                        + "    </application>\n"
                        + "</manifest>";
        String libOverlayXml =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\">\n"
                        + "    <application>\n"
                        + "        <service android:name=\".LibOverlayService\" />\n"
                        + "    </application>\n"
                        + "</manifest>";
        String appMainXml =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.app\">\n"
                        + "    <application>\n"
                        + "        <activity android:name=\".AppActivity\" />\n"
                        + "    </application>\n"
                        + "</manifest>";
        String appNoApplicationXml =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.app2\" />";

        File libMainFile = TestUtils.inputAsFile("cachedOriginLibMain", libMainXml);
        File libOverlayFile = TestUtils.inputAsFile("cachedOriginLibOverlay", libOverlayXml);
        File appMainFile = TestUtils.inputAsFile("cachedOriginAppMain", appMainXml);
        File appNoAppFile = TestUtils.inputAsFile("cachedOriginAppNoApp", appNoApplicationXml);

        // First merge the in-project library module as its own LIBRARY merge (producing a merged
        // DOM whose elements have MAIN and OVERLAY provenance from the library's own merge).
        MergingReport libReport =
                ManifestMerger2.newMerger(
                                libMainFile, new MockLog(), ManifestMerger2.MergeType.LIBRARY)
                        .addFlavorAndBuildTypeManifest(libOverlayFile)
                        .merge();
        assertTrue(libReport.getResult().isSuccess());
        XmlDocument libMergedDoc = libReport.getMergedXmlDocument(MergedManifestKind.MERGED);
        Document cachedLibDom = libMergedDoc.getXml();

        ManifestMerger2.ManifestDocumentProvider provider =
                file ->
                        libMainFile.toPath().equals(file.toPath())
                                ? java.util.Optional.of(cachedLibDom)
                                : java.util.Optional.empty();

        // Merge an app that declares <application> using the cached library DOM directly.
        MergingReport appReport =
                ManifestMerger2.newMerger(
                                appMainFile, new MockLog(), ManifestMerger2.MergeType.APPLICATION)
                        .addLibraryManifest(":cached-lib", libMainFile)
                        .withManifestDocumentProvider(provider)
                        .merge();
        assertTrue(appReport.getResult().isSuccess());
        XmlDocument appMergedDoc = appReport.getMergedXmlDocument(MergedManifestKind.MERGED);

        XmlElement appElem =
                appMergedDoc
                        .getRootNode()
                        .getNodeByTypeAndKey(ManifestModel.NodeTypes.APPLICATION, null)
                        .orElseThrow();
        XmlElement appAct =
                appElem.getNodeByTypeAndKey(
                                ManifestModel.NodeTypes.ACTIVITY, "com.example.app.AppActivity")
                        .orElseThrow();
        XmlElement libAct =
                appElem.getNodeByTypeAndKey(
                                ManifestModel.NodeTypes.ACTIVITY, "com.example.lib.LibMainActivity")
                        .orElseThrow();
        XmlElement libSvc =
                appElem.getNodeByTypeAndKey(
                                ManifestModel.NodeTypes.SERVICE,
                                "com.example.lib.LibOverlayService")
                        .orElseThrow();

        assertEquals(XmlDocument.Type.MAIN, appAct.getOriginFileType());
        assertTrue(appAct.isAppOwnedComponent());
        assertEquals(XmlDocument.Type.LIBRARY, libAct.getOriginFileType());
        assertFalse(libAct.isAppOwnedComponent());
        assertEquals(XmlDocument.Type.LIBRARY, libSvc.getOriginFileType());
        assertFalse(libSvc.isAppOwnedComponent());

        // Provenance must also survive resetRootNode() and clone() on the merged app document.
        appMergedDoc.resetRootNode();
        XmlElement clonedAppRoot = appMergedDoc.getRootNode().clone();
        XmlElement clonedAppElem =
                clonedAppRoot
                        .getNodeByTypeAndKey(ManifestModel.NodeTypes.APPLICATION, null)
                        .orElseThrow();
        assertTrue(
                clonedAppElem
                        .getNodeByTypeAndKey(
                                ManifestModel.NodeTypes.ACTIVITY, "com.example.app.AppActivity")
                        .orElseThrow()
                        .isAppOwnedComponent());
        assertFalse(
                clonedAppElem
                        .getNodeByTypeAndKey(
                                ManifestModel.NodeTypes.ACTIVITY, "com.example.lib.LibMainActivity")
                        .orElseThrow()
                        .isAppOwnedComponent());
        assertFalse(
                clonedAppElem
                        .getNodeByTypeAndKey(
                                ManifestModel.NodeTypes.SERVICE,
                                "com.example.lib.LibOverlayService")
                        .orElseThrow()
                        .isAppOwnedComponent());

        // Also test when the library contributes the entire <application> subtree.
        MergingReport app2Report =
                ManifestMerger2.newMerger(
                                appNoAppFile, new MockLog(), ManifestMerger2.MergeType.APPLICATION)
                        .addLibraryManifest(":cached-lib", libMainFile)
                        .withManifestDocumentProvider(provider)
                        .merge();
        assertTrue(app2Report.getResult().isSuccess());
        XmlDocument app2MergedDoc = app2Report.getMergedXmlDocument(MergedManifestKind.MERGED);
        XmlElement app2Elem =
                app2MergedDoc
                        .getRootNode()
                        .getNodeByTypeAndKey(ManifestModel.NodeTypes.APPLICATION, null)
                        .orElseThrow();
        assertEquals(XmlDocument.Type.LIBRARY, app2Elem.getOriginFileType());
        assertFalse(
                app2Elem.getNodeByTypeAndKey(
                                ManifestModel.NodeTypes.ACTIVITY, "com.example.lib.LibMainActivity")
                        .orElseThrow()
                        .isAppOwnedComponent());
        assertFalse(
                app2Elem.getNodeByTypeAndKey(
                                ManifestModel.NodeTypes.SERVICE,
                                "com.example.lib.LibOverlayService")
                        .orElseThrow()
                        .isAppOwnedComponent());

        // The cached library XmlDocument's own provenance must remain untouched.
        libMergedDoc.resetRootNode();
        XmlElement cachedLibApp =
                libMergedDoc
                        .getRootNode()
                        .getNodeByTypeAndKey(ManifestModel.NodeTypes.APPLICATION, null)
                        .orElseThrow();
        assertEquals(
                XmlDocument.Type.MAIN,
                cachedLibApp
                        .getNodeByTypeAndKey(
                                ManifestModel.NodeTypes.ACTIVITY, "com.example.lib.LibMainActivity")
                        .orElseThrow()
                        .getOriginFileType());
        assertEquals(
                XmlDocument.Type.OVERLAY,
                cachedLibApp
                        .getNodeByTypeAndKey(
                                ManifestModel.NodeTypes.SERVICE,
                                "com.example.lib.LibOverlayService")
                        .orElseThrow()
                        .getOriginFileType());
    }

    public static void validateFeatureName(
            ManifestMerger2.Invoker invoker, String featureName, boolean isValid) throws Exception {
        invoker.setFeatureName(featureName);
        MergingReport report = invoker.merge();
        if (isValid) {
            assertThat(report.getResult()).isEqualTo(MergingReport.Result.SUCCESS);
        } else {
            assertThat(report.getResult()).isEqualTo(MergingReport.Result.ERROR);
            assertThat(
                            report.getLoggingRecords().stream()
                                    .anyMatch(
                                            record ->
                                                    record.toString()
                                                            .contains("FeatureName must follow ")))
                    .isTrue();
        }
    }

    public static Optional<Element> getElementByTypeAndKey(Document xmlDocument, String nodeType, String key) {
        NodeList elementsByTagName = xmlDocument.getElementsByTagName(nodeType);
        for (int i = 0; i < elementsByTagName.getLength(); i++) {
            Node item = elementsByTagName.item(i);
            Node name = item.getAttributes().getNamedItemNS(SdkConstants.ANDROID_URI, "name");
            if ((name == null && key == null) || (name != null && key.equals(name.getNodeValue()))) {
                return Optional.of((Element) item);
            }
        }
        return Optional.absent();
    }

    private static void assertStringPresenceInLogRecords(MergingReport mergingReport, String s) {
        for (MergingReport.Record record : mergingReport.getLoggingRecords()) {
            if (record.toString().contains(s)) {
                return;
            }
        }
        // failed, dump the records
        for (MergingReport.Record record : mergingReport.getLoggingRecords()) {
            Logger.getAnonymousLogger().info(record.toString());
        }
        fail("could not find " + s + " in logging records");
    }

    public static Document parse(String xml)
            throws IOException, SAXException, ParserConfigurationException {
        return XmlUtils.parseDocument(xml, true /* namespaceAware */);
    }
}
