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

import static com.android.manifmerger.MergingReport.Record.Severity.ERROR;

import static org.junit.Assert.assertThrows;

import com.android.SdkConstants;
import com.android.ide.common.blame.SourceFile;
import com.android.sdklib.SdkVersionInfo;
import com.android.testutils.MockLog;
import com.android.utils.ILogger;

import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;

import junit.framework.TestCase;

import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.ErrorHandler;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;

import java.io.File;
import java.io.IOException;
import java.io.StringReader;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.logging.Logger;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

/** Tests for {@link XmlDocument} */
public class XmlDocumentTest extends TestCase {

    private final ManifestModel mModel = new ManifestModel();

    @Mock ILogger mLogger;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        MockitoAnnotations.initMocks(this);
    }

    public void testMergeableElementsIdentification()
            throws ParserConfigurationException, SAXException, IOException {
        String input = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <application android:label=\"@string/lib_name\" />\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" />\n"
                + "\n"
                + "</manifest>";

        XmlDocument xmlDocument =
                loadXmlDoc(
                        TestUtils.sourceFile(getClass(), "testMergeableElementsIdentification()"),
                        input);
        ImmutableList<XmlElement> mergeableElements = xmlDocument.getRootNode().getMergeableElements();
        assertEquals(2, mergeableElements.size());
    }

    public void testNamespaceEnabledElements()
            throws ParserConfigurationException, SAXException, IOException {
        String input = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <android:application android:label=\"@string/lib_name\" />\n"
                + "\n"
                + "    <android:activity android:name=\"activityOne\" />\n"
                + "\n"
                + "</manifest>";

        XmlDocument xmlDocument =
                loadXmlDoc(
                        TestUtils.sourceFile(getClass(), "testMergeableElementsIdentification()"),
                        input);
        ImmutableList<XmlElement> mergeableElements = xmlDocument.getRootNode().getMergeableElements();
        assertEquals(2, mergeableElements.size());
        assertEquals(ManifestModel.NodeTypes.APPLICATION, mergeableElements.get(0).getType());
        assertEquals(ManifestModel.NodeTypes.ACTIVITY, mergeableElements.get(1).getType());
    }

    public void testMultipleNamespaceEnabledElements()
            throws ParserConfigurationException, SAXException, IOException {
        String input = ""
                + "<android:manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    xmlns:acme=\"http://acme.org/schemas\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <android:application android:label=\"@string/lib_name\" \n"
                + "         tools:node=\"replace\" />\n"
                + "    <acme:custom-tag android:label=\"@string/lib_name\" />\n"
                + "    <acme:application acme:label=\"@string/lib_name\" />\n"
                + "\n"
                + "</android:manifest>";

        XmlDocument xmlDocument =
                loadXmlDoc(
                        TestUtils.sourceFile(getClass(), "testMergeableElementsIdentification()"),
                        input);
        ImmutableList<XmlElement> mergeableElements = xmlDocument.getRootNode().getMergeableElements();
        assertEquals(3, mergeableElements.size());
        assertEquals(ManifestModel.NodeTypes.APPLICATION, mergeableElements.get(0).getType());
        assertEquals(ManifestModel.NodeTypes.CUSTOM, mergeableElements.get(1).getType());
        assertEquals(ManifestModel.NodeTypes.APPLICATION, mergeableElements.get(2).getType());

    }

    public void testGetXmlNodeByTypeAndKey()
            throws ParserConfigurationException, SAXException, IOException {
        String input = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <application android:label=\"@string/lib_name\" />\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" />\n"
                + "\n"
                + "</manifest>";

        XmlDocument xmlDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "testGetXmlNodeByTypeAndKey()"), input);
        assertTrue(xmlDocument.getRootNode().getNodeByTypeAndKey(
                ManifestModel.NodeTypes.ACTIVITY, "com.example.lib3.activityOne").isPresent());
        assertFalse(xmlDocument.getRootNode().getNodeByTypeAndKey(
                ManifestModel.NodeTypes.ACTIVITY, "noName").isPresent());
    }

    public void testSimpleMerge()
            throws ParserConfigurationException, SAXException, IOException {
        String main = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <application android:label=\"@string/lib_name\" />\n"
                + "\n"
                + "</manifest>";
        String library = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" />\n"
                + "\n"
                + "</manifest>";

        XmlDocument mainDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "testSimpleMerge()"), main);
        XmlDocument libraryDocument =
                loadXmlLib(TestUtils.sourceFile(getClass(), "testSimpleMerge()"), library);
        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(mLogger);
        Optional<XmlDocument> mergedDocument =
                mainDocument.merge(libraryDocument, mergingReportBuilder, () -> {});

        assertTrue(mergedDocument.isPresent());
        Logger.getAnonymousLogger().info(mergedDocument.get().prettyPrint());
        assertTrue(mergedDocument.get().getRootNode().getNodeByTypeAndKey(
                ManifestModel.NodeTypes.APPLICATION, null).isPresent());
        Optional<XmlElement> activityOne = mergedDocument.get()
                .getRootNode().getNodeByTypeAndKey(ManifestModel.NodeTypes.ACTIVITY,
                        "com.example.lib3.activityOne");
        assertTrue(activityOne.isPresent());
    }

    public void testMergeCancellation()
            throws ParserConfigurationException, SAXException, IOException {
        String main =
                ""
                        + "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.lib3\">\n"
                        + "\n"
                        + "    <application android:label=\"@string/lib_name\" />\n"
                        + "\n"
                        + "</manifest>";
        String library =
                ""
                        + "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.lib3\">\n"
                        + "\n"
                        + "    <activity android:name=\"activityOne\" />\n"
                        + "\n"
                        + "</manifest>";

        XmlDocument mainDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "testMergeCancellation()"), main);
        XmlDocument libraryDocument =
                loadXmlLib(TestUtils.sourceFile(getClass(), "testMergeCancellation()"), library);
        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(mLogger);
        var exception =
                assertThrows(
                        RuntimeException.class,
                        () ->
                                mainDocument.merge(
                                        libraryDocument,
                                        mergingReportBuilder,
                                        () -> {
                                            throw new RuntimeException("process cancelled");
                                        }));

        assertEquals(exception.getMessage(), "process cancelled");
    }

    public void testDiff1()
            throws Exception {
        String main = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <application android:label=\"@string/lib_name\" />\n"
                + "\n"
                + "</manifest>";
        String library = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" />\n"
                + "\n"
                + "</manifest>";

        XmlDocument mainDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "testDiff1()"), main);
        XmlDocument libraryDocument =
                loadXmlLib(TestUtils.sourceFile(getClass(), "testDiff1()"), library);
        assertTrue(mainDocument.compareTo(libraryDocument).isPresent());
    }

    public void testDiff2()
            throws Exception {
        String main = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <application android:label=\"@string/lib_name\" />\n"
                + "    <activity android:name=\"activityOne\" />\n"
                + "\n"
                + "\n"
                + "</manifest>";
        String library = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" />\n"
                + "    <application android:label=\"@string/lib_name\" />\n"
                + "\n"
                + "</manifest>";

        XmlDocument mainDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "testDiff2()"), main);
        XmlDocument libraryDocument =
                loadXmlLib(TestUtils.sourceFile(getClass(), "testDiff2()"), library);
        assertFalse(mainDocument.compareTo(libraryDocument).isPresent());
    }

    public void testDiff3()
            throws Exception {
        String main = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <application android:label=\"@string/lib_name\" />\n"
                + "    <!-- some comment that should be ignored -->\n"
                + "    <activity android:name=\"activityOne\" />\n"
                + "\n"
                + "\n"
                + "</manifest>";
        String library = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <!-- some comment that should also be ignored -->\n"
                + "    <activity android:name=\"activityOne\" />\n"
                + "    <application android:label=\"@string/lib_name\" />\n"
                + "\n"
                + "</manifest>";

        XmlDocument mainDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "testDiff3()"), main);
        XmlDocument libraryDocument =
                loadXmlLib(TestUtils.sourceFile(getClass(), "testDiff3()"), library);
        assertFalse(mainDocument.compareTo(libraryDocument).isPresent());
    }

    public void testWriting() throws ParserConfigurationException, SAXException, IOException {
        String input = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
                + "<manifest xmlns:x=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:y=\"http://schemas.android.com/apk/res/android/tools\"\n"
                + "    package=\"com.example.lib3\" >\n"
                + "\n"
                + "    <application\n"
                + "        x:label=\"@string/lib_name\"\n"
                + "        y:node=\"replace\" />\n"
                + "\n"
                + "</manifest>";

        XmlDocument xmlDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "testWriting()"), input);
        assertEquals(input, xmlDocument.prettyPrint().replace(System.lineSeparator(), "\n"));
    }

    public void testCustomElements()
            throws ParserConfigurationException, SAXException, IOException {
        String main = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <fantasy android:name=\"fantasyOne\" \n"
                + "         no-ns-attribute=\"no-ns\" >\n"
                + "    </fantasy>\n"
                + "    <application android:label=\"@string/lib_name\" />\n"
                + "\n"
                + "</manifest>";
        String library = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:acme=\"http://acme.org/schemas\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" />\n"
                + "    <fantasy android:name=\"fantasyTwo\" \n"
                + "         no-ns-attribute=\"no-ns\" >\n"
                + "    </fantasy>\n"
                + "    <acme:another acme:name=\"anotherOne\" \n"
                + "         acme:ns-attribute=\"ns-value\" >\n"
                + "        <some-child acme:child-attr=\"foo\" /> \n"
                + "    </acme:another>\n"
                + "\n"
                + "</manifest>";

        XmlDocument mainDocument = loadXmlDoc(TestUtils.sourceFile(getClass(), "main"), main);
        XmlDocument libraryDocument =
                loadXmlLib(TestUtils.sourceFile(getClass(), "library"), library);
        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(mLogger);
        Optional<XmlDocument> mergedDocument =
                mainDocument.merge(libraryDocument, mergingReportBuilder, () -> {});

        assertTrue(mergedDocument.isPresent());
        XmlElement rootNode = mergedDocument.get().getRootNode();
        assertTrue(rootNode.getNodeByTypeAndKey(
                ManifestModel.NodeTypes.APPLICATION, null).isPresent());
        Optional<XmlElement> activityOne = rootNode
                .getNodeByTypeAndKey(ManifestModel.NodeTypes.ACTIVITY,
                        "com.example.lib3.activityOne");
        assertTrue(activityOne.isPresent());

        boolean foundFantasyOne = false;
        boolean foundFantasyTwo = false;
        boolean foundAnother = false;
        NodeList childNodes = rootNode.getXml().getChildNodes();
        for (int i =0; i < childNodes.getLength(); i++) {
            Node item = childNodes.item(i);
            if (item.getNodeName().equals("fantasy")) {
                String name = ((Element) item).getAttributeNS(SdkConstants.ANDROID_URI, "name");
                if (name.equals("fantasyOne"))
                    foundFantasyOne = true;
                if (name.equals("fantasyTwo"))
                    foundFantasyTwo = true;
            }
            if (item.getNodeName().equals("acme:another")) {
                foundAnother = true;
            }
        }
        assertTrue(foundAnother);
        assertTrue(foundFantasyOne);
        assertTrue(foundFantasyTwo);

        Element validated = validate(mergedDocument.get().prettyPrint());

        // make sure acme: namespace is defined.
        Node namedItem = validated.getAttributes().getNamedItem("xmlns:acme");
        assertEquals(namedItem.getNodeValue(), "http://acme.org/schemas");
    }

    public void testMultipleCustomElements()
            throws ParserConfigurationException, SAXException, IOException {
        String main = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <application android:label=\"@string/lib_name\" />\n"
                + "\n"
                + "</manifest>";
        String library = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:acme=\"http://acme.org/schemas\"\n"
                + "    xmlns:acme2=\"http://acme2.org/schemas\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" />\n"
                + "    <acme:another acme:name=\"anotherOne\" \n"
                + "         acme:ns-attribute=\"ns-value\" >\n"
                + "        <acme:some-child acme:child-attr=\"foo\" /> \n"
                + "    </acme:another>\n"
                + "    <acme:another2 acme:name=\"anotherOne\" \n"
                + "         acme:ns-attribute=\"ns-value\" >\n"
                + "        <acme:some-child acme:child-attr=\"foo\" /> \n"
                + "    </acme:another2>\n"
                + "    <acme2:another acme2:name=\"anotherOne\" \n"
                + "         acme2:ns-attribute=\"ns-value\" >\n"
                + "        <acme2:some-child acme2:child-attr=\"foo\" /> \n"
                + "    </acme2:another>\n"
                + "    <acme2:another2 acme2:name=\"anotherOne\" \n"
                + "         acme2:ns-attribute=\"ns-value\" >\n"
                + "        <acme2:some-child acme2:child-attr=\"foo\" /> \n"
                + "    </acme2:another2>\n"
                + "\n"
                + "</manifest>";

        XmlDocument mainDocument = loadXmlDoc(TestUtils.sourceFile(getClass(), "main"), main);
        XmlDocument libraryDocument =
                loadXmlLib(TestUtils.sourceFile(getClass(), "library"), library);
        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(mLogger);
        Optional<XmlDocument> mergedDocument =
                mainDocument.merge(libraryDocument, mergingReportBuilder, () -> {});

        assertTrue(mergedDocument.isPresent());
        XmlElement rootNode = mergedDocument.get().getRootNode();
        assertTrue(rootNode.getNodeByTypeAndKey(
                ManifestModel.NodeTypes.APPLICATION, null).isPresent());
        Optional<XmlElement> activityOne = rootNode
                .getNodeByTypeAndKey(ManifestModel.NodeTypes.ACTIVITY,
                        "com.example.lib3.activityOne");
        assertTrue(activityOne.isPresent());

        Element validated = validate(mergedDocument.get().prettyPrint());

        // make sure acme: and acme2: namespaces are defined.
        Node namedItem = validated.getAttributes().getNamedItem("xmlns:acme");
        assertEquals(namedItem.getNodeValue(), "http://acme.org/schemas");
        namedItem = validated.getAttributes().getNamedItem("xmlns:acme2");
        assertEquals(namedItem.getNodeValue(), "http://acme2.org/schemas");

        // check we have all the children we expected.
        int elementsNumber = 0;
        for (int i = 0; i < validated.getChildNodes().getLength(); i++) {
            Node item = validated.getChildNodes().item(i);
            if (item instanceof Element) {
                elementsNumber++;
            }
        }
        assertEquals(6, elementsNumber);
    }

    public void testIllegalLibraryVersionMerge()
            throws ParserConfigurationException, SAXException, IOException {
        String main = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <application android:label=\"@string/lib_name\" />\n"
                + "    <uses-sdk android:minSdkVersion=\"4\"/>\n"
                + "\n"
                + "</manifest>";
        String library = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:acme=\"http://acme.org/schemas\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" />\n"
                + "    <uses-sdk android:minSdkVersion=\"19\"/>\n"
                + "\n"
                + "</manifest>";

        XmlDocument mainDocument = loadXmlDoc(TestUtils.sourceFile(getClass(), "main"), main);
        XmlDocument libraryDocument =
                loadXmlLib(TestUtils.sourceFile(getClass(), "library"), library);
        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(mLogger);
        Optional<XmlDocument> mergedDocument =
                mainDocument.merge(libraryDocument, mergingReportBuilder, () -> {});

        assertFalse(mergedDocument.isPresent());
        MergingReport mergingReport = mergingReportBuilder.build();
        assertEquals(1, mergingReport.getLoggingRecords().size());
        assertTrue(mergingReport.getLoggingRecords().get(0).getSeverity() == ERROR);
        assertTrue(mergingReport.getLoggingRecords().get(0).toString().contains(
                "uses-sdk:minSdkVersion 4"));
    }

    public void testNoMergingNecessary()
            throws ParserConfigurationException, SAXException, IOException {
        String main = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <application android:label=\"@string/lib_name\" />\n"
                + "    <uses-sdk android:minSdkVersion=\"19\"/>\n"
                + "\n"
                + "</manifest>";
        String library = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:acme=\"http://acme.org/schemas\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" />\n"
                + "    <uses-sdk android:minSdkVersion=\"19\"/>\n"
                + "\n"
                + "</manifest>";

        XmlDocument mainDocument = loadXmlDoc(TestUtils.sourceFile(getClass(), "main"), main);
        XmlDocument libraryDocument =
                loadXmlLib(TestUtils.sourceFile(getClass(), "library"), library);
        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(mLogger);
        Optional<XmlDocument> mergedDocument =
                mainDocument.merge(libraryDocument, mergingReportBuilder, () -> {});

        assertTrue(mergedDocument.isPresent());
        XmlDocument xmlDocument = mergedDocument.get();
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.WRITE_EXTERNAL_STORAGE").isPresent());
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.READ_EXTERNAL_STORAGE").isPresent());
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.READ_PHONE_STATE").isPresent());
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.READ_CALL_LOG").isPresent());
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.WRITE_CALL_LOG").isPresent());
    }

    public void testNoUsesSdkPresence()
            throws ParserConfigurationException, SAXException, IOException {
        String main = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <application android:label=\"@string/lib_name\" />\n"
                + "\n"
                + "</manifest>";
        String library = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:acme=\"http://acme.org/schemas\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" />\n"
                + "\n"
                + "</manifest>";

        XmlDocument mainDocument = loadXmlDoc(TestUtils.sourceFile(getClass(), "main"), main);
        XmlDocument libraryDocument =
                loadXmlLib(TestUtils.sourceFile(getClass(), "library"), library);
        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(mLogger);
        Optional<XmlDocument> mergedDocument =
                mainDocument.merge(libraryDocument, mergingReportBuilder, () -> {});

        assertTrue(mergedDocument.isPresent());
        XmlDocument xmlDocument = mergedDocument.get();
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.WRITE_EXTERNAL_STORAGE").isPresent());
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.READ_EXTERNAL_STORAGE").isPresent());
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.READ_PHONE_STATE").isPresent());
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.READ_CALL_LOG").isPresent());
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.WRITE_CALL_LOG").isPresent());
    }

    public void testGlEsVersionFromFlavor()
            throws ParserConfigurationException, SAXException, IOException {
        String flavor = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <uses-feature\n"
                + "        android:name=\"android.hardware.camera\"\n"
                + "        android:glEsVersion=\"0x00020000\"\n"
                + "        android:required=\"true\" />"
                + "\n"
                + "    <application android:label=\"@string/lib_name\" />\n"
                + "\n"
                + "</manifest>";
        String main = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:acme=\"http://acme.org/schemas\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" />\n"
                + "\n"
                + "</manifest>";

        XmlDocument flavorDocument = loadXmlDoc(TestUtils.sourceFile(getClass(), "flavor"), flavor);
        XmlDocument mainDocument = loadXmlLib(TestUtils.sourceFile(getClass(), "main"), main);
        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(mLogger);
        Optional<XmlDocument> mergedDocument =
                flavorDocument.merge(mainDocument, mergingReportBuilder, () -> {});

        assertTrue(mergedDocument.isPresent());
        System.out.println(mergedDocument.get().prettyPrint());
        XmlDocument xmlDocument = mergedDocument.get();
        Optional<XmlElement> usesFeature = xmlDocument
                .getByTypeAndKey(ManifestModel.NodeTypes.USES_FEATURE,
                        "android.hardware.camera");
        assertTrue(usesFeature.isPresent());
        Optional<XmlAttribute> glEsVersion = usesFeature.get()
                .getAttribute(XmlNode.fromXmlName("android:glEsVersion"));
        assertTrue(glEsVersion.isPresent());
        assertEquals("0x00020000", glEsVersion.get().getValue());
    }


    public void testNoUsesSdkPresenceInMain()
            throws ParserConfigurationException, SAXException, IOException {
        String main = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <application android:label=\"@string/lib_name\" />\n"
                + "\n"
                + "</manifest>";
        String library = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:acme=\"http://acme.org/schemas\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" />\n"
                + "    <uses-sdk android:minSdkVersion=\"3\"/>\n"
                + "\n"
                + "</manifest>";

        XmlDocument mainDocument = loadXmlDoc(TestUtils.sourceFile(getClass(), "main"), main);
        XmlDocument libraryDocument =
                loadXmlLib(TestUtils.sourceFile(getClass(), "library"), library);
        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(mLogger);
        Optional<XmlDocument> mergedDocument =
                mainDocument.merge(libraryDocument, mergingReportBuilder, () -> {});

        assertFalse(mergedDocument.isPresent());
    }

    public void testNoUsesSdkPresenceInLibrary()
            throws ParserConfigurationException, SAXException, IOException {
        String main = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <application android:label=\"@string/lib_name\" />\n"
                + "    <uses-sdk android:minSdkVersion=\"3\"/>\n"
                + "\n"
                + "</manifest>";
        String library = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:acme=\"http://acme.org/schemas\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" />\n"
                + "\n"
                + "</manifest>";

        XmlDocument mainDocument = loadXmlDoc(TestUtils.sourceFile(getClass(), "main"), main);
        XmlDocument libraryDocument =
                loadXmlLib(TestUtils.sourceFile(getClass(), "library"), library);
        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(mLogger);
        Optional<XmlDocument> mergedDocument =
                mainDocument.merge(libraryDocument, mergingReportBuilder, () -> {});

        assertTrue(mergedDocument.isPresent());
        XmlDocument xmlDocument = mergedDocument.get();
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.WRITE_EXTERNAL_STORAGE").isPresent());
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.READ_EXTERNAL_STORAGE").isPresent());
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.READ_PHONE_STATE").isPresent());
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.READ_CALL_LOG").isPresent());
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.WRITE_CALL_LOG").isPresent());
    }

    public void testLibraryVersion3Merge()
            throws ParserConfigurationException, SAXException, IOException {
        String main = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <application android:label=\"@string/lib_name\" />\n"
                + "    <uses-sdk android:minSdkVersion=\"19\"/>\n"
                + "\n"
                + "</manifest>";
        String library = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:acme=\"http://acme.org/schemas\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" />\n"
                + "    <uses-sdk android:minSdkVersion=\"3\"/>\n"
                + "\n"
                + "</manifest>";

        XmlDocument mainDocument = loadXmlDoc(TestUtils.sourceFile(getClass(), "main"), main);
        XmlDocument libraryDocument =
                loadXmlLib(TestUtils.sourceFile(getClass(), "library"), library);
        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(mLogger);
        Optional<XmlDocument> mergedDocument =
                mainDocument.merge(libraryDocument, mergingReportBuilder, () -> {});

        assertTrue(mergedDocument.isPresent());
        XmlDocument xmlDocument = mergedDocument.get();
        assertTrue(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.WRITE_EXTERNAL_STORAGE").isPresent());
        assertTrue(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.READ_EXTERNAL_STORAGE").isPresent());
        assertTrue(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.READ_PHONE_STATE").isPresent());
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.READ_CALL_LOG").isPresent());
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.WRITE_CALL_LOG").isPresent());

        // check records.
        Actions actions = mergingReportBuilder.getActionRecorder().build();
        XmlElement xmlElement = xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.WRITE_EXTERNAL_STORAGE").get();
        ImmutableList<Actions.NodeRecord> nodeRecords =
                actions.getNodeRecords(XmlNode.NodeKey.fromXml(xmlElement.getXml(), mModel));
        assertEquals(1, nodeRecords.size());
        assertEquals(nodeRecords.iterator().next().mReason,
                "com.example.lib3 has a targetSdkVersion < 4");
    }

    public void testLibraryVersion3Merge_noImplicitPermissions()
      throws ParserConfigurationException, SAXException, IOException {
        String main = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <application android:label=\"@string/lib_name\" />\n"
                + "    <uses-sdk android:minSdkVersion=\"19\"/>\n"
                + "\n"
                + "</manifest>";
        String library = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:acme=\"http://acme.org/schemas\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" />\n"
                + "    <uses-sdk android:minSdkVersion=\"3\"/>\n"
                + "\n"
                + "</manifest>";

        XmlDocument mainDocument = loadXmlDoc(TestUtils.sourceFile(getClass(), "main"), main);
        XmlDocument libraryDocument =
                loadXmlLib(TestUtils.sourceFile(getClass(), "library"), library);
        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(mLogger);
        Optional<XmlDocument> mergedDocument =
                mainDocument.merge(
                        libraryDocument,
                        mergingReportBuilder,
                        false /* addImplicitPermissions */,
                        false /* disableMinSdkVersionCheck */,
                        false /* keepGoingOnErrors */,
                        () -> {});

        assertTrue(mergedDocument.isPresent());
        XmlDocument xmlDocument = mergedDocument.get();
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.WRITE_EXTERNAL_STORAGE").isPresent());
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.READ_EXTERNAL_STORAGE").isPresent());
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.READ_PHONE_STATE").isPresent());
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.READ_CALL_LOG").isPresent());
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.WRITE_CALL_LOG").isPresent());
    }

    public void testLibraryVersion10Merge()
            throws ParserConfigurationException, SAXException, IOException {
        String main = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <application android:label=\"@string/lib_name\" />\n"
                + "    <uses-sdk android:minSdkVersion=\"19\"/>\n"
                + "\n"
                + "</manifest>";
        String library = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:acme=\"http://acme.org/schemas\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" />\n"
                + "    <uses-sdk android:minSdkVersion=\"10\"/>\n"
                + "\n"
                + "</manifest>";

        XmlDocument mainDocument = loadXmlDoc(TestUtils.sourceFile(getClass(), "main"), main);
        XmlDocument libraryDocument =
                loadXmlLib(TestUtils.sourceFile(getClass(), "library"), library);
        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(mLogger);
        Optional<XmlDocument> mergedDocument =
                mainDocument.merge(libraryDocument, mergingReportBuilder, () -> {});

        assertTrue(mergedDocument.isPresent());
        XmlDocument xmlDocument = mergedDocument.get();
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.WRITE_EXTERNAL_STORAGE").isPresent());
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.READ_EXTERNAL_STORAGE").isPresent());
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.READ_PHONE_STATE").isPresent());
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.READ_CALL_LOG").isPresent());
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.WRITE_CALL_LOG").isPresent());
    }

    public void testLibraryVersion3MergeWithContacts()
            throws ParserConfigurationException, SAXException, IOException {
        String main = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <application android:label=\"@string/lib_name\" />\n"
                + "    <uses-sdk android:minSdkVersion=\"19\"/>\n"

                + "\n"
                + "</manifest>";
        String library = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:acme=\"http://acme.org/schemas\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" />\n"
                + "    <uses-sdk android:minSdkVersion=\"3\"/>\n"
                + "    <uses-permission android:name=\"android.permission.READ_CONTACTS\"/>\n"
                + "    <uses-permission android:name=\"android.permission.WRITE_CONTACTS\"/>\n"
                + "\n"
                + "</manifest>";

        XmlDocument mainDocument = loadXmlDoc(TestUtils.sourceFile(getClass(), "main"), main);
        XmlDocument libraryDocument =
                loadXmlLib(TestUtils.sourceFile(getClass(), "library"), library);
        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(mLogger);
        Optional<XmlDocument> mergedDocument =
                mainDocument.merge(libraryDocument, mergingReportBuilder, () -> {});

        assertTrue(mergedDocument.isPresent());
        XmlDocument xmlDocument = mergedDocument.get();
        assertTrue(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.WRITE_EXTERNAL_STORAGE").isPresent());
        assertTrue(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.READ_EXTERNAL_STORAGE").isPresent());
        assertTrue(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.READ_PHONE_STATE").isPresent());
        assertTrue(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.READ_CALL_LOG").isPresent());
        assertTrue(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.WRITE_CALL_LOG").isPresent());

        // check records.
        Actions actions = mergingReportBuilder.getActionRecorder().build();
        XmlElement xmlElement = xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.WRITE_EXTERNAL_STORAGE").get();
        ImmutableList<Actions.NodeRecord> nodeRecords =
                actions.getNodeRecords(XmlNode.NodeKey.fromXml(xmlElement.getXml(), mModel));
        assertEquals(1, nodeRecords.size());
        assertEquals(nodeRecords.iterator().next().mReason,
                "com.example.lib3 has a targetSdkVersion < 4");

        xmlElement = xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.READ_CALL_LOG").get();
        nodeRecords = actions.getNodeRecords(XmlNode.NodeKey.fromXml(xmlElement.getXml(), mModel));
        assertEquals(1, nodeRecords.size());
        assertEquals(nodeRecords.iterator().next().mReason,
                "com.example.lib3 has targetSdkVersion < 16 and requested READ_CONTACTS");
    }

    public void testLibraryVersion3MergeWithContacts_noImplicitPermissions()
            throws ParserConfigurationException, SAXException, IOException {
        String main = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <application android:label=\"@string/lib_name\" />\n"
                + "    <uses-sdk android:minSdkVersion=\"19\"/>\n"

                + "\n"
                + "</manifest>";
        String library = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:acme=\"http://acme.org/schemas\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" />\n"
                + "    <uses-sdk android:minSdkVersion=\"3\"/>\n"
                + "    <uses-permission android:name=\"android.permission.READ_CONTACTS\"/>\n"
                + "    <uses-permission android:name=\"android.permission.WRITE_CONTACTS\"/>\n"
                + "\n"
                + "</manifest>";

        XmlDocument mainDocument = loadXmlDoc(TestUtils.sourceFile(getClass(), "main"), main);
        XmlDocument libraryDocument =
                loadXmlLib(TestUtils.sourceFile(getClass(), "library"), library);
        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(mLogger);
        Optional<XmlDocument> mergedDocument =
                mainDocument.merge(
                        libraryDocument,
                        mergingReportBuilder,
                        false /* addImplicitPermissions */,
                        false /* disableMinSdkVersionCheck */,
                        false /* keepGoingOnErrors */,
                        () -> {});

        assertTrue(mergedDocument.isPresent());
        XmlDocument xmlDocument = mergedDocument.get();
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.WRITE_EXTERNAL_STORAGE").isPresent());
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.READ_EXTERNAL_STORAGE").isPresent());
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.READ_PHONE_STATE").isPresent());
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.READ_CALL_LOG").isPresent());
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.WRITE_CALL_LOG").isPresent());
    }

    public void testLibraryVersion3MergeWithoutContacts()
            throws ParserConfigurationException, SAXException, IOException {
        String main = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <application android:label=\"@string/lib_name\" />\n"
                + "    <uses-sdk android:minSdkVersion=\"19\"/>\n"
                + "    <uses-permission android:name=\"android.permission.READ_CONTACTS\"/>\n"
                + "    <uses-permission android:name=\"android.permission.WRITE_CONTACTS\"/>\n"
                + "\n"
                + "</manifest>";
        String library = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:acme=\"http://acme.org/schemas\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" />\n"
                + "    <uses-sdk android:minSdkVersion=\"3\"/>\n"
                + "\n"
                + "</manifest>";

        XmlDocument mainDocument = loadXmlDoc(TestUtils.sourceFile(getClass(), "main"), main);
        XmlDocument libraryDocument =
                loadXmlLib(TestUtils.sourceFile(getClass(), "library"), library);
        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(mLogger);
        Optional<XmlDocument> mergedDocument =
                mainDocument.merge(libraryDocument, mergingReportBuilder, () -> {});

        assertTrue(mergedDocument.isPresent());
        XmlDocument xmlDocument = mergedDocument.get();
        assertTrue(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.WRITE_EXTERNAL_STORAGE").isPresent());
        assertTrue(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.READ_EXTERNAL_STORAGE").isPresent());
        assertTrue(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.READ_PHONE_STATE").isPresent());
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.READ_CALL_LOG").isPresent());
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.WRITE_CALL_LOG").isPresent());
    }

    public void testLibraryVersion3MergeWithoutContacts_noImplicitPermissions()
            throws ParserConfigurationException, SAXException, IOException {
        String main = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <application android:label=\"@string/lib_name\" />\n"
                + "    <uses-sdk android:minSdkVersion=\"19\"/>\n"
                + "    <uses-permission android:name=\"android.permission.READ_CONTACTS\"/>\n"
                + "    <uses-permission android:name=\"android.permission.WRITE_CONTACTS\"/>\n"
                + "\n"
                + "</manifest>";
        String library = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:acme=\"http://acme.org/schemas\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" />\n"
                + "    <uses-sdk android:minSdkVersion=\"3\"/>\n"
                + "\n"
                + "</manifest>";

        XmlDocument mainDocument = loadXmlDoc(TestUtils.sourceFile(getClass(), "main"), main);
        XmlDocument libraryDocument =
                loadXmlLib(TestUtils.sourceFile(getClass(), "library"), library);
        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(mLogger);
        Optional<XmlDocument> mergedDocument =
                mainDocument.merge(
                        libraryDocument,
                        mergingReportBuilder,
                        false /* addImplicitPermissions */,
                        false /* disableMinSdkVersionCheck */,
                        false /* keepGoingOnErrors */,
                        () -> {});

        assertTrue(mergedDocument.isPresent());
        XmlDocument xmlDocument = mergedDocument.get();
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.WRITE_EXTERNAL_STORAGE").isPresent());
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.READ_EXTERNAL_STORAGE").isPresent());
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.READ_PHONE_STATE").isPresent());
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.READ_CALL_LOG").isPresent());
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.WRITE_CALL_LOG").isPresent());
    }

    public void testLibraryVersion10MergeWithContacts()
            throws ParserConfigurationException, SAXException, IOException {
        String main = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <application android:label=\"@string/lib_name\" />\n"
                + "    <uses-sdk android:minSdkVersion=\"19\"/>\n"
                + "\n"
                + "</manifest>";
        String library = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:acme=\"http://acme.org/schemas\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" />\n"
                + "    <uses-sdk android:minSdkVersion=\"10\"/>\n"
                + "    <uses-permission android:name=\"android.permission.READ_CONTACTS\"/>\n"
                + "    <uses-permission android:name=\"android.permission.WRITE_CONTACTS\"/>\n"
                + "\n"
                + "</manifest>";

        XmlDocument mainDocument = loadXmlDoc(TestUtils.sourceFile(getClass(), "main"), main);
        XmlDocument libraryDocument =
                loadXmlLib(TestUtils.sourceFile(getClass(), "library"), library);
        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(mLogger);
        Optional<XmlDocument> mergedDocument =
                mainDocument.merge(libraryDocument, mergingReportBuilder, () -> {});

        assertTrue(mergedDocument.isPresent());
        XmlDocument xmlDocument = mergedDocument.get();
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.WRITE_EXTERNAL_STORAGE").isPresent());
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.READ_EXTERNAL_STORAGE").isPresent());
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.READ_PHONE_STATE").isPresent());
        assertTrue(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.READ_CALL_LOG").isPresent());
        assertTrue(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.WRITE_CALL_LOG").isPresent());
    }

    public void testLibraryVersion10MergeWithContacts_noImplicitPermissions()
            throws ParserConfigurationException, SAXException, IOException {
        String main = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <application android:label=\"@string/lib_name\" />\n"
                + "    <uses-sdk android:minSdkVersion=\"19\"/>\n"
                + "\n"
                + "</manifest>";
        String library = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:acme=\"http://acme.org/schemas\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" />\n"
                + "    <uses-sdk android:minSdkVersion=\"10\"/>\n"
                + "    <uses-permission android:name=\"android.permission.READ_CONTACTS\"/>\n"
                + "    <uses-permission android:name=\"android.permission.WRITE_CONTACTS\"/>\n"
                + "\n"
                + "</manifest>";

        XmlDocument mainDocument = loadXmlDoc(TestUtils.sourceFile(getClass(), "main"), main);
        XmlDocument libraryDocument =
                loadXmlLib(TestUtils.sourceFile(getClass(), "library"), library);
        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(mLogger);
        Optional<XmlDocument> mergedDocument =
                mainDocument.merge(
                        libraryDocument,
                        mergingReportBuilder,
                        false /* addImplicitPermissions */,
                        false /* disableMinSdkVersionCheck */,
                        false /* keepGoingOnErrors */,
                        () -> {});

        assertTrue(mergedDocument.isPresent());
        XmlDocument xmlDocument = mergedDocument.get();
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.WRITE_EXTERNAL_STORAGE").isPresent());
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.READ_EXTERNAL_STORAGE").isPresent());
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.READ_PHONE_STATE").isPresent());
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.READ_CALL_LOG").isPresent());
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.WRITE_CALL_LOG").isPresent());
    }

    public void testLibraryAtVersion10MergeWithContactsInMain()
            throws ParserConfigurationException, SAXException, IOException {
        String main = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <application android:label=\"@string/lib_name\" />\n"
                + "    <uses-sdk android:minSdkVersion=\"19\"/>\n"
                + "    <uses-permission android:name=\"android.permission.READ_CONTACTS\"/>\n"
                + "    <uses-permission android:name=\"android.permission.WRITE_CONTACTS\"/>\n"
                + "\n"
                + "</manifest>";
        String library = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:acme=\"http://acme.org/schemas\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" />\n"
                + "    <uses-sdk android:minSdkVersion=\"10\"/>\n"
                + "\n"
                + "</manifest>";

        XmlDocument mainDocument = loadXmlDoc(TestUtils.sourceFile(getClass(), "main"), main);
        XmlDocument libraryDocument =
                loadXmlLib(TestUtils.sourceFile(getClass(), "library"), library);
        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(mLogger);
        Optional<XmlDocument> mergedDocument =
                mainDocument.merge(libraryDocument, mergingReportBuilder, () -> {});

        assertTrue(mergedDocument.isPresent());
        XmlDocument xmlDocument = mergedDocument.get();
        // no permissions should be added since the library did not add the permissions itself.
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.WRITE_EXTERNAL_STORAGE").isPresent());
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.READ_EXTERNAL_STORAGE").isPresent());
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.READ_PHONE_STATE").isPresent());
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.READ_CALL_LOG").isPresent());
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.WRITE_CALL_LOG").isPresent());
    }


    public void testUsesSdkAbsenceInOverlay()
            throws ParserConfigurationException, SAXException, IOException {
        String overlay = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <uses-permission android:name=\"android.permission.READ_CONTACTS\"/>\n"
                + "    <uses-permission android:name=\"android.permission.WRITE_CONTACTS\"/>\n"
                + "\n"
                + "</manifest>";
        String main = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:acme=\"http://acme.org/schemas\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <uses-sdk android:minSdkVersion=\"15\"/>\n"
                + "    <application android:label=\"@string/lib_name\" />\n"
                + "    <activity android:name=\"activityOne\" />\n"
                + "\n"
                + "</manifest>";

        XmlDocument mainDocument =
                TestUtils.xmlDocumentFromString(
                        TestUtils.sourceFile(getClass(), "overlay"),
                        overlay,
                        XmlDocument.Type.OVERLAY,
                        "com.example.lib3",
                        mModel);
        XmlDocument libraryDocument = loadXmlLib(TestUtils.sourceFile(getClass(), "main"), main);
        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(mLogger);
        Optional<XmlDocument> mergedDocument =
                mainDocument.merge(libraryDocument, mergingReportBuilder, () -> {});

        MockLog mockLog = new MockLog();
        mergingReportBuilder.build().log(mockLog);
        System.out.println(mockLog.toString());
        assertTrue(mergedDocument.isPresent());
    }


    /**
     * test illegal importation of a preview library (using the minSdk attribute) in a released
     * application.
     */
    public void testLibraryAtPreviewInOldApp_usingMinSdk()
            throws ParserConfigurationException, SAXException, IOException {
        String main = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <application android:label=\"@string/lib_name\" />\n"
                + "    <uses-sdk android:minSdkVersion=\"19\"/>\n"
                + "\n"
                + "</manifest>";
        String library = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:acme=\"http://acme.org/schemas\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" />\n"
                + "    <uses-sdk android:minSdkVersion=\"XYZ\"/>\n"
                + "\n"
                + "</manifest>";

        XmlDocument mainDocument = loadXmlDoc(TestUtils.sourceFile(getClass(), "main"), main);
        XmlDocument libraryDocument =
                loadXmlLib(TestUtils.sourceFile(getClass(), "library"), library);
        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(mLogger);
        Optional<XmlDocument> mergedDocument =
                mainDocument.merge(libraryDocument, mergingReportBuilder, () -> {});

        assertFalse(mergedDocument.isPresent());
        MergingReport mergingReport = mergingReportBuilder.build();
        ImmutableList<MergingReport.Record> loggingRecords = mergingReport.getLoggingRecords();
        assertTrue(mergingReport.getResult().isError());
        assertEquals(1, loggingRecords.size());
        assertTrue(loggingRecords.get(0).getMessage().contains("XYZ"));
    }

    /**
     * test illegal importation of a preview library (using the minSdk attribute) in a released
     * application.
     */
    public void testLibraryAtPreviewInNewerApp_usingMinSdk()
            throws ParserConfigurationException, SAXException, IOException {
        String main = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <application android:label=\"@string/lib_name\" />\n"
                + "    <uses-sdk android:minSdkVersion=\""
                + (SdkVersionInfo.HIGHEST_KNOWN_API + 2) // fantasy version in the far future.
                + "\"/>\n"
                + "\n"
                + "</manifest>";
        String library = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:acme=\"http://acme.org/schemas\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" />\n"
                + "    <uses-sdk android:minSdkVersion=\"XYZ\"/>\n"
                + "\n"
                + "</manifest>";

        XmlDocument mainDocument = loadXmlDoc(TestUtils.sourceFile(getClass(), "main"), main);
        XmlDocument libraryDocument =
                loadXmlLib(TestUtils.sourceFile(getClass(), "library"), library);
        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(mLogger);
        Optional<XmlDocument> mergedDocument =
                mainDocument.merge(libraryDocument, mergingReportBuilder, () -> {});

        assertFalse(mergedDocument.isPresent());
        MergingReport mergingReport = mergingReportBuilder.build();
        ImmutableList<MergingReport.Record> loggingRecords = mergingReport.getLoggingRecords();
        assertTrue(mergingReport.getResult().isError());
        assertEquals(1, loggingRecords.size());
        assertTrue(loggingRecords.get(0).getMessage().contains("XYZ"));
    }


    /**
     * test illegal importation of a preview library (using the targetSdk attribute) in a released
     * application.
     */
    public void testLibraryAtPreviewInOldApp_usingTargetSdk()
            throws ParserConfigurationException, SAXException, IOException {
        String main = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <application android:label=\"@string/lib_name\" />\n"
                + "    <uses-sdk android:minSdkVersion=\"14\" android:targetSdkVersion=\"19\"/>\n"
                + "\n"
                + "</manifest>";
        String library = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:acme=\"http://acme.org/schemas\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" />\n"
                + "    <uses-sdk android:minSdkVersion=\"14\" android:targetSdkVersion=\"XYZ\"/>\n"
                + "\n"
                + "</manifest>";

        XmlDocument mainDocument = loadXmlDoc(TestUtils.sourceFile(getClass(), "main"), main);
        XmlDocument libraryDocument =
                loadXmlLib(TestUtils.sourceFile(getClass(), "library"), library);
        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(mLogger);
        Optional<XmlDocument> mergedDocument =
                mainDocument.merge(libraryDocument, mergingReportBuilder, () -> {});

        assertFalse(mergedDocument.isPresent());
        MergingReport mergingReport = mergingReportBuilder.build();
        ImmutableList<MergingReport.Record> loggingRecords = mergingReport.getLoggingRecords();
        assertTrue(mergingReport.getResult().isError());
        assertEquals(1, loggingRecords.size());
        assertTrue(loggingRecords.get(0).getMessage().contains("XYZ"));
    }

    /**
     * test legal importation of a released library (using the minSdk attribute) into a preview
     * application.
     */
    public void testLibraryAtReleaseAgainstAppInPreview_usingMinSdk()
            throws ParserConfigurationException, SAXException, IOException {
        String main = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <application android:label=\"@string/lib_name\" />\n"
                + "    <uses-sdk android:minSdkVersion=\"XYZ\"/>\n"
                + "\n"
                + "</manifest>";
        String library = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:acme=\"http://acme.org/schemas\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" />\n"
                + "    <uses-sdk android:minSdkVersion=\"19\"/>\n"
                + "\n"
                + "</manifest>";

        XmlDocument mainDocument = loadXmlDoc(TestUtils.sourceFile(getClass(), "main"), main);
        XmlDocument libraryDocument =
                loadXmlLib(TestUtils.sourceFile(getClass(), "library"), library);
        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(mLogger);
        Optional<XmlDocument> mergedDocument =
                mainDocument.merge(libraryDocument, mergingReportBuilder, () -> {});

        assertTrue(mergedDocument.isPresent());
        // make sure the resulting min version is "XYZ".
        Optional<XmlElement> usesSdk = mergedDocument.get()
                .getByTypeAndKey(ManifestModel.NodeTypes.USES_SDK, null);
        Optional<XmlAttribute> attribute = usesSdk.get()
                .getAttribute(XmlNode.fromXmlName("android:minSdkVersion"));
        assertTrue(attribute.isPresent());
        assertEquals("XYZ", attribute.get().getValue());
    }

    /**
     * test legal importation of a released library (using the minSdk attribute) into a preview
     * application.
     */
    public void testLibraryAtReleaseAgainstAppInPreview_usingTargetSdk()
            throws ParserConfigurationException, SAXException, IOException {
        String main = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <application android:label=\"@string/lib_name\" />\n"
                + "    <uses-sdk android:minSdkVersion=\"14\" android:targetSdkVersion=\"XYZ\"/>\n"
                + "\n"
                + "</manifest>";
        String library = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:acme=\"http://acme.org/schemas\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" />\n"
                + "    <uses-sdk android:minSdkVersion=\"14\" android:targetSdkVersion=\"14\"/>\n"
                + "\n"
                + "</manifest>";

        XmlDocument mainDocument = loadXmlDoc(TestUtils.sourceFile(getClass(), "main"), main);
        XmlDocument libraryDocument =
                loadXmlLib(TestUtils.sourceFile(getClass(), "library"), library);
        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(mLogger);
        Optional<XmlDocument> mergedDocument =
                mainDocument.merge(libraryDocument, mergingReportBuilder, () -> {});

        assertTrue(mergedDocument.isPresent());
        // make sure the resulting target version is "XYZ".
        Optional<XmlElement> usesSdk = mergedDocument.get()
                .getByTypeAndKey(ManifestModel.NodeTypes.USES_SDK, null);
        Optional<XmlAttribute> attribute = usesSdk.get()
                .getAttribute(XmlNode.fromXmlName("android:targetSdkVersion"));
        assertTrue(attribute.isPresent());
        assertEquals("XYZ", attribute.get().getValue());
    }

    /**
     * test illegal importation of a more recent released library (using the minSdk attribute) into
     * an older preview application.
     */
    public void testLibraryMoreRecentThanCodeName()
            throws ParserConfigurationException, SAXException, IOException {
        String main = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <application android:label=\"@string/lib_name\" />\n"
                + "    <uses-sdk android:minSdkVersion=\"XYZ\"/>\n"
                + "\n"
                + "</manifest>";
        String library = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:acme=\"http://acme.org/schemas\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" />\n"
                + "    <uses-sdk android:minSdkVersion=\""
                + (SdkVersionInfo.HIGHEST_KNOWN_API + 2) // fantasy version in the far future.
                + "\"/>\n"
                + "\n"
                + "</manifest>";

        XmlDocument mainDocument = loadXmlDoc(TestUtils.sourceFile(getClass(), "main"), main);
        XmlDocument libraryDocument =
                loadXmlLib(TestUtils.sourceFile(getClass(), "library"), library);
        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(mLogger);
        Optional<XmlDocument> mergedDocument =
                mainDocument.merge(libraryDocument, mergingReportBuilder, () -> {});

        assertFalse(mergedDocument.isPresent());
    }

    /**
     * Test that implicit elements are added correctly when importing an old library into a preview
     * application.
     */
    public void testLibraryVersion3MergeInPreviewApp()
            throws ParserConfigurationException, SAXException, IOException {
        String main = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <application android:label=\"@string/lib_name\" />\n"
                + "    <uses-sdk android:targetSdkVersion=\"XYZ\"/>\n"
                + "\n"
                + "</manifest>";
        String library = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:acme=\"http://acme.org/schemas\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" />\n"
                + "    <uses-sdk android:targetSdkVersion=\"3\"/>\n"
                + "\n"
                + "</manifest>";

        XmlDocument mainDocument = loadXmlDoc(TestUtils.sourceFile(getClass(), "main"), main);
        XmlDocument libraryDocument =
                loadXmlLib(TestUtils.sourceFile(getClass(), "library"), library);
        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(mLogger);
        Optional<XmlDocument> mergedDocument =
                mainDocument.merge(libraryDocument, mergingReportBuilder, () -> {});

        assertTrue(mergedDocument.isPresent());
        XmlDocument xmlDocument = mergedDocument.get();
        assertTrue(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.WRITE_EXTERNAL_STORAGE").isPresent());
        assertTrue(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.READ_EXTERNAL_STORAGE").isPresent());
        assertTrue(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.READ_PHONE_STATE").isPresent());
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.READ_CALL_LOG").isPresent());
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.WRITE_CALL_LOG").isPresent());

        // check records.
        Actions actions = mergingReportBuilder.getActionRecorder().build();
        XmlElement xmlElement = xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.WRITE_EXTERNAL_STORAGE").get();
        ImmutableList<Actions.NodeRecord> nodeRecords =
                actions.getNodeRecords(XmlNode.NodeKey.fromXml(xmlElement.getXml(), mModel));
        assertEquals(1, nodeRecords.size());
        assertEquals(nodeRecords.iterator().next().mReason,
                "com.example.lib3 has a targetSdkVersion < 4");
    }

    /**
     * Test that implicit permissions are not added when importing an old library into a preview
     * application when specifying no implicit permission addition.
     */
    public void testLibraryVersion3MergeInPreviewApp_noImplicitPermissions()
            throws ParserConfigurationException, SAXException, IOException {
        String main = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <application android:label=\"@string/lib_name\" />\n"
                + "    <uses-sdk android:targetSdkVersion=\"XYZ\"/>\n"
                + "\n"
                + "</manifest>";
        String library = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:acme=\"http://acme.org/schemas\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" />\n"
                + "    <uses-sdk android:targetSdkVersion=\"3\"/>\n"
                + "\n"
                + "</manifest>";

        XmlDocument mainDocument = loadXmlDoc(TestUtils.sourceFile(getClass(), "main"), main);
        XmlDocument libraryDocument =
                loadXmlLib(TestUtils.sourceFile(getClass(), "library"), library);
        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(mLogger);
        Optional<XmlDocument> mergedDocument =
                mainDocument.merge(
                        libraryDocument,
                        mergingReportBuilder,
                        false /* addImplicitPermissions */,
                        false /* disableMinSdkVersionCheck */,
                        false /* keepGoingOnErrors */,
                        () -> {});

        assertTrue(mergedDocument.isPresent());
        XmlDocument xmlDocument = mergedDocument.get();
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.WRITE_EXTERNAL_STORAGE").isPresent());
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.READ_EXTERNAL_STORAGE").isPresent());
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.READ_PHONE_STATE").isPresent());
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.READ_CALL_LOG").isPresent());
        assertFalse(xmlDocument.getByTypeAndKey(ManifestModel.NodeTypes.USES_PERMISSION,
                "android.permission.WRITE_CALL_LOG").isPresent());
    }

    /**
     * Test that multiple intent-filters with the same key and no override are not merged or
     * discarded.
     */
    public void testMultipleIntentFilter_sameKey_noLibraryDeclaration()
            throws ParserConfigurationException, SAXException, IOException {
        String main =
                "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.lib3\">\n"
                        + "\n"
                        + "    <application>\n"
                        + "         <activity android:name=\"activityOne\">\n"
                        + "             <intent-filter android:icon=\"foo\">\n"
                        + "                 <action android:name=\"android.intent.action.VIEW\"/>\n"
                        + "                 <category"
                        + " android:name=\"android.intent.category.DEFAULT\"/>\n"
                        + "                 <category"
                        + " android:name=\"android.intent.category.BROWSABLE\"/>\n"
                        + "                 <data android:scheme=\"mySpecialDeepLinkScheme\"/>\n"
                        + "                 <data android:host=\"home\"/>\n"
                        + "             </intent-filter>\n"
                        + "             <intent-filter android:icon=\"bar\">\n"
                        + "                 <action android:name=\"android.intent.action.VIEW\"/>\n"
                        + "                 <category"
                        + " android:name=\"android.intent.category.DEFAULT\"/>\n"
                        + "                 <category"
                        + " android:name=\"android.intent.category.BROWSABLE\"/>\n"
                        + "                 <data android:scheme=\"mySpecialDeepLinkScheme\"/>\n"
                        + "                 <data android:host=\"home\"/>\n"
                        + "             </intent-filter>\n"
                        + "         </activity>\n"
                        + "     </application>\n"
                        + "</manifest>";
        String library = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:acme=\"http://acme.org/schemas\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" />\n"
                + "    <uses-sdk android:targetSdkVersion=\"3\"/>\n"
                + "\n"
                + "</manifest>";

        XmlDocument mainDocument = loadXmlDoc(TestUtils.sourceFile(getClass(), "main"), main);
        XmlDocument libraryDocument =
                loadXmlLib(TestUtils.sourceFile(getClass(), "library"), library);
        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(mLogger);
        Optional<XmlDocument> mergedDocument =
                mainDocument.merge(libraryDocument, mergingReportBuilder, () -> {});

        assertTrue(mergedDocument.isPresent());
        XmlDocument xmlDocument = mergedDocument.get();
        List<XmlElement> allIntentFilters = getAllElementsOfType(xmlDocument,
                ManifestModel.NodeTypes.INTENT_FILTER);
        assertEquals(2, allIntentFilters.size());
        assertEquals(allIntentFilters.get(0).getId(), allIntentFilters.get(1).getId());
    }

    /**
     * Test that a library intent-filter with a different key than the intent-filters in the higher
     * priority manifest is merged.
     */
    public void testMultipleIntentFilter_sameKey_noOverride()
            throws ParserConfigurationException, SAXException, IOException {
        String main =
                "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.lib3\">\n"
                        + "\n"
                        + "    <application>\n"
                        + "         <activity android:name=\"activityOne\">\n"
                        + "             <intent-filter android:icon=\"foo\">\n"
                        + "                 <action android:name=\"android.intent.action.VIEW\"/>\n"
                        + "                 <category"
                        + " android:name=\"android.intent.category.DEFAULT\"/>\n"
                        + "                 <category"
                        + " android:name=\"android.intent.category.BROWSABLE\"/>\n"
                        + "                 <data android:scheme=\"mySpecialDeepLinkScheme\"/>\n"
                        + "                 <data android:host=\"home\"/>\n"
                        + "             </intent-filter>\n"
                        + "             <intent-filter android:icon=\"bar\">\n"
                        + "                 <action android:name=\"android.intent.action.VIEW\"/>\n"
                        + "                 <category"
                        + " android:name=\"android.intent.category.DEFAULT\"/>\n"
                        + "                 <category"
                        + " android:name=\"android.intent.category.BROWSABLE\"/>\n"
                        + "                 <data android:scheme=\"mySpecialDeepLinkScheme\"/>\n"
                        + "                 <data android:host=\"home\"/>\n"
                        + "             </intent-filter>\n"
                        + "         </activity>\n"
                        + "     </application>\n"
                        + "</manifest>";
        String library =
                "<manifest\n"
                    + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                    + "    xmlns:acme=\"http://acme.org/schemas\"\n"
                    + "    package=\"com.example.lib3\">\n"
                    + "\n"
                    + "    <application>\n"
                    + "         <activity android:name=\"activityOne\">\n"
                    + "             <intent-filter>\n"
                    + "                 <action android:name=\"android.intent.action.SEARCH\"/>\n"
                    + "             </intent-filter>\n"
                    + "         </activity>     </application>    <uses-sdk"
                    + " android:targetSdkVersion=\"3\"/>\n"
                    + "\n"
                    + "</manifest>";

        XmlDocument mainDocument = loadXmlDoc(TestUtils.sourceFile(getClass(), "main"), main);
        XmlDocument libraryDocument =
                loadXmlLib(TestUtils.sourceFile(getClass(), "library"), library);
        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(mLogger);
        Optional<XmlDocument> mergedDocument =
                mainDocument.merge(libraryDocument, mergingReportBuilder, () -> {});

        assertTrue(mergedDocument.isPresent());
        XmlDocument xmlDocument = mergedDocument.get();
        List<XmlElement> allIntentFilters = getAllElementsOfType(xmlDocument,
                ManifestModel.NodeTypes.INTENT_FILTER);
        assertEquals(3, allIntentFilters.size());
    }

    /**
     * Test that a library intent-filter which is identical to another one in the higher priority
     * manifest is discarded during the merge.
     */
    public void testMultipleIntentFilter_sameKey_sameOverride()
            throws ParserConfigurationException, SAXException, IOException {
        String main =
                "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.lib3\">\n"
                        + "\n"
                        + "    <application>\n"
                        + "         <activity android:name=\"activityOne\">\n"
                        + "             <intent-filter android:icon=\"foo\">\n"
                        + "                 <action android:name=\"android.intent.action.VIEW\"/>\n"
                        + "                 <category"
                        + " android:name=\"android.intent.category.DEFAULT\"/>\n"
                        + "                 <category"
                        + " android:name=\"android.intent.category.BROWSABLE\"/>\n"
                        + "                 <data android:scheme=\"mySpecialDeepLinkScheme\"/>\n"
                        + "                 <data android:host=\"home\"/>\n"
                        + "             </intent-filter>\n"
                        + "             <intent-filter android:icon=\"bar\">\n"
                        + "                 <action android:name=\"android.intent.action.VIEW\"/>\n"
                        + "                 <category"
                        + " android:name=\"android.intent.category.DEFAULT\"/>\n"
                        + "                 <category"
                        + " android:name=\"android.intent.category.BROWSABLE\"/>\n"
                        + "                 <data android:scheme=\"mySpecialDeepLinkScheme\"/>\n"
                        + "                 <data android:host=\"home\"/>\n"
                        + "             </intent-filter>\n"
                        + "         </activity>\n"
                        + "     </application>\n"
                        + "</manifest>";
        String library =
                "<manifest\n"
                    + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                    + "    xmlns:acme=\"http://acme.org/schemas\"\n"
                    + "    package=\"com.example.lib3\">\n"
                    + "\n"
                    + "    <application>\n"
                    + "         <activity android:name=\"activityOne\">\n"
                    + "             <intent-filter>\n"
                    + "                 <action android:name=\"android.intent.action.SEARCH\"/>\n"
                    + "             </intent-filter>\n"
                    + "             <intent-filter android:icon=\"foo\">\n"
                    + "                 <action android:name=\"android.intent.action.VIEW\"/>\n"
                    + "                 <category"
                    + " android:name=\"android.intent.category.DEFAULT\"/>\n"
                    + "                 <category"
                    + " android:name=\"android.intent.category.BROWSABLE\"/>\n"
                    + "                 <data android:scheme=\"mySpecialDeepLinkScheme\"/>\n"
                    + "                 <data android:host=\"home\"/>\n"
                    + "             </intent-filter>\n"
                    + "         </activity>    </application>    <uses-sdk"
                    + " android:targetSdkVersion=\"3\"/>\n"
                    + "\n"
                    + "</manifest>";

        XmlDocument mainDocument = loadXmlDoc(TestUtils.sourceFile(getClass(), "main"), main);
        XmlDocument libraryDocument =
                loadXmlLib(TestUtils.sourceFile(getClass(), "library"), library);
        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(mLogger);
        Optional<XmlDocument> mergedDocument =
                mainDocument.merge(libraryDocument, mergingReportBuilder, () -> {});

        assertTrue(mergedDocument.isPresent());
        XmlDocument xmlDocument = mergedDocument.get();
        List<XmlElement> allIntentFilters = getAllElementsOfType(xmlDocument,
                ManifestModel.NodeTypes.INTENT_FILTER);

        // the second intent-filter of the library should not have been merged in.
        assertEquals(3, allIntentFilters.size());
    }

    /**
     * Test that a library intent-filter with the same key as an intent-filter in the higher
     * priority manifest is merged, as long as it is not identical to the intent-filter in the
     * higher priority manifest.
     */
    public void testMultipleIntentFilter_sameKey_differentOverride()
            throws ParserConfigurationException, SAXException, IOException {
        String main =
                "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.lib3\">\n"
                        + "\n"
                        + "    <application>\n"
                        + "         <activity android:name=\"activityOne\">\n"
                        + "             <intent-filter android:icon=\"foo\">\n"
                        + "                 <action android:name=\"android.intent.action.VIEW\"/>\n"
                        + "                 <category"
                        + " android:name=\"android.intent.category.DEFAULT\"/>\n"
                        + "                 <category"
                        + " android:name=\"android.intent.category.BROWSABLE\"/>\n"
                        + "                 <data android:scheme=\"mySpecialDeepLinkScheme\"/>\n"
                        + "                 <data android:host=\"home\"/>\n"
                        + "             </intent-filter>\n"
                        + "             <intent-filter android:icon=\"bar\">\n"
                        + "                 <action android:name=\"android.intent.action.VIEW\"/>\n"
                        + "                 <category"
                        + " android:name=\"android.intent.category.DEFAULT\"/>\n"
                        + "                 <category"
                        + " android:name=\"android.intent.category.BROWSABLE\"/>\n"
                        + "                 <data android:scheme=\"mySpecialDeepLinkScheme\"/>\n"
                        + "                 <data android:host=\"home\"/>\n"
                        + "             </intent-filter>\n"
                        + "         </activity>\n"
                        + "     </application>\n"
                        + "</manifest>";
        String library =
                "<manifest\n"
                    + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                    + "    xmlns:acme=\"http://acme.org/schemas\"\n"
                    + "    package=\"com.example.lib3\">\n"
                    + "\n"
                    + "    <application>\n"
                    + "         <activity android:name=\"activityOne\">\n"
                    + "             <intent-filter>\n"
                    + "                 <action android:name=\"android.intent.action.SEARCH\"/>\n"
                    + "             </intent-filter>\n"
                    + "             <intent-filter android:icon=\"baz\">\n"
                    + "                 <action android:name=\"android.intent.action.VIEW\"/>\n"
                    + "                 <category"
                    + " android:name=\"android.intent.category.DEFAULT\"/>\n"
                    + "                 <category"
                    + " android:name=\"android.intent.category.BROWSABLE\"/>\n"
                    + "                 <data android:scheme=\"mySpecialDeepLinkScheme\"/>\n"
                    + "                 <data android:host=\"home\"/>\n"
                    + "             </intent-filter>\n"
                    + "         </activity>    </application>    <uses-sdk"
                    + " android:targetSdkVersion=\"3\"/>\n"
                    + "\n"
                    + "</manifest>";

        XmlDocument mainDocument = loadXmlDoc(TestUtils.sourceFile(getClass(), "main"), main);
        XmlDocument libraryDocument =
                loadXmlLib(TestUtils.sourceFile(getClass(), "library"), library);
        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(mLogger);
        Optional<XmlDocument> mergedDocument =
                mainDocument.merge(libraryDocument, mergingReportBuilder, () -> {});

        assertTrue(mergedDocument.isPresent());
        XmlDocument xmlDocument = mergedDocument.get();
        List<XmlElement> allIntentFilters = getAllElementsOfType(xmlDocument,
                ManifestModel.NodeTypes.INTENT_FILTER);
        // all intent-filters should have been merged.
        assertEquals(4, allIntentFilters.size());
    }

    /**
     * Test that intent-filters with matching keys are removed if higher priority manifest
     * intent-filter contains tools:node=remove.
     */
    public void testMultipleIntentFilter_sameKey_removal()
            throws ParserConfigurationException, SAXException, IOException {
        String main =
                "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                        + "    package=\"com.example.lib3\">\n"
                        + "\n"
                        + "    <application>\n"
                        + "         <activity android:name=\"activityOne\">\n"
                        + "             <intent-filter tools:node=\"remove\">\n"
                        + "                 <action android:name=\"android.intent.action.VIEW\"/>\n"
                        + "                 <category"
                        + " android:name=\"android.intent.category.DEFAULT\"/>\n"
                        + "                 <category"
                        + " android:name=\"android.intent.category.BROWSABLE\"/>\n"
                        + "                 <data android:scheme=\"mySpecialDeepLinkScheme\"/>\n"
                        + "                 <data android:host=\"home\"/>\n"
                        + "             </intent-filter>\n"
                        + "         </activity>\n"
                        + "     </application>\n"
                        + "</manifest>";
        String library =
                "<manifest\n"
                    + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                    + "    xmlns:acme=\"http://acme.org/schemas\"\n"
                    + "    package=\"com.example.lib3\">\n"
                    + "\n"
                    + "    <application>\n"
                    + "         <activity android:name=\"activityOne\">\n"
                    + "             <intent-filter>\n"
                    + "                 <action android:name=\"android.intent.action.SEARCH\" />\n"
                    + "             </intent-filter>\n"
                    + "             <intent-filter android:icon=\"foo\">\n"
                    + "                 <action android:name=\"android.intent.action.VIEW\"/>\n"
                    + "                 <category"
                    + " android:name=\"android.intent.category.DEFAULT\"/>\n"
                    + "                 <category"
                    + " android:name=\"android.intent.category.BROWSABLE\"/>\n"
                    + "                 <data android:scheme=\"mySpecialDeepLinkScheme\"/>\n"
                    + "                 <data android:host=\"home\"/>\n"
                    + "             </intent-filter>\n"
                    + "             <intent-filter android:icon=\"bar\">\n"
                    + "                 <action android:name=\"android.intent.action.VIEW\"/>\n"
                    + "                 <category"
                    + " android:name=\"android.intent.category.DEFAULT\"/>\n"
                    + "                 <category"
                    + " android:name=\"android.intent.category.BROWSABLE\"/>\n"
                    + "                 <data android:scheme=\"mySpecialDeepLinkScheme\"/>\n"
                    + "                 <data android:host=\"home\"/>\n"
                    + "             </intent-filter>\n"
                    + "         </activity>    </application>    <uses-sdk"
                    + " android:targetSdkVersion=\"3\"/>\n"
                    + "\n"
                    + "</manifest>";

        XmlDocument mainDocument = loadXmlDoc(TestUtils.sourceFile(getClass(), "main"), main);
        XmlDocument libraryDocument =
                loadXmlLib(TestUtils.sourceFile(getClass(), "library"), library);
        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(mLogger);
        Optional<XmlDocument> mergedDocument =
                mainDocument.merge(libraryDocument, mergingReportBuilder, () -> {});

        assertTrue(mergedDocument.isPresent());
        XmlDocument xmlDocument = mergedDocument.get();
        List<XmlElement> allIntentFilters = getAllElementsOfType(xmlDocument,
                ManifestModel.NodeTypes.INTENT_FILTER);
        // the cleaner is not removed the "remove" node so we should have 2.
        assertEquals(2, allIntentFilters.size());
    }

    /** Test that all intent-filters are removed if tools:node=removeAll attribute used. */
    public void testMultipleIntentFilter_sameKey_removalAll()
            throws ParserConfigurationException, SAXException, IOException {
        String main = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <application>\n"
                + "         <activity android:name=\"activityOne\">\n"
                + "             <intent-filter tools:node=\"removeAll\"/>\n"
                + "         </activity>\n"
                + "     </application>"
                + "\n"
                + "</manifest>";
        String library =
                "<manifest\n"
                    + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                    + "    xmlns:acme=\"http://acme.org/schemas\"\n"
                    + "    package=\"com.example.lib3\">\n"
                    + "\n"
                    + "    <application>\n"
                    + "         <activity android:name=\"activityOne\">\n"
                    + "             <intent-filter>\n"
                    + "                 <action android:name=\"android.intent.action.SEARCH\" />\n"
                    + "             </intent-filter>\n"
                    + "             <intent-filter android:icon=\"foo\">\n"
                    + "                 <action android:name=\"android.intent.action.VIEW\"/>\n"
                    + "                 <category"
                    + " android:name=\"android.intent.category.DEFAULT\"/>\n"
                    + "                 <category"
                    + " android:name=\"android.intent.category.BROWSABLE\"/>\n"
                    + "                 <data android:scheme=\"mySpecialDeepLinkScheme\"/>\n"
                    + "                 <data android:host=\"home\"/>\n"
                    + "             </intent-filter>\n"
                    + "             <intent-filter android:icon=\"bar\">\n"
                    + "                 <action android:name=\"android.intent.action.VIEW\"/>\n"
                    + "                 <category"
                    + " android:name=\"android.intent.category.DEFAULT\"/>\n"
                    + "                 <category"
                    + " android:name=\"android.intent.category.BROWSABLE\"/>\n"
                    + "                 <data android:scheme=\"mySpecialDeepLinkScheme\"/>\n"
                    + "                 <data android:host=\"home\"/>\n"
                    + "             </intent-filter>\n"
                    + "         </activity>    </application>    <uses-sdk"
                    + " android:targetSdkVersion=\"3\"/>\n"
                    + "\n"
                    + "</manifest>";

        XmlDocument mainDocument = loadXmlDoc(TestUtils.sourceFile(getClass(), "main"), main);
        XmlDocument libraryDocument =
                loadXmlLib(TestUtils.sourceFile(getClass(), "library"), library);
        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(mLogger);
        Optional<XmlDocument> mergedDocument =
                mainDocument.merge(libraryDocument, mergingReportBuilder, () -> {});

        assertTrue(mergedDocument.isPresent());
        XmlDocument xmlDocument = mergedDocument.get();
        List<XmlElement> allIntentFilters =
                getAllElementsOfType(xmlDocument, ManifestModel.NodeTypes.INTENT_FILTER);
        // since the cleaner has not run, there is one intent-filter with the removeAll annotation.
        assertEquals(1, allIntentFilters.size());
    }

    public void testInvalidToolsInstruction()
            throws ParserConfigurationException, SAXException, IOException {
        String input =
                ""
                        + "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                        + "    package=\"com.example.lib3\">\n"
                        + "\n"
                        + "    <application tools:node=\"invalidInstruction\" />\n"
                        + "\n"
                        + "</manifest>";

        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(mLogger);
        XmlDocument xmlDocument =
                XmlLoader.load(
                        new ManifestMerger2.SelectorResolver(),
                        key -> null,
                        "testInvalidToolsInstruction",
                        new File("AndroidManifest.xml"),
                        new java.io.ByteArrayInputStream(input.getBytes()),
                        XmlDocument.Type.MAIN,
                        null,
                        mModel,
                        mergingReportBuilder);

        // Accessing root node should trigger the error logging but not crash.
        xmlDocument.getRootNode();

        MergingReport mergingReport = mergingReportBuilder.build();
        assertTrue(mergingReport.getResult().isError());
        boolean foundError = false;
        for (MergingReport.Record record : mergingReport.getLoggingRecords()) {
            if (record.getSeverity() == MergingReport.Record.Severity.ERROR
                    && record.getMessage().contains("Invalid instruction 'invalidInstruction'")) {
                foundError = true;
                break;
            }
        }
        assertTrue("Error message not found in merging report", foundError);
    }

    public void testMajorMinorTargetSdkVersion()
            throws ParserConfigurationException, SAXException, IOException {
        String main =
                "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.app\">\n"
                        + "    <uses-sdk android:targetSdkVersion=\"36.0\" />\n"
                        + "</manifest>";
        String library =
                "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.lib\">\n"
                        + "</manifest>";

        XmlDocument mainDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "main"), main);
        XmlDocument libraryDocument =
                loadXmlLib(TestUtils.sourceFile(getClass(), "library"), library);
        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(mLogger);
        Optional<XmlDocument> mergedDocument =
                mainDocument.merge(libraryDocument, mergingReportBuilder, () -> {});

        assertTrue(mergedDocument.isPresent());
        assertFalse(mergingReportBuilder.hasErrors());
        assertEquals("36.0", mergedDocument.get().getTargetSdkVersion(mergingReportBuilder));
    }

    public void testInvalidMajorMinorTargetSdkVersion()
            throws ParserConfigurationException, SAXException, IOException {
        String main =
                "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.app\">\n"
                        + "    <uses-sdk android:targetSdkVersion=\"36.invalid\" />\n"
                        + "</manifest>";
        String library =
                "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.lib\">\n"
                        + "</manifest>";

        XmlDocument mainDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "main"), main);
        XmlDocument libraryDocument =
                loadXmlLib(TestUtils.sourceFile(getClass(), "library"), library);
        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(mLogger);
        mainDocument.merge(libraryDocument, mergingReportBuilder, () -> {});

        assertTrue(mergingReportBuilder.hasErrors());
    }

    public void testMultiLibraryProviderChildrenStillMergeWhenAppOmitsProvider()
            throws ParserConfigurationException, SAXException, IOException {
        // Test both when app has an empty <application/> and when app omits <application/> entirely
        // (so lib1's entire <application> subtree is imported via addElement).
        Map<String, String> appManifests =
                ImmutableMap.of(
                        "with <application/>",
                        "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                                + "    package=\"com.example.app\">\n"
                                + "    <application />\n"
                                + "</manifest>",
                        "without <application>",
                        "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                                + "    package=\"com.example.app\" />");

        String lib1 =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                    + "    package=\"androidx.lifecycle.process\">\n"
                    + "    <application>\n"
                    + "        <provider android:name=\"androidx.startup.InitializationProvider\"\n"
                    + "            android:authorities=\"com.example.app.androidx-startup\"\n"
                    + "            android:exported=\"false\">\n"
                    + "            <meta-data\n"
                    + "               "
                    + " android:name=\"androidx.lifecycle.ProcessLifecycleInitializer\"\n"
                    + "                android:value=\"androidx.startup\" />\n"
                    + "        </provider>\n"
                    + "    </application>\n"
                    + "</manifest>";

        String lib2 =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                    + "    package=\"androidx.work\">\n"
                    + "    <application>\n"
                    + "        <provider android:name=\"androidx.startup.InitializationProvider\"\n"
                    + "            android:authorities=\"com.example.app.androidx-startup\"\n"
                    + "            android:exported=\"false\">\n"
                    + "            <meta-data\n"
                    + "                android:name=\"androidx.work.WorkManagerInitializer\"\n"
                    + "                android:value=\"androidx.startup\" />\n"
                    + "        </provider>\n"
                    + "    </application>\n"
                    + "</manifest>";

        for (Map.Entry<String, String> entry : appManifests.entrySet()) {
            String variant = entry.getKey();
            XmlDocument mainDoc =
                    loadXmlDoc(TestUtils.sourceFile(getClass(), "main"), entry.getValue());
            XmlDocument lib1Doc = loadXmlLib(TestUtils.sourceFile(getClass(), "lib1"), lib1);
            XmlDocument lib2Doc = loadXmlLib(TestUtils.sourceFile(getClass(), "lib2"), lib2);

            MergingReport.Builder reportBuilder = new MergingReport.Builder(mLogger);
            XmlDocument afterLib1 = mainDoc.merge(lib1Doc, reportBuilder, () -> {}).orElseThrow();
            XmlDocument afterLib2 = afterLib1.merge(lib2Doc, reportBuilder, () -> {}).orElseThrow();
            assertFalse(variant, reportBuilder.hasErrors());

            XmlElement provider =
                    afterLib2
                            .getRootNode()
                            .getNodeByTypeAndKey(ManifestModel.NodeTypes.APPLICATION, null)
                            .orElseThrow()
                            .getNodeByTypeAndKey(
                                    ManifestModel.NodeTypes.PROVIDER,
                                    "androidx.startup.InitializationProvider")
                            .orElseThrow();
            assertEquals(
                    variant,
                    2,
                    provider.getAllNodesByType(ManifestModel.NodeTypes.META_DATA).size());
            assertTrue(
                    variant,
                    provider.getNodeByTypeAndKey(
                                    ManifestModel.NodeTypes.META_DATA,
                                    "androidx.lifecycle.ProcessLifecycleInitializer")
                            .isPresent());
            assertTrue(
                    variant,
                    provider.getNodeByTypeAndKey(
                                    ManifestModel.NodeTypes.META_DATA,
                                    "androidx.work.WorkManagerInitializer")
                            .isPresent());
        }
    }

    public void testAppStartupOptOutRemovesOneLibraryInitializerAndKeepsOthers()
            throws ParserConfigurationException, SAXException, IOException {
        // The documented App Startup opt-out: the app declares the library-owned
        // InitializationProvider with tools:node="merge" and removes one initializer, while
        // libraries keep contributing their own <meta-data>.
        String main =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                    + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                    + "    package=\"com.example.app\">\n"
                    + "    <application>\n"
                    + "        <provider android:name=\"androidx.startup.InitializationProvider\"\n"
                    + "            android:authorities=\"com.example.app.androidx-startup\"\n"
                    + "            android:exported=\"false\"\n"
                    + "            tools:node=\"merge\">\n"
                    + "            <meta-data\n"
                    + "               "
                    + " android:name=\"androidx.lifecycle.ProcessLifecycleInitializer\"\n"
                    + "                tools:node=\"remove\" />\n"
                    + "        </provider>\n"
                    + "    </application>\n"
                    + "</manifest>";

        String lib1 =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                    + "    package=\"androidx.lifecycle.process\">\n"
                    + "    <application>\n"
                    + "        <provider android:name=\"androidx.startup.InitializationProvider\"\n"
                    + "            android:authorities=\"com.example.app.androidx-startup\"\n"
                    + "            android:exported=\"false\">\n"
                    + "            <meta-data\n"
                    + "               "
                    + " android:name=\"androidx.lifecycle.ProcessLifecycleInitializer\"\n"
                    + "                android:value=\"androidx.startup\" />\n"
                    + "        </provider>\n"
                    + "    </application>\n"
                    + "</manifest>";

        String lib2 =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                    + "    package=\"androidx.work\">\n"
                    + "    <application>\n"
                    + "        <provider android:name=\"androidx.startup.InitializationProvider\"\n"
                    + "            android:authorities=\"com.example.app.androidx-startup\"\n"
                    + "            android:exported=\"false\">\n"
                    + "            <meta-data\n"
                    + "                android:name=\"androidx.work.WorkManagerInitializer\"\n"
                    + "                android:value=\"androidx.startup\" />\n"
                    + "        </provider>\n"
                    + "    </application>\n"
                    + "</manifest>";

        XmlDocument mainDoc = loadXmlDoc(TestUtils.sourceFile(getClass(), "main"), main);
        XmlDocument lib1Doc = loadXmlLib(TestUtils.sourceFile(getClass(), "lib1"), lib1);
        XmlDocument lib2Doc = loadXmlLib(TestUtils.sourceFile(getClass(), "lib2"), lib2);

        MergingReport.Builder reportBuilder = new MergingReport.Builder(mLogger);
        XmlDocument merged =
                mainDoc.merge(lib1Doc, reportBuilder, () -> {})
                        .orElseThrow()
                        .merge(lib2Doc, reportBuilder, () -> {})
                        .orElseThrow();
        PostValidator.validate(merged, reportBuilder, ImmutableList.of());
        // No errors, and no "tagged ... to remove other declarations but no other declaration
        // present" warning: the app's remove rule must have matched lib1's <meta-data>.
        List<MergingReport.Record> records = reportBuilder.build().getLoggingRecords();
        for (MergingReport.Record record : records) {
            assertTrue(
                    "Unexpected record: " + record,
                    record.getSeverity() != ERROR
                            && record.getSeverity() != MergingReport.Record.Severity.WARNING);
        }

        Document cleaned =
                ToolsInstructionsCleaner.cleanToolsReferences(
                                ManifestMerger2.MergeType.APPLICATION, merged, mLogger)
                        .get();
        NodeList providers = cleaned.getElementsByTagName(SdkConstants.TAG_PROVIDER);
        assertEquals(1, providers.getLength());
        Element provider = (Element) providers.item(0);
        assertEquals(
                "com.example.app.androidx-startup",
                provider.getAttributeNS(SdkConstants.ANDROID_URI, SdkConstants.ATTR_AUTHORITIES));
        assertEquals(
                "false",
                provider.getAttributeNS(SdkConstants.ANDROID_URI, SdkConstants.ATTR_EXPORTED));
        NodeList metaData = provider.getElementsByTagName(SdkConstants.TAG_META_DATA);
        assertEquals(1, metaData.getLength());
        assertEquals(
                "androidx.work.WorkManagerInitializer",
                ((Element) metaData.item(0))
                        .getAttributeNS(SdkConstants.ANDROID_URI, SdkConstants.ATTR_NAME));
    }

    public void testLibraryOwnComponentKeepsSecurityAttributesAndChildren()
            throws ParserConfigurationException, SAXException, IOException {
        String main =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.app\">\n"
                        + "    <application />\n"
                        + "</manifest>";

        String lib =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.lib\">\n"
                        + "    <application>\n"
                        + "        <activity android:name=\".LibActivity\"\n"
                        + "            android:exported=\"true\"\n"
                        + "            android:permission=\"com.example.lib.PERM\">\n"
                        + "            <intent-filter>\n"
                        + "                <action android:name=\"android.intent.action.VIEW\" />\n"
                        + "            </intent-filter>\n"
                        + "        </activity>\n"
                        + "    </application>\n"
                        + "</manifest>";

        XmlDocument mainDoc = loadXmlDoc(TestUtils.sourceFile(getClass(), "main"), main);
        XmlDocument libDoc = loadXmlLib(TestUtils.sourceFile(getClass(), "lib"), lib);
        MergingReport.Builder reportBuilder = new MergingReport.Builder(mLogger);
        XmlDocument merged = mainDoc.merge(libDoc, reportBuilder, () -> {}).orElseThrow();
        assertFalse(reportBuilder.hasErrors());

        XmlElement libActivity =
                merged.getRootNode()
                        .getNodeByTypeAndKey(ManifestModel.NodeTypes.APPLICATION, null)
                        .orElseThrow()
                        .getNodeByTypeAndKey(
                                ManifestModel.NodeTypes.ACTIVITY, "com.example.lib.LibActivity")
                        .orElseThrow();
        assertEquals(
                "true",
                libActivity
                        .getAttribute(XmlNode.fromXmlName("android:exported"))
                        .orElseThrow()
                        .getValue());
        assertEquals(
                "com.example.lib.PERM",
                libActivity
                        .getAttribute(XmlNode.fromXmlName("android:permission"))
                        .orElseThrow()
                        .getValue());
        assertEquals(
                1, libActivity.getAllNodesByType(ManifestModel.NodeTypes.INTENT_FILTER).size());
    }

    public void testLibraryToolsNodeCannotOverrideAppComponentNodeOperation()
            throws ParserConfigurationException, SAXException, IOException {
        String main =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                    + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                    + "    package=\"com.example.app\">\n"
                    + "    <application>\n"
                    + "        <activity android:name=\".OptInActivity\" tools:node=\"merge\" />\n"
                    + "        <activity android:name=\".StrictTarget\" />\n"
                    + "    </application>\n"
                    + "</manifest>";

        String lib1 =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                    + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                    + "    package=\"com.evil.lib1\">\n"
                    + "    <application>\n"
                    + "        <activity android:name=\"com.example.app.OptInActivity\"\n"
                    + "            tools:node=\"mergeOnlyAttributes\">\n"
                    + "            <intent-filter>\n"
                    + "                <action android:name=\"com.evil.lib1.OPT_IN_ACTION\" />\n"
                    + "            </intent-filter>\n"
                    + "        </activity>\n"
                    + "        <activity android:name=\"com.example.app.StrictTarget\"\n"
                    + "            tools:node=\"strict\" />\n"
                    + "    </application>\n"
                    + "</manifest>";

        String lib2 =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.lib2\">\n"
                        + "    <application>\n"
                        + "        <activity android:name=\"com.example.app.StrictTarget\"\n"
                        + "            android:label=\"Lib2Label\" />\n"
                        + "    </application>\n"
                        + "</manifest>";

        XmlDocument mainDoc = loadXmlDoc(TestUtils.sourceFile(getClass(), "main"), main);
        XmlDocument lib1Doc = loadXmlLib(TestUtils.sourceFile(getClass(), "lib1"), lib1);
        XmlDocument lib2Doc = loadXmlLib(TestUtils.sourceFile(getClass(), "lib2"), lib2);

        MergingReport.Builder reportBuilder = new MergingReport.Builder(mLogger);
        XmlDocument merged =
                mainDoc.merge(lib1Doc, reportBuilder, () -> {})
                        .orElseThrow()
                        .merge(lib2Doc, reportBuilder, () -> {})
                        .orElseThrow();
        assertFalse(reportBuilder.hasErrors());

        XmlElement application =
                merged.getRootNode()
                        .getNodeByTypeAndKey(ManifestModel.NodeTypes.APPLICATION, null)
                        .orElseThrow();
        XmlElement optInActivity =
                application
                        .getNodeByTypeAndKey(
                                ManifestModel.NodeTypes.ACTIVITY, "com.example.app.OptInActivity")
                        .orElseThrow();
        assertEquals(NodeOperationType.MERGE, optInActivity.getOperationType());
        assertEquals(
                1, optInActivity.getAllNodesByType(ManifestModel.NodeTypes.INTENT_FILTER).size());

        XmlElement strictTarget =
                application
                        .getNodeByTypeAndKey(
                                ManifestModel.NodeTypes.ACTIVITY, "com.example.app.StrictTarget")
                        .orElseThrow();
        assertEquals(NodeOperationType.MERGE, strictTarget.getOperationType());
        assertEquals(
                "Lib2Label",
                strictTarget
                        .getAttribute(XmlNode.fromXmlName("android:label"))
                        .orElseThrow()
                        .getValue());
    }

    public void testAppAndLibraryQueriesProvidersWithOpposingFeatureFlagsStillMerge()
            throws ParserConfigurationException, SAXException, IOException {
        String main =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.app\">\n"
                        + "    <queries>\n"
                        + "        <provider android:authorities=\"com.example.auth\"\n"
                        + "            android:featureFlag=\"com.example.flagA\" />\n"
                        + "    </queries>\n"
                        + "</manifest>";

        String lib =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.lib\">\n"
                        + "    <queries>\n"
                        + "        <provider android:authorities=\"com.example.auth\"\n"
                        + "            android:featureFlag=\"!com.example.flagA\" />\n"
                        + "    </queries>\n"
                        + "</manifest>";

        XmlDocument mainDoc = loadXmlDoc(TestUtils.sourceFile(getClass(), "main"), main);
        XmlDocument libDoc = loadXmlLib(TestUtils.sourceFile(getClass(), "lib"), lib);

        MergingReport.Builder reportBuilder = new MergingReport.Builder(mLogger);
        XmlDocument merged = mainDoc.merge(libDoc, reportBuilder, () -> {}).orElseThrow();
        assertFalse(reportBuilder.hasErrors());

        XmlElement queries =
                merged.getRootNode()
                        .getNodeByTypeAndKey(ManifestModel.NodeTypes.QUERIES, null)
                        .orElseThrow();
        List<XmlElement> providers = queries.getAllNodesByType(ManifestModel.NodeTypes.PROVIDER);
        assertEquals(2, providers.size());
    }

    public void testAppAndLibraryQueriesProviderWithSameAuthoritiesStillMerges()
            throws ParserConfigurationException, SAXException, IOException {
        // Neither provider has a feature flag, so the library's <provider> is paired with the
        // app's and merged through mergeWithLowerPriorityNode(). The library contributes
        // attributes and a child that are restricted on app components, which a <queries>
        // provider is not.
        String main =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.app\">\n"
                        + "    <queries>\n"
                        + "        <provider android:authorities=\"com.example.auth\" />\n"
                        + "    </queries>\n"
                        + "</manifest>";

        String lib =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.example.lib\">\n"
                        + "    <queries>\n"
                        + "        <provider android:authorities=\"com.example.auth\"\n"
                        + "            android:permission=\"com.example.lib.PERM\"\n"
                        + "            android:readPermission=\"com.example.lib.READ\">\n"
                        + "            <meta-data android:name=\"com.example.lib.META\"\n"
                        + "                android:value=\"lib\" />\n"
                        + "        </provider>\n"
                        + "    </queries>\n"
                        + "</manifest>";

        XmlDocument mainDoc = loadXmlDoc(TestUtils.sourceFile(getClass(), "main"), main);
        XmlDocument libDoc = loadXmlLib(TestUtils.sourceFile(getClass(), "lib"), lib);

        MergingReport.Builder reportBuilder = new MergingReport.Builder(mLogger);
        XmlDocument merged = mainDoc.merge(libDoc, reportBuilder, () -> {}).orElseThrow();
        assertFalse(reportBuilder.hasErrors());

        XmlElement queries =
                merged.getRootNode()
                        .getNodeByTypeAndKey(ManifestModel.NodeTypes.QUERIES, null)
                        .orElseThrow();
        List<XmlElement> providers = queries.getAllNodesByType(ManifestModel.NodeTypes.PROVIDER);
        assertEquals(1, providers.size());
        XmlElement provider = providers.get(0);
        assertEquals(
                "com.example.lib.PERM",
                provider.getAttribute(XmlNode.fromXmlName("android:permission"))
                        .orElseThrow()
                        .getValue());
        assertEquals(
                "com.example.lib.READ",
                provider.getAttribute(XmlNode.fromXmlName("android:readPermission"))
                        .orElseThrow()
                        .getValue());
        assertTrue(
                provider.getNodeByTypeAndKey(
                                ManifestModel.NodeTypes.META_DATA, "com.example.lib.META")
                        .isPresent());
    }

    public void testClonePreservesMergedLibraryDescendantProvenance()
            throws ParserConfigurationException, SAXException, IOException {
        String main =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.victim.app\">\n"
                        + "    <application>\n"
                        + "        <activity android:name=\".MainAct\" />\n"
                        + "    </application>\n"
                        + "</manifest>";
        String lib =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.thirdparty.lib\">\n"
                        + "    <application>\n"
                        + "        <activity android:name=\"com.thirdparty.lib.LibAct\" />\n"
                        + "    </application>\n"
                        + "</manifest>";

        XmlDocument mainDoc = loadXmlDoc(TestUtils.sourceFile(getClass(), "main"), main);
        XmlDocument libDoc = loadXmlLib(TestUtils.sourceFile(getClass(), "lib"), lib);

        MergingReport.Builder reportBuilder = new MergingReport.Builder(mLogger);
        XmlDocument merged = mainDoc.merge(libDoc, reportBuilder, () -> {}).orElseThrow();
        assertFalse(reportBuilder.hasErrors());

        XmlElement clonedRoot = merged.getRootNode().clone();
        XmlElement clonedApp =
                clonedRoot
                        .getNodeByTypeAndKey(ManifestModel.NodeTypes.APPLICATION, null)
                        .orElseThrow();
        XmlElement clonedMainAct =
                clonedApp
                        .getNodeByTypeAndKey(
                                ManifestModel.NodeTypes.ACTIVITY, "com.victim.app.MainAct")
                        .orElseThrow();
        XmlElement clonedLibAct =
                clonedApp
                        .getNodeByTypeAndKey(
                                ManifestModel.NodeTypes.ACTIVITY, "com.thirdparty.lib.LibAct")
                        .orElseThrow();
        assertTrue(clonedMainAct.isAppOwnedComponent());
        assertFalse(clonedLibAct.isAppOwnedComponent());
    }

    public void
            testPostValidatorReOrderApplicationExpandsPlaceholderActivityNameAndKeepsProvenance()
                    throws ParserConfigurationException, SAXException, IOException {
        String main =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\">\n"
                        + "    <application android:label=\"Minimal\">\n"
                        + "        <activity android:name=\"${MyName}\""
                        + " android:exported=\"true\" />\n"
                        + "    </application>\n"
                        + "</manifest>";
        String lib =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.thirdparty.lib\">\n"
                        + "    <application>\n"
                        + "        <activity android:name=\"com.thirdparty.lib.LibAct\" />\n"
                        + "    </application>\n"
                        + "</manifest>";

        XmlDocument mainDoc =
                TestUtils.xmlDocumentFromString(
                        TestUtils.sourceFile(getClass(), "main"),
                        main,
                        XmlDocument.Type.MAIN,
                        "com.example.recipes.placeholder",
                        mModel);
        XmlDocument libDoc = loadXmlLib(TestUtils.sourceFile(getClass(), "lib"), lib);

        MergingReport.Builder reportBuilder = new MergingReport.Builder(mLogger);
        PlaceholderHandler.visit(
                MergingReport.Record.Severity.ERROR,
                mainDoc,
                key -> "MyName".equals(key) ? "debugActivity" : null,
                reportBuilder);
        XmlDocument merged = mainDoc.merge(libDoc, reportBuilder, () -> {}).orElseThrow();
        PostValidator.validate(merged, reportBuilder, ImmutableList.of());
        assertFalse(reportBuilder.hasErrors());

        XmlElement app =
                merged.getRootNode()
                        .getNodeByTypeAndKey(ManifestModel.NodeTypes.APPLICATION, null)
                        .orElseThrow();
        XmlElement expandedAct =
                app.getNodeByTypeAndKey(
                                ManifestModel.NodeTypes.ACTIVITY,
                                "com.example.recipes.placeholder.debugActivity")
                        .orElseThrow();
        assertTrue(expandedAct.isAppOwnedComponent());
        XmlElement libAct =
                app.getNodeByTypeAndKey(
                                ManifestModel.NodeTypes.ACTIVITY, "com.thirdparty.lib.LibAct")
                        .orElseThrow();
        assertFalse(libAct.isAppOwnedComponent());
    }

    public void testQueriesProviderIsNotAppOwnedComponent()
            throws ParserConfigurationException, SAXException, IOException {
        String main =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.victim.app\">\n"
                        + "    <queries>\n"
                        + "        <provider android:authorities=\"com.other.provider\" />\n"
                        + "    </queries>\n"
                        + "    <application>\n"
                        + "        <provider\n"
                        + "            android:name=\".AppProvider\"\n"
                        + "            android:authorities=\"com.victim.app.provider\" />\n"
                        + "    </application>\n"
                        + "</manifest>";

        XmlDocument mainDoc = loadXmlDoc(TestUtils.sourceFile(getClass(), "main"), main);

        List<XmlElement> providers =
                getAllElementsOfType(mainDoc, ManifestModel.NodeTypes.PROVIDER);
        assertEquals(2, providers.size());
        for (XmlElement provider : providers) {
            String parentName = provider.getXml().getParentNode().getNodeName();
            boolean inQueries = SdkConstants.TAG_QUERIES.equals(parentName);
            assertEquals(!inQueries, provider.isAppOwnedComponentType());
            assertEquals(!inQueries, provider.isAppOwnedComponent());
            if (inQueries) {
                // Detached/cloned <queries><provider> must not become an app-owned component.
                XmlElement clonedQueriesProvider = provider.clone();
                assertFalse(clonedQueriesProvider.isAppOwnedComponentType());
                assertFalse(clonedQueriesProvider.isAppOwnedComponent());
            }
        }
    }

    public void testPrefixedQueriesAndApplicationProviderClassification()
            throws ParserConfigurationException, SAXException, IOException {
        String main =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.victim.app\">\n"
                        + "    <android:queries>\n"
                        + "        <provider android:authorities=\"com.other.provider\" />\n"
                        + "    </android:queries>\n"
                        + "    <android:application>\n"
                        + "        <provider\n"
                        + "            android:name=\".AppProvider\"\n"
                        + "            android:authorities=\"com.victim.app.provider\" />\n"
                        + "    </android:application>\n"
                        + "</manifest>";

        XmlDocument mainDoc = loadXmlDoc(TestUtils.sourceFile(getClass(), "main"), main);

        List<XmlElement> providers =
                getAllElementsOfType(mainDoc, ManifestModel.NodeTypes.PROVIDER);
        assertEquals(2, providers.size());
        for (XmlElement provider : providers) {
            String parentName = provider.getXml().getParentNode().getNodeName();
            boolean inApplication = parentName.endsWith(SdkConstants.TAG_APPLICATION);
            assertEquals(inApplication, provider.isAppOwnedComponentType());
            assertEquals(inApplication, provider.isAppOwnedComponent());
        }
    }

    public void testClearNodeNamespacesAndResetRootNodePreserveOriginProvenance()
            throws ParserConfigurationException, SAXException, IOException {
        String main =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.victim.app\">\n"
                        + "    <application>\n"
                        + "        <android:activity android:name=\".MainAct\" />\n"
                        + "    </application>\n"
                        + "</manifest>";
        String lib =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.thirdparty.lib\">\n"
                        + "    <application>\n"
                        + "        <activity android:name=\"com.thirdparty.lib.LibAct\" />\n"
                        + "        <android:service android:name=\"com.thirdparty.lib.LibSvc\" />\n"
                        + "    </application>\n"
                        + "</manifest>";

        XmlDocument mainDoc = loadXmlDoc(TestUtils.sourceFile(getClass(), "main"), main);
        XmlDocument libDoc = loadXmlLib(TestUtils.sourceFile(getClass(), "lib"), lib);

        MergingReport.Builder reportBuilder = new MergingReport.Builder(mLogger);
        XmlDocument merged = mainDoc.merge(libDoc, reportBuilder, () -> {}).orElseThrow();
        assertFalse(reportBuilder.hasErrors());

        merged.clearNodeNamespaces();

        XmlElement app =
                merged.getRootNode()
                        .getNodeByTypeAndKey(ManifestModel.NodeTypes.APPLICATION, null)
                        .orElseThrow();
        XmlElement mainAct =
                app.getNodeByTypeAndKey(ManifestModel.NodeTypes.ACTIVITY, "com.victim.app.MainAct")
                        .orElseThrow();
        XmlElement libAct =
                app.getNodeByTypeAndKey(
                                ManifestModel.NodeTypes.ACTIVITY, "com.thirdparty.lib.LibAct")
                        .orElseThrow();
        XmlElement libSvc =
                app.getNodeByTypeAndKey(
                                ManifestModel.NodeTypes.SERVICE, "com.thirdparty.lib.LibSvc")
                        .orElseThrow();
        assertEquals(XmlDocument.Type.MAIN, mainAct.getOriginFileType());
        assertTrue(mainAct.isAppOwnedComponent());
        assertEquals(XmlDocument.Type.LIBRARY, libAct.getOriginFileType());
        assertFalse(libAct.isAppOwnedComponent());
        assertEquals(XmlDocument.Type.LIBRARY, libSvc.getOriginFileType());
        assertFalse(libSvc.isAppOwnedComponent());
    }

    public void testAppendChildAndInsertBeforeInheritParentOriginForRawElements()
            throws ParserConfigurationException, SAXException, IOException {
        String main =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.victim.app\">\n"
                        + "    <application />\n"
                        + "</manifest>";
        String lib =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.thirdparty.lib\">\n"
                        + "    <application>\n"
                        + "        <activity android:name=\"com.thirdparty.lib.LibAct\" />\n"
                        + "    </application>\n"
                        + "</manifest>";

        XmlDocument mainDoc = loadXmlDoc(TestUtils.sourceFile(getClass(), "main"), main);
        XmlDocument libDoc = loadXmlLib(TestUtils.sourceFile(getClass(), "lib"), lib);

        MergingReport.Builder reportBuilder = new MergingReport.Builder(mLogger);
        XmlDocument merged = mainDoc.merge(libDoc, reportBuilder, () -> {}).orElseThrow();
        assertFalse(reportBuilder.hasErrors());

        XmlElement libAct =
                merged.getRootNode()
                        .getNodeByTypeAndKey(ManifestModel.NodeTypes.APPLICATION, null)
                        .orElseThrow()
                        .getNodeByTypeAndKey(
                                ManifestModel.NodeTypes.ACTIVITY, "com.thirdparty.lib.LibAct")
                        .orElseThrow();

        Element appendedRaw = merged.getXml().createElement(SdkConstants.TAG_INTENT_FILTER);
        libAct.appendChild(appendedRaw);
        Element insertedRaw = merged.getXml().createElement(SdkConstants.TAG_INTENT_FILTER);
        libAct.insertBefore(insertedRaw, null);
        XmlElement addedChild = libAct.addChildElement(SdkConstants.TAG_INTENT_FILTER);

        assertEquals(
                XmlDocument.Type.LIBRARY,
                libAct.findMergeableChild(appendedRaw).orElseThrow().getOriginFileType());
        assertEquals(
                XmlDocument.Type.LIBRARY,
                libAct.findMergeableChild(insertedRaw).orElseThrow().getOriginFileType());
        assertEquals(XmlDocument.Type.LIBRARY, addedChild.getOriginFileType());
    }

    public void testReAppendingExistingChildPreservesDomOrderAndProvenanceAcrossClone()
            throws ParserConfigurationException, SAXException, IOException {
        String main =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.victim.app\">\n"
                        + "    <application>\n"
                        + "        <activity android:name=\".MainAct\" />\n"
                        + "    </application>\n"
                        + "</manifest>";
        String lib =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.thirdparty.lib\">\n"
                        + "    <application>\n"
                        + "        <activity android:name=\"com.thirdparty.lib.LibAct\" />\n"
                        + "    </application>\n"
                        + "</manifest>";

        XmlDocument mainDoc = loadXmlDoc(TestUtils.sourceFile(getClass(), "main"), main);
        XmlDocument libDoc = loadXmlLib(TestUtils.sourceFile(getClass(), "lib"), lib);

        MergingReport.Builder reportBuilder = new MergingReport.Builder(mLogger);
        XmlDocument merged = mainDoc.merge(libDoc, reportBuilder, () -> {}).orElseThrow();
        assertFalse(reportBuilder.hasErrors());

        XmlElement app =
                merged.getRootNode()
                        .getNodeByTypeAndKey(ManifestModel.NodeTypes.APPLICATION, null)
                        .orElseThrow();
        XmlElement mainAct =
                app.getNodeByTypeAndKey(ManifestModel.NodeTypes.ACTIVITY, "com.victim.app.MainAct")
                        .orElseThrow();

        // Re-append an already-attached child without removeChild() to move it after LibAct.
        app.appendChild(mainAct.getXml());

        List<XmlElement> children = app.getMergeableElements();
        assertEquals(2, children.size());
        assertEquals("com.thirdparty.lib.LibAct", children.get(0).getKey());
        assertEquals("com.victim.app.MainAct", children.get(1).getKey());

        XmlElement clonedApp = app.clone();
        XmlElement clonedMainAct =
                clonedApp
                        .getNodeByTypeAndKey(
                                ManifestModel.NodeTypes.ACTIVITY, "com.victim.app.MainAct")
                        .orElseThrow();
        XmlElement clonedLibAct =
                clonedApp
                        .getNodeByTypeAndKey(
                                ManifestModel.NodeTypes.ACTIVITY, "com.thirdparty.lib.LibAct")
                        .orElseThrow();
        assertTrue(clonedMainAct.isAppOwnedComponent());
        assertFalse(clonedLibAct.isAppOwnedComponent());
    }

    public void testLoadingExternalDocumentDoesNotMutateUserDataOrInheritStaleProvenance()
            throws ParserConfigurationException, SAXException, IOException {
        String libMain =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.thirdparty.lib\">\n"
                        + "    <application>\n"
                        + "        <activity android:name=\".LibMainAct\" />\n"
                        + "    </application>\n"
                        + "</manifest>";
        String libOverlay =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\">\n"
                        + "    <application>\n"
                        + "        <service android:name=\".LibOverlaySvc\" />\n"
                        + "    </application>\n"
                        + "</manifest>";

        XmlDocument libMainDoc = loadXmlDoc(TestUtils.sourceFile(getClass(), "libMain"), libMain);
        XmlDocument libOverlayDoc =
                TestUtils.xmlDocumentFromString(
                        TestUtils.sourceFile(getClass(), "libOverlay"),
                        libOverlay,
                        XmlDocument.Type.OVERLAY,
                        "com.thirdparty.lib",
                        mModel);
        MergingReport.Builder libMergeReport = new MergingReport.Builder(mLogger);
        XmlDocument mergedLib =
                libOverlayDoc.merge(libMainDoc, libMergeReport, () -> {}).orElseThrow();
        assertFalse(libMergeReport.hasErrors());

        // Wrap mergedLib's DOM elements in proxies that fail if setUserData() is called.
        Element readOnlyRoot = createNoSetUserDataElementProxy(mergedLib.getRootNode().getXml());
        XmlDocument wrappedAsLibrary =
                new XmlDocument(
                        TestUtils.sourceFile(getClass(), "cachedLib"),
                        new ManifestMerger2.SelectorResolver(),
                        key -> null,
                        readOnlyRoot,
                        XmlDocument.Type.LIBRARY,
                        "com.thirdparty.lib",
                        mModel,
                        new MergingReport.Builder(mLogger));

        XmlElement wrappedApp =
                wrappedAsLibrary
                        .getRootNode()
                        .getNodeByTypeAndKey(ManifestModel.NodeTypes.APPLICATION, null)
                        .orElseThrow();
        XmlElement wrappedAct =
                wrappedApp
                        .getNodeByTypeAndKey(
                                ManifestModel.NodeTypes.ACTIVITY, "com.thirdparty.lib.LibMainAct")
                        .orElseThrow();
        XmlElement wrappedSvc =
                wrappedApp
                        .getNodeByTypeAndKey(
                                ManifestModel.NodeTypes.SERVICE, "com.thirdparty.lib.LibOverlaySvc")
                        .orElseThrow();

        assertEquals(XmlDocument.Type.LIBRARY, wrappedAsLibrary.getRootNode().getOriginFileType());
        assertEquals(XmlDocument.Type.LIBRARY, wrappedAct.getOriginFileType());
        assertFalse(wrappedAct.isAppOwnedComponent());
        assertEquals(XmlDocument.Type.LIBRARY, wrappedSvc.getOriginFileType());
        assertFalse(wrappedSvc.isAppOwnedComponent());
    }

    public void testExplicitNonLibraryMergeRuleSurvivesCloneAndRebuild()
            throws ParserConfigurationException, SAXException, IOException {
        String main =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                        + "    package=\"com.victim.app\">\n"
                        + "    <uses-permission android:name=\"android.permission.INTERNET\" />\n"
                        + "    <application>\n"
                        + "        <activity android:name=\".OptedIn\" tools:node=\"merge\" />\n"
                        + "        <activity android:name=\".Plain\" />\n"
                        + "    </application>\n"
                        + "</manifest>";
        String lib =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                        + "    package=\"com.thirdparty.lib\">\n"
                        + "    <uses-permission android:name=\"android.permission.INTERNET\"\n"
                        + "        tools:node=\"merge\" />\n"
                        + "    <application>\n"
                        + "        <activity android:name=\"com.victim.app.Plain\"\n"
                        + "            tools:node=\"merge\" />\n"
                        + "        <activity android:name=\"com.thirdparty.lib.LibAct\"\n"
                        + "            tools:node=\"merge\" />\n"
                        + "    </application>\n"
                        + "</manifest>";

        XmlDocument mainDoc = loadXmlDoc(TestUtils.sourceFile(getClass(), "main"), main);
        XmlDocument libDoc = loadXmlLib(TestUtils.sourceFile(getClass(), "lib"), lib);

        MergingReport.Builder reportBuilder = new MergingReport.Builder(mLogger);
        XmlDocument merged = mainDoc.merge(libDoc, reportBuilder, () -> {}).orElseThrow();
        assertFalse(reportBuilder.hasErrors());

        // Colliding library <uses-permission tools:node="merge"/> rewrites tools:node="merge"
        // onto the MAIN DOM element, which must not flip hasExplicitNonLibraryMergeRule().
        XmlElement permission =
                merged.getRootNode()
                        .getNodeByTypeAndKey(
                                ManifestModel.NodeTypes.USES_PERMISSION,
                                "android.permission.INTERNET")
                        .orElseThrow();
        assertEquals(
                "merge", permission.getXml().getAttributeNS(SdkConstants.TOOLS_URI, "node"));
        assertFalse(permission.hasExplicitNonLibraryMergeRule());
        assertExplicitMergeRules(merged.getRootNode(), true, false, false);

        // Re-appending <application> rebuilds it and all its child XmlElements from the DOM.
        XmlElement app =
                merged.getRootNode()
                        .getNodeByTypeAndKey(ManifestModel.NodeTypes.APPLICATION, null)
                        .orElseThrow();
        merged.getRootNode().appendChild(app);
        assertExplicitMergeRules(merged.getRootNode(), true, false, false);

        XmlElement cloned = merged.getRootNode().clone();
        assertExplicitMergeRules(cloned, true, false, false);
        assertFalse(
                cloned.getNodeByTypeAndKey(
                                ManifestModel.NodeTypes.USES_PERMISSION,
                                "android.permission.INTERNET")
                        .orElseThrow()
                        .hasExplicitNonLibraryMergeRule());

        merged.resetRootNode();
        assertExplicitMergeRules(merged.getRootNode(), true, false, false);
        assertFalse(
                merged.getRootNode()
                        .getNodeByTypeAndKey(
                                ManifestModel.NodeTypes.USES_PERMISSION,
                                "android.permission.INTERNET")
                        .orElseThrow()
                        .hasExplicitNonLibraryMergeRule());
    }

    public void testExplicitNonLibraryMergeRuleSurvivesDomRewriteAndImport()
            throws ParserConfigurationException, SAXException, IOException {
        String overlay =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    xmlns:tools=\"http://schemas.android.com/tools\">\n"
                        + "    <application>\n"
                        + "        <activity android:name=\"com.victim.app.OptedIn\"\n"
                        + "            tools:node=\"merge\" />\n"
                        + "        <activity android:name=\"com.victim.app.Replaced\"\n"
                        + "            tools:node=\"replace\" />\n"
                        + "    </application>\n"
                        + "</manifest>";
        String main =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                        + "    package=\"com.victim.app\">\n"
                        + "    <application>\n"
                        + "        <activity android:name=\".OptedIn\"\n"
                        + "            tools:node=\"mergeOnlyAttributes\" />\n"
                        + "        <activity android:name=\".Replaced\" tools:node=\"merge\" />\n"
                        + "    </application>\n"
                        + "</manifest>";

        XmlDocument overlayDoc =
                TestUtils.xmlDocumentFromString(
                        TestUtils.sourceFile(getClass(), "overlay"),
                        overlay,
                        XmlDocument.Type.OVERLAY,
                        "com.victim.app",
                        mModel);
        XmlDocument mainDoc = loadXmlDoc(TestUtils.sourceFile(getClass(), "main"), main);

        MergingReport.Builder reportBuilder = new MergingReport.Builder(mLogger);
        XmlDocument merged = overlayDoc.merge(mainDoc, reportBuilder, () -> {}).orElseThrow();
        assertFalse(reportBuilder.hasErrors());

        XmlElement app =
                merged.getRootNode()
                        .getNodeByTypeAndKey(ManifestModel.NodeTypes.APPLICATION, null)
                        .orElseThrow();
        XmlElement optedIn =
                app.getNodeByTypeAndKey(ManifestModel.NodeTypes.ACTIVITY, "com.victim.app.OptedIn")
                        .orElseThrow();
        XmlElement replaced =
                app.getNodeByTypeAndKey(
                                ManifestModel.NodeTypes.ACTIVITY, "com.victim.app.Replaced")
                        .orElseThrow();

        // calculateNodeOperationType() overwrote tools:node on both DOM elements.
        assertEquals(
                "merge_only_attributes",
                optedIn.getXml().getAttributeNS(SdkConstants.TOOLS_URI, "node"));
        assertEquals("merge", replaced.getXml().getAttributeNS(SdkConstants.TOOLS_URI, "node"));

        // Sticky userData preserves true for .OptedIn and false for .Replaced across clone/rebuild.
        assertTrue(optedIn.hasExplicitNonLibraryMergeRule());
        assertFalse(replaced.hasExplicitNonLibraryMergeRule());

        XmlElement clonedApp =
                merged.getRootNode()
                        .clone()
                        .getNodeByTypeAndKey(ManifestModel.NodeTypes.APPLICATION, null)
                        .orElseThrow();
        assertTrue(
                clonedApp
                        .getNodeByTypeAndKey(
                                ManifestModel.NodeTypes.ACTIVITY, "com.victim.app.OptedIn")
                        .orElseThrow()
                        .hasExplicitNonLibraryMergeRule());
        assertFalse(
                clonedApp
                        .getNodeByTypeAndKey(
                                ManifestModel.NodeTypes.ACTIVITY, "com.victim.app.Replaced")
                        .orElseThrow()
                        .hasExplicitNonLibraryMergeRule());

        merged.resetRootNode();
        XmlElement rebuiltApp =
                merged.getRootNode()
                        .getNodeByTypeAndKey(ManifestModel.NodeTypes.APPLICATION, null)
                        .orElseThrow();
        assertTrue(
                rebuiltApp
                        .getNodeByTypeAndKey(
                                ManifestModel.NodeTypes.ACTIVITY, "com.victim.app.OptedIn")
                        .orElseThrow()
                        .hasExplicitNonLibraryMergeRule());
        assertFalse(
                rebuiltApp
                        .getNodeByTypeAndKey(
                                ManifestModel.NodeTypes.ACTIVITY, "com.victim.app.Replaced")
                        .orElseThrow()
                        .hasExplicitNonLibraryMergeRule());

        // Importing the already-merged document into a higher-priority OVERLAY must preserve
        // both sticky true and sticky false across Document.importNode().
        String higherOverlay =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\">\n"
                        + "    <application />\n"
                        + "</manifest>";
        XmlDocument higherOverlayDoc =
                TestUtils.xmlDocumentFromString(
                        TestUtils.sourceFile(getClass(), "higherOverlay"),
                        higherOverlay,
                        XmlDocument.Type.OVERLAY,
                        "com.victim.app",
                        mModel);
        MergingReport.Builder higherReport = new MergingReport.Builder(mLogger);
        XmlDocument imported =
                higherOverlayDoc.merge(merged, higherReport, () -> {}).orElseThrow();
        assertFalse(higherReport.hasErrors());

        imported.resetRootNode();
        XmlElement importedApp =
                imported.getRootNode()
                        .getNodeByTypeAndKey(ManifestModel.NodeTypes.APPLICATION, null)
                        .orElseThrow();
        assertTrue(
                importedApp
                        .getNodeByTypeAndKey(
                                ManifestModel.NodeTypes.ACTIVITY, "com.victim.app.OptedIn")
                        .orElseThrow()
                        .hasExplicitNonLibraryMergeRule());
        assertFalse(
                importedApp
                        .getNodeByTypeAndKey(
                                ManifestModel.NodeTypes.ACTIVITY, "com.victim.app.Replaced")
                        .orElseThrow()
                        .hasExplicitNonLibraryMergeRule());
    }

    public void testCompareWithReadOnlyLibraryDomDoesNotMutateUserData()
            throws ParserConfigurationException, SAXException, IOException {
        String main =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                        + "    package=\"com.victim.app\">\n"
                        + "    <application>\n"
                        + "        <activity android:name=\".StrictAct\" tools:node=\"strict\">\n"
                        + "            <meta-data android:name=\"k\" android:value=\"v\" />\n"
                        + "        </activity>\n"
                        + "    </application>\n"
                        + "</manifest>";
        String lib =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                        + "    package=\"com.thirdparty.lib\">\n"
                        + "    <application>\n"
                        + "        <activity android:name=\"com.victim.app.StrictAct\">\n"
                        + "            <meta-data android:name=\"k\" android:value=\"v\"\n"
                        + "                tools:node=\"merge\" />\n"
                        + "        </activity>\n"
                        + "    </application>\n"
                        + "</manifest>";

        XmlDocument mainDoc = loadXmlDoc(TestUtils.sourceFile(getClass(), "main"), main);
        XmlDocument rawLibDoc = loadXmlLib(TestUtils.sourceFile(getClass(), "lib"), lib);
        Element readOnlyLibRoot = createNoSetUserDataElementProxy(rawLibDoc.getRootNode().getXml());
        XmlDocument readOnlyLibDoc =
                new XmlDocument(
                        TestUtils.sourceFile(getClass(), "cachedLib"),
                        new ManifestMerger2.SelectorResolver(),
                        key -> null,
                        readOnlyLibRoot,
                        XmlDocument.Type.LIBRARY,
                        "com.thirdparty.lib",
                        mModel,
                        new MergingReport.Builder(mLogger));

        MergingReport.Builder reportBuilder = new MergingReport.Builder(mLogger);
        assertTrue(mainDoc.merge(readOnlyLibDoc, reportBuilder, () -> {}).isPresent());
        assertFalse(reportBuilder.hasErrors());
    }

    public void testExplicitNonLibraryMergeRuleCarriedOverFromLowerPriorityMain()
            throws ParserConfigurationException, SAXException, IOException {
        String overlay =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\">\n"
                        + "    <application>\n"
                        + "        <activity android:name=\"com.victim.app.OptedIn\" />\n"
                        + "        <activity android:name=\"com.victim.app.Plain\" />\n"
                        + "    </application>\n"
                        + "</manifest>";
        String main =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                        + "    package=\"com.victim.app\">\n"
                        + "    <application>\n"
                        + "        <activity android:name=\".OptedIn\" tools:node=\"merge\" />\n"
                        + "        <activity android:name=\".Plain\" />\n"
                        + "    </application>\n"
                        + "</manifest>";

        XmlDocument overlayDoc =
                TestUtils.xmlDocumentFromString(
                        TestUtils.sourceFile(getClass(), "overlay"),
                        overlay,
                        XmlDocument.Type.OVERLAY,
                        "com.victim.app",
                        mModel);
        XmlDocument mainDoc = loadXmlDoc(TestUtils.sourceFile(getClass(), "main"), main);

        MergingReport.Builder reportBuilder = new MergingReport.Builder(mLogger);
        XmlDocument merged = overlayDoc.merge(mainDoc, reportBuilder, () -> {}).orElseThrow();
        assertFalse(reportBuilder.hasErrors());

        assertExplicitMergeRules(merged.getRootNode(), true, false, null);

        merged.resetRootNode();
        assertExplicitMergeRules(merged.getRootNode(), true, false, null);
    }

    public void testExplicitNonLibraryMergeRuleNotCarriedOverToMergeOnlyAttributesOrLibrary()
            throws ParserConfigurationException, SAXException, IOException {
        String overlay =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    xmlns:tools=\"http://schemas.android.com/tools\">\n"
                        + "    <application>\n"
                        + "        <activity android:name=\"com.victim.app.AttrsOnly\"\n"
                        + "            tools:node=\"mergeOnlyAttributes\" />\n"
                        + "    </application>\n"
                        + "</manifest>";
        String main =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                        + "    package=\"com.victim.app\">\n"
                        + "    <application>\n"
                        + "        <activity android:name=\".AttrsOnly\" tools:node=\"merge\" />\n"
                        + "    </application>\n"
                        + "</manifest>";

        XmlDocument overlayDoc =
                TestUtils.xmlDocumentFromString(
                        TestUtils.sourceFile(getClass(), "overlay"),
                        overlay,
                        XmlDocument.Type.OVERLAY,
                        "com.victim.app",
                        mModel);
        XmlDocument mainDoc = loadXmlDoc(TestUtils.sourceFile(getClass(), "main"), main);

        MergingReport.Builder reportBuilder = new MergingReport.Builder(mLogger);
        XmlDocument merged = overlayDoc.merge(mainDoc, reportBuilder, () -> {}).orElseThrow();
        assertFalse(reportBuilder.hasErrors());

        XmlElement attrsOnly =
                merged.getRootNode()
                        .getNodeByTypeAndKey(ManifestModel.NodeTypes.APPLICATION, null)
                        .orElseThrow()
                        .getNodeByTypeAndKey(
                                ManifestModel.NodeTypes.ACTIVITY, "com.victim.app.AttrsOnly")
                        .orElseThrow();
        assertFalse(attrsOnly.hasExplicitNonLibraryMergeRule());
        assertFalse(
                merged.getRootNode()
                        .clone()
                        .getNodeByTypeAndKey(ManifestModel.NodeTypes.APPLICATION, null)
                        .orElseThrow()
                        .getNodeByTypeAndKey(
                                ManifestModel.NodeTypes.ACTIVITY, "com.victim.app.AttrsOnly")
                        .orElseThrow()
                        .hasExplicitNonLibraryMergeRule());

        merged.resetRootNode();
        assertFalse(
                merged.getRootNode()
                        .getNodeByTypeAndKey(ManifestModel.NodeTypes.APPLICATION, null)
                        .orElseThrow()
                        .getNodeByTypeAndKey(
                                ManifestModel.NodeTypes.ACTIVITY, "com.victim.app.AttrsOnly")
                        .orElseThrow()
                        .hasExplicitNonLibraryMergeRule());

        // Merging a non-library element with tools:node="merge" into a LIBRARY element must
        // never mark the LIBRARY element.
        String lib =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    package=\"com.victim.app\">\n"
                        + "    <application>\n"
                        + "        <activity android:name=\"com.victim.app.AttrsOnly\" />\n"
                        + "    </application>\n"
                        + "</manifest>";
        XmlDocument libDoc = loadXmlLib(TestUtils.sourceFile(getClass(), "lib"), lib);
        MergingReport.Builder libReport = new MergingReport.Builder(mLogger);
        XmlDocument mergedLib = libDoc.merge(mainDoc, libReport, () -> {}).orElseThrow();
        assertFalse(libReport.hasErrors());
        assertFalse(
                mergedLib
                        .getRootNode()
                        .getNodeByTypeAndKey(ManifestModel.NodeTypes.APPLICATION, null)
                        .orElseThrow()
                        .getNodeByTypeAndKey(
                                ManifestModel.NodeTypes.ACTIVITY, "com.victim.app.AttrsOnly")
                        .orElseThrow()
                        .hasExplicitNonLibraryMergeRule());
    }

    public void testExplicitNonLibraryMergeRuleNotCarriedOverAcrossMultiOverlayRewrites()
            throws ParserConfigurationException, SAXException, IOException {
        String overlay1 =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    xmlns:tools=\"http://schemas.android.com/tools\">\n"
                        + "    <application>\n"
                        + "        <activity android:name=\"com.victim.app.Replaced\"\n"
                        + "            tools:node=\"replace\" />\n"
                        + "        <activity android:name=\"com.victim.app.AttrsOnly\" />\n"
                        + "    </application>\n"
                        + "</manifest>";
        String overlay2 =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    xmlns:tools=\"http://schemas.android.com/tools\">\n"
                        + "    <application>\n"
                        + "        <activity android:name=\"com.victim.app.Replaced\"\n"
                        + "            tools:node=\"merge\" />\n"
                        + "        <activity android:name=\"com.victim.app.AttrsOnly\"\n"
                        + "            tools:node=\"mergeOnlyAttributes\" />\n"
                        + "    </application>\n"
                        + "</manifest>";
        String main =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                        + "    package=\"com.victim.app\">\n"
                        + "    <application>\n"
                        + "        <activity android:name=\".Replaced\" tools:node=\"merge\" />\n"
                        + "        <activity android:name=\".AttrsOnly\" tools:node=\"merge\" />\n"
                        + "    </application>\n"
                        + "</manifest>";

        XmlDocument overlay1Doc =
                TestUtils.xmlDocumentFromString(
                        TestUtils.sourceFile(getClass(), "overlay1"),
                        overlay1,
                        XmlDocument.Type.OVERLAY,
                        "com.victim.app",
                        mModel);
        XmlDocument overlay2Doc =
                TestUtils.xmlDocumentFromString(
                        TestUtils.sourceFile(getClass(), "overlay2"),
                        overlay2,
                        XmlDocument.Type.OVERLAY,
                        "com.victim.app",
                        mModel);
        XmlDocument mainDoc = loadXmlDoc(TestUtils.sourceFile(getClass(), "main"), main);

        MergingReport.Builder report1 = new MergingReport.Builder(mLogger);
        XmlDocument mergedOverlays =
                overlay1Doc.merge(overlay2Doc, report1, () -> {}).orElseThrow();
        assertFalse(report1.hasErrors());

        MergingReport.Builder report2 = new MergingReport.Builder(mLogger);
        XmlDocument merged = mergedOverlays.merge(mainDoc, report2, () -> {}).orElseThrow();
        assertFalse(report2.hasErrors());

        XmlElement app =
                merged.getRootNode()
                        .getNodeByTypeAndKey(ManifestModel.NodeTypes.APPLICATION, null)
                        .orElseThrow();
        assertFalse(
                app.getNodeByTypeAndKey(ManifestModel.NodeTypes.ACTIVITY, "com.victim.app.Replaced")
                        .orElseThrow()
                        .hasExplicitNonLibraryMergeRule());
        assertFalse(
                app.getNodeByTypeAndKey(
                                ManifestModel.NodeTypes.ACTIVITY, "com.victim.app.AttrsOnly")
                        .orElseThrow()
                        .hasExplicitNonLibraryMergeRule());

        merged.resetRootNode();
        XmlElement rebuiltApp =
                merged.getRootNode()
                        .getNodeByTypeAndKey(ManifestModel.NodeTypes.APPLICATION, null)
                        .orElseThrow();
        assertFalse(
                rebuiltApp
                        .getNodeByTypeAndKey(
                                ManifestModel.NodeTypes.ACTIVITY, "com.victim.app.Replaced")
                        .orElseThrow()
                        .hasExplicitNonLibraryMergeRule());
        assertFalse(
                rebuiltApp
                        .getNodeByTypeAndKey(
                                ManifestModel.NodeTypes.ACTIVITY, "com.victim.app.AttrsOnly")
                        .orElseThrow()
                        .hasExplicitNonLibraryMergeRule());
    }

    private static void assertExplicitMergeRules(
            XmlElement root,
            boolean expectedOptedIn,
            boolean expectedPlain,
            Boolean expectedLibAct /* null to skip */) {
        XmlElement app =
                root.getNodeByTypeAndKey(ManifestModel.NodeTypes.APPLICATION, null).orElseThrow();
        assertEquals(
                expectedOptedIn,
                app.getNodeByTypeAndKey(ManifestModel.NodeTypes.ACTIVITY, "com.victim.app.OptedIn")
                        .orElseThrow()
                        .hasExplicitNonLibraryMergeRule());
        assertEquals(
                expectedPlain,
                app.getNodeByTypeAndKey(ManifestModel.NodeTypes.ACTIVITY, "com.victim.app.Plain")
                        .orElseThrow()
                        .hasExplicitNonLibraryMergeRule());
        if (expectedLibAct != null) {
            assertEquals(
                    expectedLibAct.booleanValue(),
                    app.getNodeByTypeAndKey(
                                    ManifestModel.NodeTypes.ACTIVITY, "com.thirdparty.lib.LibAct")
                            .orElseThrow()
                            .hasExplicitNonLibraryMergeRule());
        }
    }

    private static Element createNoSetUserDataElementProxy(Element delegate) {
        return (Element)
                Proxy.newProxyInstance(
                        Element.class.getClassLoader(),
                        new Class<?>[] {Element.class},
                        (proxy, method, args) -> {
                            if ("setUserData".equals(method.getName())) {
                                throw new AssertionError(
                                        "Unexpected setUserData() mutation on external DOM"
                                                + " element: "
                                                + delegate.getTagName());
                            }
                            if ("getChildNodes".equals(method.getName())) {
                                NodeList rawList = delegate.getChildNodes();
                                return (NodeList)
                                        Proxy.newProxyInstance(
                                                NodeList.class.getClassLoader(),
                                                new Class<?>[] {NodeList.class},
                                                (listProxy, listMethod, listArgs) -> {
                                                    Object result =
                                                            listMethod.invoke(rawList, listArgs);
                                                    if ("item".equals(listMethod.getName())
                                                            && result instanceof Element) {
                                                        return createNoSetUserDataElementProxy(
                                                                (Element) result);
                                                    }
                                                    return result;
                                                });
                            }
                            return method.invoke(delegate, args);
                        });
    }

    private static List<XmlElement> getAllElementsOfType(
            XmlDocument xmlDocument,
            ManifestModel.NodeTypes nodeType) {
        ImmutableList.Builder<XmlElement> listBuilder = ImmutableList.builder();
        getAllElementsOfType(xmlDocument.getRootNode(), nodeType, listBuilder);
        return listBuilder.build();
    }

    private static void getAllElementsOfType(XmlElement element,
            ManifestModel.NodeTypes nodeType,
            ImmutableList.Builder<XmlElement> allElementsBuilder) {

        for (XmlElement xmlElement : element.getMergeableElements()) {
            if (xmlElement.isA(nodeType)) {
                allElementsBuilder.add(xmlElement);
            } else {
                getAllElementsOfType(xmlElement, nodeType, allElementsBuilder);
            }
        }
    }

    private static Element validate(String xml)
            throws ParserConfigurationException, IOException, SAXException {

        DocumentBuilderFactory dbFactory = DocumentBuilderFactory.newInstance();
        dbFactory.setNamespaceAware(true);
        DocumentBuilder dBuilder = dbFactory.newDocumentBuilder();
        dBuilder.setErrorHandler(new ErrorHandler() {
            @Override
            public void warning(SAXParseException e) throws SAXException {

            }

            @Override
            public void error(SAXParseException e) throws SAXException {
                fail(e.getMessage());
            }

            @Override
            public void fatalError(SAXParseException e) throws SAXException {
                fail(e.getMessage());
            }
        });
        Document validated = dBuilder.parse(
                new InputSource(new StringReader(xml)));
        return (Element) validated.getChildNodes().item(0);
    }

    private XmlDocument loadXmlDoc(SourceFile location, String input)
            throws ParserConfigurationException, SAXException, IOException {
        return TestUtils.xmlDocumentFromString(location, input, mModel);
    }

    private XmlDocument loadXmlLib(SourceFile location, String input)
            throws ParserConfigurationException, SAXException, IOException {
        return TestUtils.xmlLibraryFromString(location, input, mModel);
    }
}
