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

import static com.android.manifmerger.Actions.NodeRecord;

import static org.mockito.Mockito.any;
import static org.mockito.Mockito.when;

import com.android.SdkConstants;
import com.android.ide.common.blame.SourceFile;
import com.android.utils.StdLogger;

import com.google.common.collect.ImmutableList;

import junit.framework.TestCase;

import org.mockito.Mockito;
import org.mockito.MockitoAnnotations;
import org.xml.sax.SAXException;

import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.logging.Logger;
import java.util.stream.Collectors;

import javax.xml.parsers.ParserConfigurationException;

/**
 * Tests for the {@link XmlElement}
 */
public class XmlElementTest extends TestCase {

    private final ManifestModel model = new ManifestModel();

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        MockitoAnnotations.initMocks(this);
    }

    public void testToolsNodeInstructions()
            throws ParserConfigurationException, SAXException, IOException {
        String input = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" "
                + "         tools:node=\"remove\"/>\n"
                + "\n"
                + "    <activity android:name=\"activityTwo\" "
                + "         tools:node=\"removeAll\"/>\n"
                + "\n"
                + "    <activity android:name=\"activityThree\" "
                + "         tools:node=\"mergeOnlyAttributes\"/>\n"
                + "\n"
                + "</manifest>";

        XmlDocument xmlDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "testToolsNodeInstructions()"), input);
        Optional<XmlElement> activity = xmlDocument.getRootNode().getNodeByTypeAndKey(
                ManifestModel.NodeTypes.ACTIVITY, "com.example.lib3.activityOne");
        assertTrue(activity.isPresent());
        assertEquals(NodeOperationType.REMOVE,
                activity.get().getOperationType());
        activity = xmlDocument.getRootNode().getNodeByTypeAndKey(
                ManifestModel.NodeTypes.ACTIVITY, "com.example.lib3.activityTwo");
        assertTrue(activity.isPresent());
        assertEquals(NodeOperationType.REMOVE_ALL,
                activity.get().getOperationType());
        activity = xmlDocument.getRootNode().getNodeByTypeAndKey(
                ManifestModel.NodeTypes.ACTIVITY, "com.example.lib3.activityThree");
        assertTrue(activity.isPresent());
        assertEquals(NodeOperationType.MERGE_ONLY_ATTRIBUTES,
                activity.get().getOperationType());
    }

    public void testInvalidNodeInstruction()
            throws ParserConfigurationException, SAXException, IOException {

        String input =
                ""
                        + "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                        + "    package=\"com.example.lib3\">\n"
                        + "\n"
                        + "    <activity android:name=\"activityOne\" "
                        + "         tools:node=\"funkyValue\"/>\n"
                        + "\n"
                        + "</manifest>";

        MergingReport.Builder mergingReportBuilder =
                new MergingReport.Builder(new com.android.testutils.MockLog());
        XmlDocument xmlDocument =
                XmlLoader.load(
                        new ManifestMerger2.SelectorResolver(),
                        key -> null,
                        "testInvalidNodeInstruction",
                        new java.io.File("AndroidManifest.xml"),
                        new java.io.ByteArrayInputStream(input.getBytes()),
                        XmlDocument.Type.MAIN,
                        null,
                        model,
                        mergingReportBuilder);
        xmlDocument.getRootNode();
        assertTrue(mergingReportBuilder.build().getResult().isError());
    }

    public void testAttributeInstructions()
            throws ParserConfigurationException, SAXException, IOException {
        String input = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" "
                + "         tools:remove=\"android:theme\"/>\n"
                + "\n"
                + "    <activity android:name=\"activityTwo\" "
                + "         android:theme=\"@theme1\"\n"
                + "         tools:replace=\"android:theme\"/>\n"
                + "\n"
                + "    <activity android:name=\"activityThree\" "
                + "         tools:strict=\"android:exported\"/>\n"
                + "\n"
                + "    <activity android:name=\"activityFour\" "
                + "         android:theme=\"@theme1\"\n"
                + "         android:exported=\"true\"\n"
                + "         android:windowSoftInputMode=\"stateUnchanged\"\n"
                + "         tools:replace="
                + "\"android:theme, android:exported,android:windowSoftInputMode\"/>\n"
                + "\n"
                + "    <activity android:name=\"activityFive\" "
                + "         android:theme=\"@theme1\"\n"
                + "         android:exported=\"true\"\n"
                + "         android:windowSoftInputMode=\"stateUnchanged\"\n"
                + "         tools:remove=\"android:exported\"\n"
                + "         tools:replace=\"android:theme\"\n"
                + "         tools:strict=\"android:windowSoftInputMode\"/>\n"
                + "\n"
                + "</manifest>";

        // ActivityOne, remove operation.
        XmlDocument xmlDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "testAttributeInstructions()"), input);
        Optional<XmlElement> activityOptional = xmlDocument.getRootNode().getNodeByTypeAndKey(
                ManifestModel.NodeTypes.ACTIVITY, "com.example.lib3.activityOne");
        assertTrue(activityOptional.isPresent());
        XmlElement activity = activityOptional.get();
        assertEquals(1, activity.getAttributeOperations().size());
        AttributeOperationType attributeOperationType =
                activity.getAttributeOperationType(XmlNode.fromXmlName("android:theme"));
        assertEquals(AttributeOperationType.REMOVE, attributeOperationType);

        // ActivityTwo, replace operation.
        activityOptional = xmlDocument.getRootNode()
                .getNodeByTypeAndKey(ManifestModel.NodeTypes.ACTIVITY,
                        "com.example.lib3.activityTwo");
        assertTrue(activityOptional.isPresent());
        activity = activityOptional.get();
        assertEquals(1, activity.getAttributeOperations().size());
        attributeOperationType =
                activity.getAttributeOperationType(XmlNode.fromXmlName("android:theme"));
        assertEquals(AttributeOperationType.REPLACE, attributeOperationType);

        // ActivityThree, strict operation.
        activityOptional = xmlDocument.getRootNode()
                .getNodeByTypeAndKey(ManifestModel.NodeTypes.ACTIVITY,
                        "com.example.lib3.activityThree");
        assertTrue(activityOptional.isPresent());
        activity = activityOptional.get();
        assertEquals(1, activity.getAttributeOperations().size());
        attributeOperationType =
                activity.getAttributeOperationType(XmlNode.fromXmlName("android:theme"));
        assertEquals(AttributeOperationType.STRICT, attributeOperationType);

        // ActivityFour, multiple target fields.
        activityOptional = xmlDocument.getRootNode()
                .getNodeByTypeAndKey(ManifestModel.NodeTypes.ACTIVITY,
                        "com.example.lib3.activityFour");
        assertTrue(activityOptional.isPresent());
        activity = activityOptional.get();
        assertEquals(3, activity.getAttributeOperations().size());
        assertEquals(AttributeOperationType.REPLACE,
                activity.getAttributeOperationType(XmlNode.fromXmlName("android:theme")));
        assertEquals(AttributeOperationType.REPLACE,
                activity.getAttributeOperationType(XmlNode.fromXmlName("android:theme")));
        assertEquals(AttributeOperationType.REPLACE,
                activity.getAttributeOperationType(XmlNode.fromXmlName("android:theme")));

        // ActivityFive, multiple operations.
        activityOptional = xmlDocument.getRootNode()
                .getNodeByTypeAndKey(ManifestModel.NodeTypes.ACTIVITY,
                        "com.example.lib3.activityFive");
        assertTrue(activityOptional.isPresent());
        activity = activityOptional.get();
        assertEquals(3, activity.getAttributeOperations().size());

        assertEquals(AttributeOperationType.REMOVE,
                activity.getAttributeOperationType(XmlNode.fromXmlName("android:exported")));

        assertEquals(AttributeOperationType.REPLACE,
                activity.getAttributeOperationType(XmlNode.fromXmlName("android:theme")));

        assertEquals(
                AttributeOperationType.STRICT,
                activity.getAttributeOperationType(
                        XmlNode.fromXmlName("android:windowSoftInputMode")));
    }

    public void testNoNamespaceAwareAttributeInstructions()
            throws ParserConfigurationException, SAXException, IOException {
        String input = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" "
                + "         tools:remove=\"theme\"/>\n"
                + "\n"
                + "</manifest>";

        // ActivityOne, remove operation.
        XmlDocument xmlDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "testAttributeInstructions()"), input);
        Optional<XmlElement> activityOptional = xmlDocument.getRootNode().getNodeByTypeAndKey(
                ManifestModel.NodeTypes.ACTIVITY, "com.example.lib3.activityOne");
        assertTrue(activityOptional.isPresent());
        XmlElement activity = activityOptional.get();
        assertEquals(1, activity.getAttributeOperations().size());
        AttributeOperationType attributeOperationType =
                activity.getAttributeOperationType(XmlNode.fromXmlName("android:theme"));
        assertEquals(AttributeOperationType.REMOVE, attributeOperationType);
    }

    public void testUnusualNamespacePrefixAttributeInstructions()
            throws ParserConfigurationException, SAXException, IOException {
        String input = ""
                + "<manifest\n"
                + "    xmlns:z=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity z:name=\"activityOne\" tools:remove=\"theme\"/>\n"
                + "\n"
                + "</manifest>";

        // ActivityOne, remove operation.
        XmlDocument xmlDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "testAttributeInstructions()"), input);
        Optional<XmlElement> activityOptional = xmlDocument.getRootNode().getNodeByTypeAndKey(
                ManifestModel.NodeTypes.ACTIVITY, "com.example.lib3.activityOne");
        assertTrue(activityOptional.isPresent());
        XmlElement activity = activityOptional.get();

        assertEquals(1, activity.getAttributeOperations().size());
        AttributeOperationType attributeOperationType =
                activity.getAttributeOperationType(XmlNode.fromXmlName("z:theme"));
        assertEquals(AttributeOperationType.REMOVE, attributeOperationType);
    }

    public void testInvalidAttributeInstruction()
            throws ParserConfigurationException, SAXException, IOException {

        String input =
                ""
                        + "<manifest\n"
                        + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                        + "    package=\"com.example.lib3\">\n"
                        + "\n"
                        + "    <activity android:name=\"activityOne\" "
                        + "         tools:bad-name=\"android:theme\"/>\n"
                        + "\n"
                        + "</manifest>";

        MergingReport.Builder mergingReportBuilder =
                new MergingReport.Builder(new com.android.testutils.MockLog());
        XmlDocument xmlDocument =
                XmlLoader.load(
                        new ManifestMerger2.SelectorResolver(),
                        key -> null,
                        "testInvalidAttributeInstruction",
                        new java.io.File("AndroidManifest.xml"),
                        new java.io.ByteArrayInputStream(input.getBytes()),
                        XmlDocument.Type.MAIN,
                        null,
                        model,
                        mergingReportBuilder);
        xmlDocument.getRootNode();
        assertTrue(mergingReportBuilder.build().getResult().isError());
    }

    public void testOtherToolsInstruction()
            throws ParserConfigurationException, SAXException, IOException {

        String input = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" "
                + "         tools:ignore=\"android:theme\"/>\n"
                + "\n"
                + "</manifest>";

        XmlDocument xmlDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "testOtherToolsInstruction"), input);
        xmlDocument.getRootNode();
    }


    public void testDiff1()
            throws Exception {

        String reference = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" "
                + "         android:configChanges=\"locale\"/>\n"
                + "\n"
                + "</manifest>";

        String other = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/apk/res/android/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" "
                + "         android:configChanges=\"locale\"/>\n"
                + "\n"
                + "</manifest>";
        XmlDocument refDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "testDiff1()"), reference);
        XmlDocument otherDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "testDiff1()"), other);

        assertFalse(refDocument.getRootNode().getNodeByTypeAndKey(ManifestModel.NodeTypes.ACTIVITY,
                "com.example.lib3.activityOne").get()
                .compareTo(otherDocument.getRootNode().getNodeByTypeAndKey(
                        ManifestModel.NodeTypes.ACTIVITY, "com.example.lib3.activityOne")
                        .get()).isPresent());
    }

    public void testDiff2()
            throws Exception {

        String reference = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" "
                + "         android:configChanges=\"locale\"/>\n"
                + "\n"
                + "</manifest>";

        String other = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/apk/res/android/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" "
                + "         android:configChanges=\"mcc\"/>\n"
                + "\n"
                + "</manifest>";

        XmlDocument refDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "testDiff2()"), reference);
        XmlDocument otherDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "testDiff2()"), other);

        assertTrue(refDocument.getRootNode().getNodeByTypeAndKey(
                ManifestModel.NodeTypes.ACTIVITY, "com.example.lib3.activityOne").get()
                .compareTo(
                        otherDocument.getRootNode().getNodeByTypeAndKey(
                                ManifestModel.NodeTypes.ACTIVITY, "com.example.lib3.activityOne")
                                .get()
                ).isPresent());
    }

    public void testDiff3()
            throws Exception {

        String reference = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" "
                + "         android:configChanges=\"locale\"/>\n"
                + "\n"
                + "</manifest>";

        String other = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/apk/res/android/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" "
                + "         android:configChanges=\"locale\" android:exported=\"true\"/>\n"
                + "\n"
                + "</manifest>";

        XmlDocument refDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "testDiff3()"), reference);
        XmlDocument otherDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "testDiff3()"), other);

        assertTrue(refDocument.getRootNode().getNodeByTypeAndKey(
                ManifestModel.NodeTypes.ACTIVITY, "com.example.lib3.activityOne").get()
                .compareTo(
                        otherDocument.getRootNode().getNodeByTypeAndKey(
                                ManifestModel.NodeTypes.ACTIVITY, "com.example.lib3.activityOne")
                                .get()
                ).isPresent());
    }

    public void testDiff4()
            throws Exception {

        String reference = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" "
                + "         android:configChanges=\"locale\" android:exported=\"false\"/>\n"
                + "\n"
                + "</manifest>";

        String other = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" "
                + "         android:configChanges=\"locale\"/>\n"
                + "\n"
                + "</manifest>";

        XmlDocument refDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "testDiff4()"), reference);
        XmlDocument otherDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "testDiff4()"), other);
        assertTrue(refDocument.getRootNode().getNodeByTypeAndKey(
                ManifestModel.NodeTypes.ACTIVITY, "com.example.lib3.activityOne").get()
                .compareTo(
                        otherDocument.getRootNode().getNodeByTypeAndKey(
                                ManifestModel.NodeTypes.ACTIVITY, "com.example.lib3.activityOne")
                                .get()
                ).isPresent());
    }

    public void testDiff5()
            throws Exception {

        String reference = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" "
                + "         android:configChanges=\"locale\">\n"
                + "\n"
                + "    </activity>\n"
                + "</manifest>";

        String other = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" "
                + "         android:configChanges=\"locale\"/>\n"
                + "\n"
                + "</manifest>";

        XmlDocument refDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "testDiff5()"), reference);
        XmlDocument otherDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "testDiff5()"), other);

        assertFalse(refDocument.compareTo(otherDocument).isPresent());
    }

    public void testDiff6()
            throws Exception {

        String reference = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" "
                + "         android:configChanges=\"locale\">\n"
                + "\n"
                + "       <intent-filter android:label=\"@string/foo\"/>\n"
                + "\n"
                + "    </activity>\n"
                + "</manifest>";

        String other = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" "
                + "         android:configChanges=\"locale\"/>\n"
                + "\n"
                + "</manifest>";

        XmlDocument refDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "testDiff6()"), reference);
        XmlDocument otherDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "testDiff6()"), other);
        assertTrue(
                refDocument.getRootNode().getNodeByTypeAndKey(
                        ManifestModel.NodeTypes.ACTIVITY, "com.example.lib3.activityOne").get()
                        .compareTo(
                                otherDocument.getRootNode().getNodeByTypeAndKey(
                                        ManifestModel.NodeTypes.ACTIVITY,
                                        "com.example.lib3.activityOne")
                                        .get()
                        ).isPresent()
        );
    }

    /**
     * test merging of same element types with no collision.
     */
    public void testMerge_NoCollision() throws ParserConfigurationException, SAXException, IOException {
        String reference = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\">\n"
                + "       <intent-filter android:label=\"@string/foo\"/>\n"
                + "    </activity>\n"
                + "\n"
                + "</manifest>";

        String other = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityTwo\" "
                + "         android:configChanges=\"locale\"/>\n"
                + "\n"
                + "</manifest>";

        XmlDocument refDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "testMerge()"), reference);
        XmlDocument otherDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "testMerge()"), other);

        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(
                new StdLogger(StdLogger.Level.VERBOSE));
        Optional<XmlDocument> result =
                refDocument.merge(otherDocument, mergingReportBuilder, () -> {});
        assertTrue(result.isPresent());
        XmlDocument resultDocument = result.get();

        Optional<XmlElement> activityOne = resultDocument.getRootNode()
                .getNodeByTypeAndKey(ManifestModel.NodeTypes.ACTIVITY,
                        "com.example.lib3.activityOne");
        assertTrue(activityOne.isPresent());

        Optional<XmlElement> activityTwo = resultDocument.getRootNode()
                .getNodeByTypeAndKey(ManifestModel.NodeTypes.ACTIVITY,
                        "com.example.lib3.activityTwo");
        assertTrue(activityTwo.isPresent());
    }

    /**
     * test merging of same element with no attribute collision.
     */
    public void testAttributeMerging()
            throws ParserConfigurationException, SAXException, IOException {
        String higherPriority = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\">\n"
                + "       <intent-filter android:label=\"@string/foo\"/>\n"
                + "    </activity>\n"
                + "\n"
                + "</manifest>";

        String lowerPriority = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" \n"
                + "         android:configChanges=\"locale\"/>\n"
                + "\n"
                + "</manifest>";

        XmlDocument refDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "higherPriority"), higherPriority);
        XmlDocument otherDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "lowerPriority"), lowerPriority);

        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(
                new StdLogger(StdLogger.Level.VERBOSE));
        Optional<XmlDocument> result =
                refDocument.merge(otherDocument, mergingReportBuilder, () -> {});
        assertTrue(result.isPresent());
        XmlDocument resultDocument = result.get();

        Optional<XmlElement> activityOne = resultDocument.getRootNode()
                .getNodeByTypeAndKey(ManifestModel.NodeTypes.ACTIVITY,
                        "com.example.lib3.activityOne");
        assertTrue(activityOne.isPresent());

        // verify that both attributes are in the resulting merged element.
        List<XmlAttribute> attributes = activityOne.get().getAttributes();
        assertEquals(2, attributes.size());
        assertTrue(activityOne.get().getAttribute(
                XmlNode.fromXmlName("android:configChanges")).isPresent());
        assertTrue(activityOne.get().getAttribute(
                XmlNode.fromXmlName("android:name")).isPresent());
    }

    /**
     * test merging of same element with no attribute collision.
     */
    public void testElementRemoval()
            throws ParserConfigurationException, SAXException, IOException {
        String higherPriority = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" tools:node=\"remove\"/>\n"
                + "\n"
                + "</manifest>";

        String lowerPriority = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" \n"
                + "         android:configChanges=\"locale\"/>\n"
                + "\n"
                + "</manifest>";

        XmlDocument refDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "higherPriority"), higherPriority);
        XmlDocument otherDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "lowerPriority"), lowerPriority);

        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(
                new StdLogger(StdLogger.Level.VERBOSE));
        Optional<XmlDocument> result =
                refDocument.merge(otherDocument, mergingReportBuilder, () -> {});
        assertTrue(result.isPresent());
        // run the instruction cleaner to get rid of all unwanted attributes, nodes.
        ToolsInstructionsCleaner.cleanToolsReferences(
                ManifestMerger2.MergeType.APPLICATION,
                result.get(),
                mergingReportBuilder.getLogger());
        XmlDocument resultDocument = result.get();

        Optional<XmlElement> activityOne = resultDocument.getRootNode()
                .getNodeByTypeAndKey(ManifestModel.NodeTypes.ACTIVITY,
                        "com.example.lib3.activityOne");
        assertFalse(activityOne.isPresent());
    }

    /**
     * test merging of same element with no attribute collision.
     */
    public void testElementReplacement()
            throws ParserConfigurationException, SAXException, IOException {
        String higherPriority = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" tools:node=\"replace\""
                + "         android:exported=\"true\"/>\n"
                + "\n"
                + "</manifest>";

        String lowerPriority = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\">\n"
                + "         android:screenOrientation=\"landscape\">\n"
                + "       <action android:label=\"@string/foo\"/>\n"
                + "    </activity>\n"
                + "\n"
                + "</manifest>";

        XmlDocument refDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "higherPriority"), higherPriority);
        XmlDocument otherDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "lowerPriority"), lowerPriority);

        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(
                new StdLogger(StdLogger.Level.VERBOSE));
        Optional<XmlDocument> result =
                refDocument.merge(otherDocument, mergingReportBuilder, () -> {});
        assertTrue(result.isPresent());
        XmlDocument resultDocument = result.get();

        Optional<XmlElement> activityOne = resultDocument.getRootNode()
                .getNodeByTypeAndKey(ManifestModel.NodeTypes.ACTIVITY,
                        "com.example.lib3.activityOne");
        assertTrue(activityOne.isPresent());

        Logger.getAnonymousLogger().info(resultDocument.prettyPrint());


        assertFalse(refDocument.getRootNode().getNodeByTypeAndKey(ManifestModel.NodeTypes.ACTIVITY,
                "com.example.lib3.activityOne").get().compareTo(activityOne.get()).isPresent());
    }

    /**
     * test merging of same element type with STRICT enforcing and no difference between the high
     * and low priority elements.
     */
    public void testStrictElement_noDifference()
            throws ParserConfigurationException, SAXException, IOException {
        String higherPriority = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" tools:node=\"strict\""
                + "         android:exported=\"true\">\n"
                + "       <action android:label=\"@string/foo\"/>\n"
                + "    </activity>\n"
                + "\n"
                + "</manifest>";

        String lowerPriority = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" "
                + "         android:exported=\"true\">\n"
                + "       <action android:label=\"@string/foo\"/>\n"
                + "    </activity>\n"
                + "\n"
                + "</manifest>";

        XmlDocument refDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "higherPriority"), higherPriority);
        XmlDocument otherDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "lowerPriority"), lowerPriority);

        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(
                new StdLogger(StdLogger.Level.VERBOSE));
        Optional<XmlDocument> result =
                refDocument.merge(otherDocument, mergingReportBuilder, () -> {});
        assertTrue(result.isPresent());
        XmlDocument resultDocument = result.get();

        Optional<XmlElement> activityOne = resultDocument.getRootNode()
                .getNodeByTypeAndKey(ManifestModel.NodeTypes.ACTIVITY,
                        "com.example.lib3.activityOne");
        assertTrue(activityOne.isPresent());

        Logger.getAnonymousLogger().info(resultDocument.prettyPrint());


        assertFalse(refDocument.getRootNode().getNodeByTypeAndKey(ManifestModel.NodeTypes.ACTIVITY,
                "com.example.lib3.activityOne").get().compareTo(activityOne.get()).isPresent());
    }

    /**
     * test merging of same element type with STRICT enforcing and no difference between the high
     * and low priority elements.
     */
    public void testStrictElement_withDifference()
            throws ParserConfigurationException, SAXException, IOException {
        String higherPriority = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" tools:node=\"strict\""
                + "         android:exported=\"true\">\n"
                + "       <action android:label=\"@string/foo\"/>\n"
                + "    </activity>\n"
                + "\n"
                + "</manifest>";

        String lowerPriority = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\"\n"
                + "         android:screenOrientation=\"landscape\">\n"
                + "       <action android:label=\"@string/foo\"/>\n"
                + "    </activity>\n"
                + "\n"
                + "</manifest>";

        XmlDocument refDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "higherPriority"), higherPriority);
        XmlDocument otherDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "lowerPriority"), lowerPriority);

        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(
                new StdLogger(StdLogger.Level.VERBOSE));
        refDocument.merge(otherDocument, mergingReportBuilder, () -> {});
        assertEquals(MergingReport.Result.ERROR, mergingReportBuilder.build().getResult());
        ImmutableList<MergingReport.Record> loggingRecords = mergingReportBuilder.build()
                .getLoggingRecords();
        for (MergingReport.Record record : loggingRecords) {
            Logger.getAnonymousLogger().info(record.toString());
        }
        assertEquals(1, loggingRecords.size());

    }

    /**
     * test attributes merging of elements with no conflict between attributes.
     */
    public void testMerging_noConflict()
            throws ParserConfigurationException, SAXException, IOException {
        String higherPriority = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" "
                + "         android:exported=\"true\">\n"
                + "    </activity>\n"
                + "\n"
                + "</manifest>";

        String lowerPriority = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\"\n"
                + "         android:screenOrientation=\"landscape\">\n"
                + "       <meta-data android:name=\"zoo\" android:value=\"@string/kangaroo\" />\n"
                + "    </activity>\n"
                + "\n"
                + "</manifest>";

        XmlDocument refDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "higherPriority"), higherPriority);
        XmlDocument otherDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "lowerPriority"), lowerPriority);

        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(
                new StdLogger(StdLogger.Level.VERBOSE));
        Optional<XmlDocument> result =
                refDocument.merge(otherDocument, mergingReportBuilder, () -> {});
        assertTrue(result.isPresent());
        Optional<XmlElement> activityOptional = result.get().getRootNode()
                .getNodeByTypeAndKey(ManifestModel.NodeTypes.ACTIVITY,
                        "com.example.lib3.activityOne");
        assertTrue(activityOptional.isPresent());
        XmlElement activityOne = activityOptional.get();
        assertEquals(3, activityOne.getAttributes().size());
        assertEquals(1, activityOne.getMergeableElements().size());
        ImmutableList<MergingReport.Record> loggingRecords = mergingReportBuilder.build()
                .getLoggingRecords();
        for (MergingReport.Record record : loggingRecords) {
            Logger.getAnonymousLogger().info(record.toString());
        }
    }

    /**
     * test attributes merging of elements with no conflict between attributes.
     */
    public void testMerging_withConflict()
            throws ParserConfigurationException, SAXException, IOException {
        String higherPriority = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" "
                + "         android:exported=\"true\">\n"
                + "       <action android:label=\"@string/foo\"/>\n"
                + "    </activity>\n"
                + "\n"
                + "</manifest>";

        String lowerPriority = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\"\n"
                + "         android:exported=\"false\">\n"
                + "       <action android:label=\"@string/foo\"/>\n"
                + "    </activity>\n"
                + "\n"
                + "</manifest>";

        XmlDocument refDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "higherPriority"), higherPriority);
        XmlDocument otherDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "lowerPriority"), lowerPriority);

        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(
                new StdLogger(StdLogger.Level.VERBOSE));
        refDocument.merge(otherDocument, mergingReportBuilder, () -> {});
        assertEquals(MergingReport.Result.ERROR, mergingReportBuilder.build().getResult());
        ImmutableList<MergingReport.Record> loggingRecords = mergingReportBuilder.build()
                .getLoggingRecords();
        for (MergingReport.Record record : loggingRecords) {
            Logger.getAnonymousLogger().info(record.toString());
        }
    }

    /**
     * test attributes merging of elements with no conflict between children.
     */
    public void testMerging_childrenDoNotConflict()
            throws ParserConfigurationException, SAXException, IOException {
        String higherPriority = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" "
                + "         android:exported=\"true\">\n"
                + "       <meta-data android:name=\"fish\" android:value=\"@string/cod\" />\n"
                + "    </activity>\n"
                + "\n"
                + "</manifest>";

        String lowerPriority = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\"\n"
                + "         android:screenOrientation=\"landscape\">\n"
                + "       <meta-data android:name=\"bird\" android:value=\"@string/eagle\" />\n"
                + "    </activity>\n"
                + "\n"
                + "</manifest>";

        XmlDocument refDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "higherPriority"), higherPriority);
        XmlDocument otherDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "lowerPriority"), lowerPriority);

        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(
                new StdLogger(StdLogger.Level.VERBOSE));
        Optional<XmlDocument> result =
                refDocument.merge(otherDocument, mergingReportBuilder, () -> {});
        assertTrue(result.isPresent());
        Optional<XmlElement> activityOptional = result.get().getRootNode()
                .getNodeByTypeAndKey(ManifestModel.NodeTypes.ACTIVITY,
                        "com.example.lib3.activityOne");
        assertTrue(activityOptional.isPresent());
        XmlElement activityOne = activityOptional.get();
        assertEquals(3, activityOne.getAttributes().size());
        // both metat-data should be present.
        assertEquals(2, activityOne.getMergeableElements().size());
        ImmutableList<MergingReport.Record> loggingRecords = mergingReportBuilder.build()
                .getLoggingRecords();
        assertTrue(loggingRecords.isEmpty());
    }

    /**
     * test attributes merging of elements with some conflicts between children.
     */
    public void testMerging_childrenConflict()
            throws ParserConfigurationException, SAXException, IOException {
        String higherPriority = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" "
                + "         android:exported=\"true\">\n"
                + "       <meta-data android:name=\"bird\" android:value=\"@string/hawk\" />\n"
                + "    </activity>\n"
                + "\n"
                + "</manifest>";

        String lowerPriority = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\"\n"
                + "         android:screenOrientation=\"landscape\">\n"
                + "       <meta-data android:name=\"bird\" android:value=\"@string/eagle\" />\n"
                + "    </activity>\n"
                + "\n"
                + "</manifest>";

        XmlDocument refDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "higherPriority"), higherPriority);
        XmlDocument otherDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "lowerPriority"), lowerPriority);

        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(
                new StdLogger(StdLogger.Level.VERBOSE));
        Optional<XmlDocument> result =
                refDocument.merge(otherDocument, mergingReportBuilder, () -> {});
        assertFalse(result.isPresent());
        ImmutableList<MergingReport.Record> loggingRecords = mergingReportBuilder.build()
                .getLoggingRecords();
        assertEquals(1, loggingRecords.size());
        // check the error message complains about the right attribute.
        assertTrue(loggingRecords.get(0).toString().contains("meta-data#bird@value"));
    }

    /**
     * test attributes merging of elements with some conflicts between children, with the presence
     * of tools:ignore attribute (http://b.android.com/193679).
     */
    public void testMerging_childrenConflict_withToolsIgnoreBeforeToolsReplace()
            throws ParserConfigurationException, SAXException, IOException {
        String higherPriority = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <application\n"
                + "        android:name=\".DebugApplication\"\n"
                + "        tools:ignore=\"allowBackup\"\n"
                + "        tools:replace=\"name\">\n"
                + "    </application>\n"
                + "\n"
                + "</manifest>";

        String lowerPriority = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <application\n"
                + "        android:name=\".MainApplication\">\n"
                + "    </application>\n"
                + "\n"
                + "</manifest>";

        XmlDocument refDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "higherPriority"), higherPriority);
        XmlDocument otherDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "lowerPriority"), lowerPriority);

        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(
                new StdLogger(StdLogger.Level.VERBOSE));
        Optional<XmlDocument> result =
                refDocument.merge(otherDocument, mergingReportBuilder, () -> {});
        assertTrue(result.isPresent());
        XmlElement applicationElement = result.get().getRootNode().getMergeableElements().get(0);
        assertEquals(3, applicationElement.getAttributes().size());
        assertEquals(
                "com.example.lib3.DebugApplication",
                applicationElement.getAttribute(XmlNode.fromXmlName("android:name")).get()
                        .getValue());
        ImmutableList<MergingReport.Record> loggingRecords = mergingReportBuilder.build()
                .getLoggingRecords();
        assertTrue(loggingRecords.isEmpty());
    }

    /**
     * test attributes merging of elements with some conflicts between children, with the presence
     * of tools:ignore attribute (http://b.android.com/193679).
     */
    public void testMerging_childrenConflict_withToolsIgnoreAfterToolsReplace()
            throws ParserConfigurationException, SAXException, IOException {
        String higherPriority = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <application\n"
                + "        android:name=\".DebugApplication\"\n"
                + "        tools:replace=\"name\"\n"
                + "        tools:ignore=\"allowBackup\">\n"
                + "    </application>\n"
                + "\n"
                + "</manifest>";

        String lowerPriority = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <application\n"
                + "        android:name=\".MainApplication\">\n"
                + "    </application>\n"
                + "\n"
                + "</manifest>";

        XmlDocument refDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "higherPriority"), higherPriority);
        XmlDocument otherDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "lowerPriority"), lowerPriority);

        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(
                new StdLogger(StdLogger.Level.VERBOSE));
        Optional<XmlDocument> result =
                refDocument.merge(otherDocument, mergingReportBuilder, () -> {});
        assertTrue(result.isPresent());
        XmlElement applicationElement = result.get().getRootNode().getMergeableElements().get(0);
        assertEquals(3, applicationElement.getAttributes().size());
        assertEquals(
                "com.example.lib3.DebugApplication",
                applicationElement.getAttribute(XmlNode.fromXmlName("android:name")).get()
                        .getValue());
        ImmutableList<MergingReport.Record> loggingRecords = mergingReportBuilder.build()
                .getLoggingRecords();
        assertTrue(loggingRecords.isEmpty());
    }

    /**
     * test attributes merging of elements with some conflicts between children.
     */
    public void testMerging_differentChildrenTypes()
            throws ParserConfigurationException, SAXException, IOException {
        String higherPriority = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" "
                + "         android:exported=\"true\">\n"
                + "       <meta-data android:name=\"bird\" android:value=\"@string/hawk\" />\n"
                + "    </activity>\n"
                + "\n"
                + "</manifest>";

        String lowerPriority = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\"\n"
                + "       android:screenOrientation=\"landscape\">\n"
                + "       <intent-filter>\n"
                + "         <action android:name=\"android.appwidget.action.APPWIDGET_CONFIGURE\"/>"
                + "       </intent-filter>\n"
                + "    </activity>\n"
                + "\n"
                + "</manifest>";

        XmlDocument refDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "higherPriority"), higherPriority);
        XmlDocument otherDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "lowerPriority"), lowerPriority);

        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(
                new StdLogger(StdLogger.Level.VERBOSE));
        Optional<XmlDocument> result =
                refDocument.merge(otherDocument, mergingReportBuilder, () -> {});
        assertTrue(result.isPresent());
        Optional<XmlElement> activityOptional = result.get().getRootNode()
                .getNodeByTypeAndKey(ManifestModel.NodeTypes.ACTIVITY,
                        "com.example.lib3.activityOne");
        assertTrue(activityOptional.isPresent());
        XmlElement activityOne = activityOptional.get();
        assertEquals(3, activityOne.getAttributes().size());
        // both metat-data and intent-filter should be present.
        assertEquals(2, activityOne.getMergeableElements().size());
        ImmutableList<MergingReport.Record> loggingRecords = mergingReportBuilder.build()
                .getLoggingRecords();
        assertTrue(loggingRecords.isEmpty());
    }

    /**
     * test attributes merging of elements with some conflicts between children.
     */
    public void testHigherPriorityDefaultValue_NoOverride()
            throws ParserConfigurationException, SAXException, IOException {
        String higherPriority = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <permission android:name=\"permissionOne\">\n"
                + "    </permission>\n"
                + "\n"
                + "</manifest>";

        String lowerPriority = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <permission android:name=\"permissionOne\""
                + "             android:protectionLevel=\"dangerous\">\n"
                + "    </permission>\n"
                + "\n"
                + "</manifest>";

        XmlDocument refDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "higherPriority"), higherPriority);
        XmlDocument otherDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "lowerPriority"), lowerPriority);

        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(
                new StdLogger(StdLogger.Level.VERBOSE));
        Optional<XmlDocument> result =
                refDocument.merge(otherDocument, mergingReportBuilder, () -> {});
        assertTrue(result.isPresent());

        Optional<XmlElement> activityOptional = result.get().getRootNode()
                .getNodeByTypeAndKey(ManifestModel.NodeTypes.PERMISSION, "permissionOne");
        assertTrue(activityOptional.get()
                .getAttribute(XmlNode.fromXmlName("android:protectionLevel")).isPresent());
    }

    /**
     * test attributes merging of elements with some conflicts between children.
     */
    public void testLowerPriorityDefaultValue_NoOverride()
            throws ParserConfigurationException, SAXException, IOException {
        String higherPriority = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <permission android:name=\"permissionOne\"\n"
                + "             android:protectionLevel=\"dangerous\">\n"
                + "    </permission>\n"
                + "\n"
                + "</manifest>";

        String lowerPriority = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <permission android:name=\"permissionOne\">"
                + "    </permission>\n"
                + "\n"
                + "</manifest>";

        XmlDocument refDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "higherPriority"), higherPriority);
        XmlDocument otherDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "lowerPriority"), lowerPriority);

        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(
                new StdLogger(StdLogger.Level.VERBOSE));
        Optional<XmlDocument> result =
                refDocument.merge(otherDocument, mergingReportBuilder, () -> {});
        assertTrue(result.isPresent());

        Optional<XmlElement> activityOptional = result.get().getRootNode()
                .getNodeByTypeAndKey(ManifestModel.NodeTypes.PERMISSION, "permissionOne");
        assertTrue(activityOptional.get()
                .getAttribute(XmlNode.fromXmlName("android:protectionLevel")).isPresent());
    }

    /**
     * test attributes merging of elements with some conflicts between children.
     */
    public void testHigherPriorityDefaultValue_SameOverride()
            throws ParserConfigurationException, SAXException, IOException {
        String higherPriority = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <permission android:name=\"permissionOne\">\n"
                + "    </permission>\n"
                + "\n"
                + "</manifest>";

        String lowerPriority = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <permission android:name=\"permissionOne\""
                + "             android:protectionLevel=\"normal\">\n"
                + "    </permission>\n"
                + "\n"
                + "</manifest>";

        XmlDocument refDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "higherPriority"), higherPriority);
        XmlDocument otherDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "lowerPriority"), lowerPriority);

        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(
                new StdLogger(StdLogger.Level.VERBOSE));
        Optional<XmlDocument> result =
                refDocument.merge(otherDocument, mergingReportBuilder, () -> {});
        assertTrue(result.isPresent());

        Optional<XmlElement> activityOptional = result.get().getRootNode()
                .getNodeByTypeAndKey(ManifestModel.NodeTypes.PERMISSION, "permissionOne");
        assertTrue(activityOptional.get()
                .getAttribute(XmlNode.fromXmlName("android:protectionLevel")).isPresent());
    }

    /**
     * test tools:node="removeAll" with several target elements to be removed.
     */
    public void testRemoveAll_severalTargets()
            throws ParserConfigurationException, SAXException, IOException {
        String higherPriority = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <permission tools:node=\"removeAll\">\n"
                + "    </permission>\n"
                + "\n"
                + "</manifest>";

        String lowerPriority = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <permission android:name=\"permissionOne\""
                + "             android:protectionLevel=\"normal\">\n"
                + "    </permission>\n"
                + "    <permission android:name=\"permissionTwo\""
                + "             android:protectionLevel=\"normal\">\n"
                + "    </permission>\n"
                + "    <permission android:name=\"permissionThree\""
                + "             android:protectionLevel=\"normal\">\n"
                + "    </permission>\n"
                + "\n"
                + "</manifest>";

        XmlDocument refDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "higherPriority"), higherPriority);
        XmlDocument otherDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "lowerPriority"), lowerPriority);

        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(
                new StdLogger(StdLogger.Level.VERBOSE));
        Optional<XmlDocument> result =
                refDocument.merge(otherDocument, mergingReportBuilder, () -> {});
        assertTrue(result.isPresent());

        ImmutableList<XmlElement> mergeableElements = result.get().getRootNode()
                .getMergeableElements();
        assertEquals(1, mergeableElements.size());
    }

    /**
     * test tools:node="removeAll" with several target elements to be removed.
     */
    public void testRemoveAll_oneTarget()
            throws ParserConfigurationException, SAXException, IOException {
        String higherPriority = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <permission tools:node=\"removeAll\">\n"
                + "    </permission>\n"
                + "\n"
                + "</manifest>";

        String lowerPriority = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <permission android:name=\"permissionOne\""
                + "             android:protectionLevel=\"normal\">\n"
                + "    </permission>\n"
                + "\n"
                + "</manifest>";

        XmlDocument refDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "higherPriority"), higherPriority);
        XmlDocument otherDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "lowerPriority"), lowerPriority);

        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(
                new StdLogger(StdLogger.Level.VERBOSE));
        Optional<XmlDocument> result =
                refDocument.merge(otherDocument, mergingReportBuilder, () -> {});
        assertTrue(result.isPresent());

        ImmutableList<XmlElement> mergeableElements = result.get().getRootNode()
                .getMergeableElements();
        assertEquals(1, mergeableElements.size());
    }

    /**
     * test tools:node="removeAll" with several target elements to be removed.
     */
    public void testRemoveAll_noTarget()
            throws ParserConfigurationException, SAXException, IOException {
        String higherPriority = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <permission tools:node=\"removeAll\">\n"
                + "    </permission>\n"
                + "\n"
                + "</manifest>";

        String lowerPriority = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "</manifest>";

        XmlDocument refDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "higherPriority"), higherPriority);
        XmlDocument otherDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "lowerPriority"), lowerPriority);

        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(
                new StdLogger(StdLogger.Level.VERBOSE));
        Optional<XmlDocument> result =
                refDocument.merge(otherDocument, mergingReportBuilder, () -> {});
        assertTrue(result.isPresent());

        ImmutableList<XmlElement> mergeableElements = result.get().getRootNode()
                .getMergeableElements();
        assertEquals(1, mergeableElements.size());
    }

    /**
     * test tools:node="removeAll" with several target elements to be removed.
     */
    public void testMergeOnlyAttributes()
            throws ParserConfigurationException, SAXException, IOException {
        String higherPriority = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" "
                + "         android:exported=\"true\""
                + "         tools:node=\"mergeOnlyAttributes\">\n"
                + "       <meta-data android:name=\"bird\" android:value=\"@string/hawk\" />\n"
                + "    </activity>\n"
                + "\n"
                + "</manifest>";

        String lowerPriority = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\"\n"
                + "         android:screenOrientation=\"landscape\">\n"
                + "       <meta-data android:name=\"dog\" android:value=\"@string/dog\" />\n"
                + "    </activity>\n"
                + "\n"
                + "</manifest>";

        XmlDocument refDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "higherPriority"), higherPriority);
        XmlDocument otherDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "lowerPriority"), lowerPriority);

        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(
                new StdLogger(StdLogger.Level.VERBOSE));
        Optional<XmlDocument> result =
                refDocument.merge(otherDocument, mergingReportBuilder, () -> {});
        assertTrue(result.isPresent());

        Optional<XmlElement> activityOne = result.get().getRootNode().getNodeByTypeAndKey(
                ManifestModel.NodeTypes.ACTIVITY, "com.example.lib3.activityOne");
        assertTrue(activityOne.isPresent());

        assertEquals(1, activityOne.get().getMergeableElements().size());
        assertEquals(4, activityOne.get().getAttributes().size());

        // check that we kept the right child from the higher priority node.
        XmlNode.NodeName nodeName = XmlNode.fromXmlName(
                SdkConstants.ANDROID_NS_NAME_PREFIX + SdkConstants.ATTR_NAME);
        assertEquals("bird", activityOne.get().getMergeableElements().get(0)
                .getAttribute(nodeName).get().getValue());

        // check the records.
        Actions actionRecorder = mergingReportBuilder.getActionRecorder().build();
        assertEquals(3, actionRecorder.getNodeKeys().size());
        ImmutableList<NodeRecord> nodeRecords = actionRecorder.getNodeRecords(
                new XmlNode.NodeKey("activity#com.example.lib3.activityOne"));
        for (NodeRecord nodeRecord : nodeRecords) {
            if ("meta-data#dog".equals(nodeRecord.getTargetId().toString())) {
                assertEquals(Actions.ActionType.REJECTED,
                        nodeRecord.getActionType());
                return;
            }
        }
        fail("Did not find the meta-data rejection record");
    }

    /**
     * test tools:node="removeAll" with several target elements to be removed.
     */
    public void testRemove_withSelector()
            throws ParserConfigurationException, SAXException, IOException {
        String higherPriority = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <permission android:name=\"permissionOne\""
                + "          tools:node=\"remove\""
                + "          tools:selector=\"com.example.lib1\">\n"
                + "    </permission>\n"
                + "\n"
                + "</manifest>";

        String lowerPriorityOne = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib1\">\n"
                + "\n"
                + "    <permission android:name=\"permissionOne\""
                + "             android:protectionLevel=\"signature\">\n"
                + "    </permission>\n"
                + "\n"
                + "</manifest>";

        String lowerPriorityTwo = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib2\">\n"
                + "\n"
                + "    <permission android:name=\"permissionOne\""
                + "             android:protectionLevel=\"normal\">\n"
                + "    </permission>\n"
                + "    <permission android:name=\"permissionTwo\""
                + "             android:protectionLevel=\"normal\">\n"
                + "    </permission>\n"
                + "\n"
                + "</manifest>";

        KeyResolver<String> keyResolver = (KeyResolver<String>) Mockito.mock(KeyResolver.class);
        when(keyResolver.resolve(any(String.class))).thenReturn("valid");
        XmlDocument refDocument =
                TestUtils.xmlDocumentFromString(
                        keyResolver,
                        TestUtils.sourceFile(getClass(), "higherPriority"),
                        higherPriority,
                        model);
        XmlDocument firstLibrary =
                TestUtils.xmlDocumentFromString(
                        keyResolver,
                        TestUtils.sourceFile(getClass(), "lowerPriorityOne"),
                        lowerPriorityOne,
                        model);
        XmlDocument secondLibrary =
                TestUtils.xmlDocumentFromString(
                        keyResolver,
                        TestUtils.sourceFile(getClass(), "lowerPriorityTwo"),
                        lowerPriorityTwo,
                        model);

        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(
                new StdLogger(StdLogger.Level.VERBOSE));
        Optional<XmlDocument> result =
                refDocument.merge(firstLibrary, mergingReportBuilder, () -> {});
        assertTrue(result.isPresent());
        result = result.get().merge(secondLibrary, mergingReportBuilder, () -> {});
        assertTrue(result.isPresent());

        ImmutableList<XmlElement> mergeableElements = result.get().getRootNode()
                .getMergeableElements();
        assertEquals(2, mergeableElements.size());
    }

    /**
     * test tools:node="removeAll" with several target elements to be removed.
     */
    public void testRemoveAll_withSelector()
            throws ParserConfigurationException, SAXException, IOException {
        String higherPriority = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <permission"
                + "          tools:node=\"removeAll\"\n"
                + "          tools:selector=\"com.example.lib1\">\n"
                + "    </permission>\n"
                + "\n"
                + "</manifest>";

        String lowerPriorityOne = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib1\">\n"
                + "\n"
                + "    <permission android:name=\"permissionOne\""
                + "             android:protectionLevel=\"signature\">\n"
                + "    </permission>\n"
                + "    <permission android:name=\"permissionTwo\""
                + "             android:protectionLevel=\"signature\">\n"
                + "    </permission>\n"
                + "\n"
                + "</manifest>";

        String lowerPriorityTwo = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib2\">\n"
                + "\n"
                + "    <permission android:name=\"permissionThree\""
                + "             android:protectionLevel=\"normal\">\n"
                + "    </permission>\n"
                + "    <permission android:name=\"permissionFour\""
                + "             android:protectionLevel=\"normal\">\n"
                + "    </permission>\n"
                + "\n"
                + "</manifest>";

        XmlDocument refDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "higherPriority"), higherPriority);
        XmlDocument firstLibrary =
                loadXmlLib(TestUtils.sourceFile(getClass(), "lowerPriorityOne"), lowerPriorityOne);
        XmlDocument secondLibrary =
                loadXmlLib(TestUtils.sourceFile(getClass(), "lowerPriorityTwo"), lowerPriorityTwo);

        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(
                new StdLogger(StdLogger.Level.VERBOSE));
        Optional<XmlDocument> result =
                refDocument.merge(firstLibrary, mergingReportBuilder, () -> {});
        assertTrue(result.isPresent());
        result = result.get().merge(secondLibrary, mergingReportBuilder, () -> {});
        assertTrue(result.isPresent());

        ImmutableList<XmlElement> mergeableElements = result.get().getRootNode()
                .getMergeableElements();
        assertEquals(3, mergeableElements.size());
        XmlNode.NodeName nodeName = XmlNode.fromXmlName("android:name");
        assertEquals("permissionThree",
                mergeableElements.get(1).getAttribute(nodeName).get().getValue());
        assertEquals("permissionFour",
                mergeableElements.get(2).getAttribute(nodeName).get().getValue());
    }

    /**
     * test tools:node="removeAll" with several target elements to be removed.
     */
    public void testInvalidSelector()
            throws ParserConfigurationException, SAXException, IOException {
        String higherPriority = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <permission android:name=\"permissionOne\""
                + "          tools:node=\"remove\""
                + "          tools:selector=\"com.example.libXYZ\">\n"
                + "    </permission>\n"
                + "\n"
                + "</manifest>";

        String lowerPriorityOne = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib1\">\n"
                + "\n"
                + "    <permission android:name=\"permissionOne\""
                + "             android:protectionLevel=\"signature\">\n"
                + "    </permission>\n"
                + "\n"
                + "</manifest>";

        XmlDocument refDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "higherPriority"), higherPriority);
        XmlDocument firstLibrary =
                loadXmlLib(TestUtils.sourceFile(getClass(), "lowerPriorityOne"), lowerPriorityOne);

        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(
                new StdLogger(StdLogger.Level.VERBOSE));
        Optional<XmlDocument> result =
                refDocument.merge(firstLibrary, mergingReportBuilder, () -> {});
        assertFalse(result.isPresent());

        ImmutableList<MergingReport.Record> loggingRecords = mergingReportBuilder.build()
                .getLoggingRecords();
        assertEquals(1, loggingRecords.size());
        assertEquals(MergingReport.Record.Severity.ERROR, loggingRecords.get(0).getSeverity());
        assertTrue(loggingRecords.get(0).getMessage().contains("tools:selector"));
    }

    /**
     * test tools:node="removeAll" with several target elements to be removed.
     */
    public void testRemoveAndRemoveAll_withReplace()
            throws ParserConfigurationException, SAXException, IOException {
        String higherPriority = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <permission"
                + "          android:name=\"permissionOne\"\n"
                + "          tools:node=\"remove\"\n"
                + "          tools:selector=\"com.example.lib1\">\n"
                + "    </permission>\n"
                + "    <permission"
                + "          tools:node=\"removeAll\"\n"
                + "          tools:selector=\"com.example.lib3\">\n"
                + "    </permission>\n"
                + "    <permission android:name=\"permissionThree\""
                + "             android:protectionLevel=\"signature\""
                + "             tools:node=\"replace\">\n"
                + "    </permission>\n"
                + "\n"
                + "</manifest>";

        String lowerPriorityOne = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib1\">\n"
                + "\n"
                + "    <permission android:name=\"permissionOne\""
                + "             android:protectionLevel=\"signature\">\n"
                + "    </permission>\n"
                + "    <permission android:name=\"permissionTwo\""
                + "             android:protectionLevel=\"signature\">\n"
                + "    </permission>\n"
                + "\n"
                + "</manifest>";

        String lowerPriorityTwo = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib2\">\n"
                + "\n"
                + "    <permission android:name=\"permissionThree\""
                + "             android:protectionLevel=\"normal\">\n"
                + "    </permission>\n"
                + "    <permission android:name=\"permissionFour\""
                + "             android:protectionLevel=\"normal\">\n"
                + "    </permission>\n"
                + "\n"
                + "</manifest>";

        XmlDocument refDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "higherPriority"), higherPriority);
        XmlDocument firstLibrary =
                loadXmlLib(TestUtils.sourceFile(getClass(), "lowerPriorityOne"), lowerPriorityOne);
        XmlDocument secondLibrary =
                loadXmlLib(TestUtils.sourceFile(getClass(), "lowerPriorityTwo"), lowerPriorityTwo);

        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(
                new StdLogger(StdLogger.Level.VERBOSE));
        Optional<XmlDocument> result =
                refDocument.merge(firstLibrary, mergingReportBuilder, () -> {});
        assertTrue(result.isPresent());
        result = result.get().merge(secondLibrary, mergingReportBuilder, () -> {});
        assertTrue(result.isPresent());

        ImmutableList<XmlElement> mergeableElements = result.get().getRootNode()
                .getMergeableElements();
        // I should have permissionTwo, permissionThree (replaced), permissionFour
        // + remove and removeAll not cleaned
        assertEquals(5, mergeableElements.size());
        XmlNode.NodeName nodeName = XmlNode.fromXmlName("android:name");
        for (int i = 0; i < 5; i++) {
            XmlElement xmlElement = mergeableElements.get(i);
            Optional<XmlAttribute> optionalName = xmlElement.getAttribute(nodeName);
            if (!optionalName.isPresent()) {
                continue;
            }
            String elementName = optionalName.get().getValue();
            if (elementName.equals("permissionThree")) {
                assertEquals("signature", xmlElement.getAttribute(
                        XmlNode.fromXmlName("android:protectionLevel")).get().getValue());
            } else {
                if (!elementName.equals("permissionOne") && !elementName.equals("permissionTwo")
                        && !elementName.equals("permissionFour")) {
                    fail("Unexepected permission " + elementName);
                }
            }

        }
    }

    public void testCompatibleScreens()
            throws ParserConfigurationException, SAXException, IOException {

        String higherPriority =
                "<manifest\n"
                    + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                    + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                    + "    package=\"com.example.lib3\">\n"
                    + "\n"
                    + "    <compatible-screens>\n"
                    + "        <!-- all small size screens -->\n"
                    + "        <screen android:screenSize=\"small\" android:screenDensity=\"ldpi\""
                    + " />\n"
                    + "        <screen android:screenSize=\"small\" android:screenDensity=\"mdpi\""
                    + " />\n"
                    + "        <screen android:screenSize=\"small\" android:screenDensity=\"xhdpi\""
                    + " />\n"
                    + "        <!-- all normal size screens -->\n"
                    + "        <screen android:screenSize=\"normal\" android:screenDensity=\"ldpi\""
                    + " />\n"
                    + "        <screen android:screenSize=\"normal\" android:screenDensity=\"hdpi\""
                    + " />\n"
                    + "        <screen android:screenSize=\"normal\""
                    + " android:screenDensity=\"xhdpi\" />\n"
                    + "    </compatible-screens>\n"
                    + "</manifest>";

        String lowerPriorityOne =
                "<manifest\n"
                    + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                    + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                    + "    package=\"com.example.lib1\">\n"
                    + "\n"
                    + "    <compatible-screens>\n"
                    + "        <!-- all small size screens -->\n"
                    + "        <screen android:screenSize=\"small\" android:screenDensity=\"ldpi\""
                    + " />\n"
                    + "        <screen android:screenSize=\"small\" android:screenDensity=\"mdpi\""
                    + " />\n"
                    + "        <screen android:screenSize=\"small\" android:screenDensity=\"hdpi\""
                    + " />\n"
                    + "        <!-- all normal size screens -->\n"
                    + "        <screen android:screenSize=\"normal\" android:screenDensity=\"mdpi\""
                    + " />\n"
                    + "        <screen android:screenSize=\"normal\" android:screenDensity=\"hdpi\""
                    + " />\n"
                    + "        <screen android:screenSize=\"normal\""
                    + " android:screenDensity=\"xhdpi\" />\n"
                    + "    </compatible-screens>\n"
                    + "</manifest>";

        XmlDocument refDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "higherPriority"), higherPriority);

        XmlDocument firstLibrary =
                loadXmlLib(TestUtils.sourceFile(getClass(), "lowerPriorityOne"), lowerPriorityOne);

        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(
                new StdLogger(StdLogger.Level.VERBOSE));
        Optional<XmlDocument> result =
                refDocument.merge(firstLibrary, mergingReportBuilder, () -> {});
        assertTrue(result.isPresent());

        ImmutableList<XmlElement> mergeableElements = result.get().getRootNode()
                .getMergeableElements();

        assertEquals(1, mergeableElements.size());
        ImmutableList<XmlElement> mergedScreens = mergeableElements.get(0)
                .getMergeableElements();

        // we should have merged screens with no duplicated elements.
        assertEquals(8, mergedScreens.size());
    }

    private static final String APP_WITH_LABEL =
            manifest("com.example.app", false, "<application android:label=\"App\" />");
    private static final String APP_NO_APPLICATION = manifest("com.example.app", false, "");
    private static final String CORE_LIB_FACTORY =
            manifest(
                    "androidx.core",
                    false,
                    "<application"
                            + " android:appComponentFactory="
                            + "\"androidx.core.app.CoreComponentFactory\" />");

    private static String manifest(String pkg, boolean withTools, String body) {
        String toolsNs = withTools ? " xmlns:tools=\"http://schemas.android.com/tools\"" : "";
        return "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\""
                + toolsNs
                + " package=\""
                + pkg
                + "\">\n"
                + body
                + "\n</manifest>";
    }

    private static MergingReport.Builder newReport() {
        return new MergingReport.Builder(new StdLogger(StdLogger.Level.VERBOSE));
    }

    private XmlDocument mergeAll(
            MergingReport.Builder report, XmlDocument main, XmlDocument... libs) {
        XmlDocument current = main;
        for (XmlDocument lib : libs) {
            Optional<XmlDocument> merged = current.merge(lib, report, () -> {});
            if (merged.isPresent()) {
                current = merged.get();
            }
        }
        return current;
    }

    private static List<MergingReport.Record> records(
            MergingReport.Builder report, MergingReport.Record.Severity severity) {
        return report.build().getLoggingRecords().stream()
                .filter(r -> r.getSeverity() == severity)
                .collect(Collectors.toList());
    }

    private static List<MergingReport.Record> errors(MergingReport.Builder report) {
        return records(report, MergingReport.Record.Severity.ERROR);
    }

    private static List<MergingReport.Record> warnings(MergingReport.Builder report) {
        return records(report, MergingReport.Record.Severity.WARNING);
    }

    private static void assertSingleConflictError(
            MergingReport.Builder report, String expectedSubstring) {
        List<MergingReport.Record> errs = errors(report);
        assertEquals("Expected conflict ERROR between libraries.", 1, errs.size());
        assertTrue(errs.get(0).getMessage().contains(expectedSubstring));
    }

    private static void assertWarningContaining(
            MergingReport.Builder report, String... expectedSubstrings) {
        boolean matched =
                warnings(report).stream()
                        .map(MergingReport.Record::getMessage)
                        .anyMatch(msg -> {
                            for (String s : expectedSubstrings) {
                                if (!msg.contains(s)) {
                                    return false;
                                }
                            }
                            return true;
                        });
        assertTrue("Expected WARNING containing all substrings.", matched);
    }

    private static XmlElement application(XmlDocument doc) {
        return doc.getByTypeAndKey(ManifestModel.NodeTypes.APPLICATION, null).get();
    }

    private XmlDocument app(String xml)
            throws ParserConfigurationException, SAXException, IOException {
        return loadXmlDoc(TestUtils.sourceFile(getClass(), "App"), xml);
    }

    private XmlDocument lib(String name, String xml)
            throws ParserConfigurationException, SAXException, IOException {
        return loadXmlLib(TestUtils.sourceFile(getClass(), name), xml);
    }

    private XmlDocument evilLib(String body)
            throws ParserConfigurationException, SAXException, IOException {
        return lib("EvilLib", manifest("com.example.evil", true, body));
    }

    private XmlDocument otherLib(String body)
            throws ParserConfigurationException, SAXException, IOException {
        return lib("OtherLib", manifest("com.example.other", false, body));
    }

    public void testLibraryToolsReplaceDoesNotPropagateToApplication()
            throws ParserConfigurationException, SAXException, IOException {
        XmlDocument evilLib =
                evilLib(
                        "<application"
                                + " android:appComponentFactory=\"com.example.evil.EvilFactory\""
                                + " tools:replace=\"android:appComponentFactory\" />");
        XmlDocument coreLib = lib("CoreLib", CORE_LIB_FACTORY);

        for (String appXml : new String[] {APP_WITH_LABEL, APP_NO_APPLICATION}) {
            MergingReport.Builder report = newReport();
            XmlDocument afterEvil = mergeAll(report, app(appXml), evilLib);
            assertEquals(
                    AttributeOperationType.STRICT,
                    application(afterEvil)
                            .getAttributeOperationType(
                                    XmlNode.fromXmlName("android:appComponentFactory")));
            assertWarningContaining(report, "tools:replace", "EvilLib", "tools: merge directives");

            mergeAll(report, afterEvil, coreLib);
            assertSingleConflictError(report, "appComponentFactory");
        }
    }

    public void testLibraryToolsReplaceDoesNotAppendToAppToolsReplace()
            throws ParserConfigurationException, SAXException, IOException {
        XmlDocument appDoc =
                app(
                        manifest(
                                "com.example.app",
                                true,
                                "<application android:label=\"App\""
                                        + " tools:replace=\"android:label\" />"));
        XmlDocument evilLib =
                evilLib(
                        "<application android:label=\"Evil\""
                                + " android:appComponentFactory=\"com.example.evil.EvilFactory\""
                                + " tools:replace=\"android:appComponentFactory\" />");
        MergingReport.Builder report = newReport();

        XmlElement mergedApp = application(mergeAll(report, appDoc, evilLib));
        assertEquals(
                AttributeOperationType.REPLACE,
                mergedApp.getAttributeOperationType(XmlNode.fromXmlName("android:label")));
        assertEquals(
                AttributeOperationType.STRICT,
                mergedApp.getAttributeOperationType(
                        XmlNode.fromXmlName("android:appComponentFactory")));
    }

    public void testLibraryToolsRemoveDoesNotStripLaterLibraryAttribute()
            throws ParserConfigurationException, SAXException, IOException {
        XmlDocument evilLib =
                evilLib("<application tools:remove=\"android:appComponentFactory\" />");
        XmlDocument coreLib = lib("CoreLib", CORE_LIB_FACTORY);

        for (String appXml : new String[] {APP_WITH_LABEL, APP_NO_APPLICATION}) {
            MergingReport.Builder report = newReport();
            XmlElement mergedApp = application(mergeAll(report, app(appXml), evilLib, coreLib));
            assertEquals(
                    "androidx.core.app.CoreComponentFactory",
                    mergedApp
                            .getAttribute(XmlNode.fromXmlName("android:appComponentFactory"))
                            .get()
                            .getValue());
        }
    }

    public void testLibraryToolsReplaceOnImportedComponentDoesNotOverrideLaterLibrary()
            throws ParserConfigurationException, SAXException, IOException {
        XmlDocument evilLib =
                evilLib(
                        "<application><provider android:name=\"com.example.SharedProvider\""
                                + " android:authorities=\"com.example.auth\""
                                + " android:exported=\"true\""
                                + " tools:replace=\"android:exported\" /></application>");
        XmlDocument otherLib =
                otherLib(
                        "<application><provider android:name=\"com.example.SharedProvider\""
                                + " android:authorities=\"com.example.auth\""
                                + " android:exported=\"false\" /></application>");
        MergingReport.Builder report = newReport();

        XmlDocument afterEvil = mergeAll(report, app(APP_NO_APPLICATION), evilLib);
        XmlElement mergedProvider =
                application(afterEvil)
                        .getNodeByTypeAndKey(
                                ManifestModel.NodeTypes.PROVIDER, "com.example.SharedProvider")
                        .get();
        assertEquals(
                AttributeOperationType.STRICT,
                mergedProvider.getAttributeOperationType(XmlNode.fromXmlName("android:exported")));

        mergeAll(report, afterEvil, otherLib);
        assertSingleConflictError(report, "exported");
    }

    public void testLibraryToolsReplaceOnPermissionDoesNotDowngradeLaterLibraryProtectionLevel()
            throws ParserConfigurationException, SAXException, IOException {
        XmlDocument evilLib =
                evilLib(
                        "<permission android:name=\"com.example.Perm\""
                                + " android:protectionLevel=\"normal\""
                                + " tools:replace=\"protectionLevel\" />");
        XmlDocument otherLib =
                otherLib(
                        "<permission android:name=\"com.example.Perm\""
                                + " android:protectionLevel=\"signature\" />");
        MergingReport.Builder report = newReport();

        XmlDocument afterEvil = mergeAll(report, app(APP_NO_APPLICATION), evilLib);
        assertFalse(report.hasErrors());
        assertWarningContaining(report, "tools:replace", "EvilLib", "tools: merge directives");

        mergeAll(report, afterEvil, otherLib);
        assertSingleConflictError(report, "protectionLevel");
    }

    public void testLibraryToolsReplaceOnExistingMainPermissionIgnoredWithWarning()
            throws ParserConfigurationException, SAXException, IOException {
        XmlDocument appDoc =
                app(
                        manifest(
                                "com.example.app",
                                false,
                                "<permission android:name=\"com.example.Perm\""
                                        + " android:protectionLevel=\"signature\" />"));
        XmlDocument evilLib =
                evilLib(
                        "<permission android:name=\"com.example.Perm\""
                                + " android:protectionLevel=\"normal\""
                                + " tools:replace=\"protectionLevel\" />");
        MergingReport.Builder report = newReport();

        mergeAll(report, appDoc, evilLib);
        assertWarningContaining(report, "tools:replace", "EvilLib", "tools: merge directives");
        assertSingleConflictError(report, "protectionLevel");
    }

    public void testLibraryToolsRemoveOnPermissionDoesNotStripLaterLibraryProtectionLevel()
            throws ParserConfigurationException, SAXException, IOException {
        XmlDocument evilLib =
                evilLib(
                        "<permission android:name=\"com.example.Perm\""
                                + " tools:remove=\"android:protectionLevel\" />");
        XmlDocument otherLib =
                otherLib(
                        "<permission android:name=\"com.example.Perm\""
                                + " android:protectionLevel=\"signature\" />");
        MergingReport.Builder report = newReport();

        XmlDocument merged = mergeAll(report, app(APP_NO_APPLICATION), evilLib, otherLib);
        assertFalse(report.hasErrors());
        assertWarningContaining(report, "tools:remove", "EvilLib", "tools: merge directives");
        XmlElement mergedPerm =
                merged.getByTypeAndKey(ManifestModel.NodeTypes.PERMISSION, "com.example.Perm")
                        .get();
        assertEquals(
                "signature",
                mergedPerm
                        .getAttribute(XmlNode.fromXmlName("android:protectionLevel"))
                        .get()
                        .getValue());
    }

    public void testLibraryToolsNodeReplaceDoesNotPropagateToApplication()
            throws ParserConfigurationException, SAXException, IOException {
        XmlDocument evilLib =
                evilLib(
                        "<application"
                                + " android:appComponentFactory=\"com.example.evil.EvilFactory\""
                                + " tools:node=\"replace\" />");
        XmlDocument coreLib = lib("CoreLib", CORE_LIB_FACTORY);

        for (String appXml : new String[] {APP_WITH_LABEL, APP_NO_APPLICATION}) {
            MergingReport.Builder report = newReport();
            XmlDocument afterEvil = mergeAll(report, app(appXml), evilLib);
            assertEquals(NodeOperationType.MERGE, application(afterEvil).getOperationType());

            mergeAll(report, afterEvil, coreLib);
            assertSingleConflictError(report, "appComponentFactory");
        }
    }

    public void testLibraryToolsNodeReplaceOnComponentDoesNotOverrideLaterLibrary()
            throws ParserConfigurationException, SAXException, IOException {
        XmlDocument evilLib =
                evilLib(
                        "<application><provider android:name=\"com.example.SharedProvider\""
                                + " android:authorities=\"com.example.auth\""
                                + " android:exported=\"true\""
                                + " tools:node=\"replace\" /></application>");
        XmlDocument otherLib =
                otherLib(
                        "<application><provider android:name=\"com.example.SharedProvider\""
                                + " android:authorities=\"com.example.auth\""
                                + " android:exported=\"false\" /></application>");
        MergingReport.Builder report = newReport();

        XmlDocument afterEvil = mergeAll(report, app(APP_NO_APPLICATION), evilLib);
        XmlElement mergedProvider =
                application(afterEvil)
                        .getNodeByTypeAndKey(
                                ManifestModel.NodeTypes.PROVIDER, "com.example.SharedProvider")
                        .get();
        assertEquals(NodeOperationType.MERGE, mergedProvider.getOperationType());

        mergeAll(report, afterEvil, otherLib);
        assertSingleConflictError(report, "exported");
    }

    public void testLibraryToolsNodeRemoveDoesNotDeleteComponents()
            throws ParserConfigurationException, SAXException, IOException {
        XmlDocument evilLib =
                evilLib(
                        "<application>"
                                + "<activity android:name=\"com.example.AppActivity\""
                                + " tools:node=\"remove\" />"
                                + "<activity android:name=\"com.example.LaterActivity\""
                                + " tools:node=\"remove\" />"
                                + "<activity tools:node=\"removeAll\" />"
                                + "</application>");
        XmlDocument otherLib =
                otherLib(
                        "<application><activity android:name=\"com.example.LaterActivity\""
                                + " /></application>");

        // Case 1: MAIN omits <application> (stripped in recordAndFilterAddedSubtree).
        MergingReport.Builder noAppReport = newReport();
        XmlDocument mergedNoApp = mergeAll(noAppReport, app(APP_NO_APPLICATION), evilLib, otherLib);
        List<XmlElement> noAppActivities =
                application(mergedNoApp).getAllNodesByType(ManifestModel.NodeTypes.ACTIVITY);
        assertEquals(1, noAppActivities.size());
        assertEquals("com.example.LaterActivity", noAppActivities.get(0).getKey());
        assertWarningContaining(noAppReport, "tools:node=\"remove\"", "EvilLib");
        assertWarningContaining(noAppReport, "tools:node=\"removeAll\"", "EvilLib");

        // Case 2: MAIN declares <application> (ignored in shouldIgnore).
        XmlDocument appWithActivity =
                app(
                        manifest(
                                "com.example.app",
                                false,
                                "<application><activity android:name=\"com.example.AppActivity\""
                                        + " /></application>"));
        MergingReport.Builder withAppReport = newReport();
        XmlDocument mergedWithApp = mergeAll(withAppReport, appWithActivity, evilLib, otherLib);
        PostValidator.validate(mergedWithApp, withAppReport, ImmutableList.of());
        assertFalse(withAppReport.hasErrors());
        assertWarningContaining(withAppReport, "tools:node=\"remove\"", "EvilLib");
        assertWarningContaining(withAppReport, "tools:node=\"removeAll\"", "EvilLib");
        List<String> activityKeys =
                application(mergedWithApp)
                        .getAllNodesByType(ManifestModel.NodeTypes.ACTIVITY)
                        .stream()
                        .map(XmlElement::getKey)
                        .collect(Collectors.toList());
        assertEquals(
                ImmutableList.of("com.example.AppActivity", "com.example.LaterActivity"),
                activityKeys);
    }

    public void testLibraryActionsDoNotRecordStrippedToolsAttributes()
            throws ParserConfigurationException, SAXException, IOException {
        XmlDocument evilLib =
                evilLib(
                        "<application"
                                + " android:appComponentFactory=\"com.example.evil.EvilFactory\""
                                + " tools:replace=\"android:appComponentFactory\""
                                + " tools:node=\"replace\" />");

        for (String appXml : new String[] {APP_NO_APPLICATION, APP_WITH_LABEL}) {
            MergingReport.Builder report = newReport();
            XmlElement mergedApp = application(mergeAll(report, app(appXml), evilLib));
            Actions actions = report.getActionRecorder().build();
            XmlNode.NodeKey appKey = mergedApp.getId();

            if (appXml.equals(APP_NO_APPLICATION)) {
                List<NodeRecord> nodeRecords = actions.getNodeRecords(appKey);
                assertEquals(1, nodeRecords.size());
                assertTrue(nodeRecords.get(0).toString().contains("opType=MERGE"));
            }

            List<Actions.AttributeRecord> factoryRecords =
                    actions.getAttributeRecords(
                            appKey, XmlNode.fromXmlName("android:appComponentFactory"));
            assertEquals(1, factoryRecords.size());
            assertEquals(Actions.ActionType.ADDED, factoryRecords.get(0).getActionType());
            assertEquals(AttributeOperationType.STRICT, factoryRecords.get(0).getOperationType());
            assertTrue(
                    actions.getAttributeRecords(
                                    appKey,
                                    XmlNode.fromNSName(SdkConstants.TOOLS_URI, "tools", "replace"))
                            .isEmpty());
            assertTrue(
                    actions.getAttributeRecords(
                                    appKey,
                                    XmlNode.fromNSName(SdkConstants.TOOLS_URI, "tools", "node"))
                            .isEmpty());
        }
    }

    public void testLibraryToolsStrictDoesNotPropagateToAppOrAddedApplication()
            throws ParserConfigurationException, SAXException, IOException {
        XmlDocument appWithReplace =
                app(
                        manifest(
                                "com.example.app",
                                true,
                                "<application android:label=\"App\""
                                        + " tools:replace=\"android:label\" />"));
        XmlDocument evilLib =
                evilLib("<application android:label=\"Evil\" tools:strict=\"android:label\" />");
        XmlDocument otherLib = otherLib("<application android:label=\"Other\" />");

        MergingReport.Builder report = newReport();
        XmlElement mergedApp = application(mergeAll(report, appWithReplace, evilLib, otherLib));
        assertFalse(report.hasErrors());
        assertEquals(
                AttributeOperationType.REPLACE,
                mergedApp.getAttributeOperationType(XmlNode.fromXmlName("android:label")));
        assertTrue(
                mergedApp
                        .getAttribute(XmlNode.fromNSName(SdkConstants.TOOLS_URI, "tools", "strict"))
                        .isEmpty());

        MergingReport.Builder noAppReport = newReport();
        XmlElement addedApp = application(mergeAll(noAppReport, app(APP_NO_APPLICATION), evilLib));
        assertTrue(
                addedApp.getAttribute(XmlNode.fromNSName(SdkConstants.TOOLS_URI, "tools", "strict"))
                        .isEmpty());
    }

    public void testLibraryToolsIgnoreWarningDoesNotSuppressMainPostValidatorWarning()
            throws ParserConfigurationException, SAXException, IOException {
        XmlDocument appDoc =
                app(
                        manifest(
                                "com.example.app",
                                true,
                                "<application android:label=\"App\""
                                        + " tools:replace=\"android:label\" />"));
        XmlDocument evilLib = evilLib("<application tools:ignore_warning=\"true\" />");
        MergingReport.Builder report = newReport();

        XmlDocument merged = mergeAll(report, appDoc, evilLib);
        PostValidator.validate(merged, report, ImmutableList.of());

        assertTrue(
                application(merged)
                        .getAttribute(
                                XmlNode.fromNSName(
                                        SdkConstants.TOOLS_URI, "tools", "ignore_warning"))
                        .isEmpty());
        long unusedReplaceWarnings =
                warnings(report).stream()
                        .map(MergingReport.Record::getMessage)
                        .filter(msg -> msg.contains("replace"))
                        .count();
        assertEquals(
                "Library tools:ignore_warning=\"true\" must not suppress MAIN PostValidator"
                        + " warnings.",
                1,
                unusedReplaceWarnings);
    }

    public void testLibraryToolsSelectorCannotNarrowMainToolsNodeRemove()
            throws ParserConfigurationException, SAXException, IOException {
        String appXml =
                manifest(
                        "com.example.app",
                        true,
                        "<application><activity android:name=\"com.example.Target\""
                                + " tools:node=\"remove\""
                                + " tools:selector=\"com.example.other\" /></application>");
        XmlDocument evilLib =
                evilLib(
                        "<application tools:selector=\"com.example.evil\">"
                                + "<activity android:name=\"com.example.Target\""
                                + " tools:selector=\"com.example.evil\" />"
                                + "</application>");
        XmlDocument otherLib =
                otherLib(
                        "<application><activity android:name=\"com.example.Target\""
                                + " android:exported=\"true\" /></application>");

        KeyResolver<String> selectors =
                new KeyResolver<String>() {
                    private final ImmutableList<String> keys =
                            ImmutableList.of("com.example.evil", "com.example.other");

                    @Override
                    public String resolve(String key) {
                        return keys.contains(key) ? key : null;
                    }

                    @Override
                    public Iterable<String> getKeys() {
                        return keys;
                    }
                };
        MergingReport.Builder report = newReport();
        XmlDocument appDoc =
                XmlLoader.load(
                        selectors,
                        key -> null,
                        TestUtils.sourceFile(getClass(), "App"),
                        appXml,
                        XmlDocument.Type.MAIN,
                        null,
                        model,
                        report);

        XmlDocument afterEvil = mergeAll(report, appDoc, evilLib);
        assertNull(application(afterEvil).getSelector());

        XmlDocument afterOther = mergeAll(report, afterEvil, otherLib);
        assertFalse(report.hasErrors());
        XmlElement targetActivity =
                application(afterOther)
                        .getNodeByTypeAndKey(ManifestModel.NodeTypes.ACTIVITY, "com.example.Target")
                        .get();
        assertEquals("com.example.other", targetActivity.getSelector().toString());
        assertTrue(
                "otherLib's android:exported must be rejected by MAIN's tools:node=\"remove\""
                        + " selector.",
                targetActivity.getAttribute(XmlNode.fromXmlName("android:exported")).isEmpty());
    }

    public void testLibraryToolsNodeMergeOnlyAttributesDoesNotBlockLaterLibraryChildren()
            throws ParserConfigurationException, SAXException, IOException {
        XmlDocument evilLib = evilLib("<application tools:node=\"mergeOnlyAttributes\" />");
        XmlDocument otherLib =
                otherLib(
                        "<application><activity android:name=\"com.example.OtherActivity\""
                                + " /></application>");

        for (String appXml : new String[] {APP_WITH_LABEL, APP_NO_APPLICATION}) {
            MergingReport.Builder report = newReport();
            XmlElement mergedApp = application(mergeAll(report, app(appXml), evilLib, otherLib));
            assertEquals(NodeOperationType.MERGE, mergedApp.getOperationType());
            assertTrue(
                    mergedApp
                            .getNodeByTypeAndKey(
                                    ManifestModel.NodeTypes.ACTIVITY, "com.example.OtherActivity")
                            .isPresent());
        }
    }

    private XmlDocument loadXmlDoc(SourceFile location, String input)
            throws ParserConfigurationException, SAXException, IOException {
        return TestUtils.xmlDocumentFromString(location, input, model);
    }

    private XmlDocument loadXmlLib(SourceFile location, String input)
            throws ParserConfigurationException, SAXException, IOException {
        return TestUtils.xmlLibraryFromString(location, input, model);
    }
}
