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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.when;

import com.android.SdkConstants;
import com.android.ide.common.blame.SourceFile;
import com.android.manifmerger.MergingReport.Record;
import com.android.manifmerger.MergingReport.Record.Severity;
import com.android.utils.StdLogger;

import org.junit.Before;
import org.junit.Test;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.MockitoAnnotations;
import org.w3c.dom.Attr;
import org.xml.sax.SAXException;

import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

import javax.xml.parsers.ParserConfigurationException;

/** Tests for {@link XmlAttribute} class */
public final class XmlAttributeTest {

    private final ManifestModel mModel = new ManifestModel();

    @Mock
    XmlDocument mXmlDocument;

    @Mock
    XmlElement mXmlElement;

    @Mock
    Attr mAttr;

    @Before
    public void setUp() throws Exception {
        MockitoAnnotations.initMocks(this);

        when(mAttr.getNamespaceURI()).thenReturn(SdkConstants.ANDROID_URI);
        when(mAttr.getPrefix()).thenReturn("android");
        when(mAttr.getLocalName()).thenReturn("name");

        when(mXmlElement.getType()).thenReturn(ManifestModel.NodeTypes.ACTIVITY);
        when(mXmlElement.getDocument()).thenReturn(mXmlDocument);
        when(mXmlDocument.getNamespace()).thenReturn("com.foo.bar");
    }

    @Test
    public void testPackageSubstitution_noDot() {

        when(mAttr.getValue()).thenReturn("ActivityOne");
        // this will reset the package.
        assertNotNull(new XmlAttribute(mXmlElement, mAttr,
                AttributeModel.newModel("ActivityOne").setIsPackageDependent().build()));
        Mockito.verify(mAttr).setValue("com.foo.bar.ActivityOne");
    }

    @Test
    public void testPackageSubstitution_withDot() {

        when(mAttr.getValue()).thenReturn(".ActivityOne");
        // this will reset the package.
        assertNotNull(new XmlAttribute(mXmlElement, mAttr,
                AttributeModel.newModel("ActivityOne").setIsPackageDependent().build()));
        Mockito.verify(mAttr).setValue("com.foo.bar.ActivityOne");
    }

    @Test
    public void testNoPackageSubstitution() {

        when(mAttr.getValue()).thenReturn("com.foo.foo2.ActivityOne");
        // this will NOT reset the package.
        assertNotNull(new XmlAttribute(mXmlElement, mAttr,
                AttributeModel.newModel("ActivityOne").setIsPackageDependent().build()));
        Mockito.verify(mAttr).getValue();
        Mockito.verifyNoMoreInteractions(mAttr);
    }

    @Test
    public void testAttributeRemoval()
            throws ParserConfigurationException, SAXException, IOException {
        String higherPriority = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\"\n"
                + "         tools:remove=\"theme\"/>\n"
                + "\n"
                + "</manifest>";

        String lowerPriority = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" \n"
                + "         android:theme=\"@oldtheme\"/>\n"
                + "\n"
                + "</manifest>";

        XmlDocument refDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "higherPriority"), higherPriority);
        XmlDocument otherDocument =
                loadXmlLib(TestUtils.sourceFile(getClass(), "lowerPriority"), lowerPriority);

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

        // verify that only android:name and tools:remove remains in the result.
        List<XmlAttribute> attributes = activityOne.get().getAttributes();
        assertEquals(2, attributes.size());
        assertTrue(activityOne.get().getAttribute(
                XmlNode.fromXmlName("android:name")).isPresent());
        assertTrue(activityOne.get().getAttribute(
                XmlNode.fromNSName(SdkConstants.TOOLS_URI, "tools", "remove")).isPresent());

        Actions actions = mergingReportBuilder.getActionRecorder().build();
        // check the recorded actions.
        List<Actions.AttributeRecord> attributeRecords =
                actions.getAttributeRecords(activityOne.get().getId(),
                        XmlNode.fromXmlName("android:theme"));
        assertNotNull(attributeRecords);
        assertEquals(1, attributeRecords.size());
        Actions.AttributeRecord attributeRecord = attributeRecords.get(0);
        assertEquals(Actions.ActionType.REJECTED, attributeRecord.getActionType());
        assertEquals(AttributeOperationType.REMOVE, attributeRecord.getOperationType());
        assertEquals(6, attributeRecord.getActionLocation().getPosition().getStartLine());
    }

    @Test
    public void testNamespaceAwareAttributeRemoval()
            throws ParserConfigurationException, SAXException, IOException {
        String higherPriority = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\"\n"
                + "         tools:remove=\"android:theme\"/>\n"
                + "\n"
                + "</manifest>";

        String lowerPriority = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" \n"
                + "         android:theme=\"@oldtheme\"/>\n"
                + "\n"
                + "</manifest>";

        XmlDocument refDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "higherPriority"), higherPriority);
        XmlDocument otherDocument =
                loadXmlLib(TestUtils.sourceFile(getClass(), "lowerPriority"), lowerPriority);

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

        List<XmlAttribute> attributes = activityOne.get().getAttributes();
        assertEquals(2, attributes.size());
        assertTrue(activityOne.get().getAttribute(
                XmlNode.fromXmlName("android:name")).isPresent());
        assertTrue(activityOne.get().getAttribute(
                XmlNode.fromNSName(SdkConstants.TOOLS_URI, "tools", "remove")).isPresent());
    }

    @Test
    public void testMultipleAttributesRemoval()
            throws ParserConfigurationException, SAXException, IOException {
        String higherPriority = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\"\n"
                + "         tools:remove=\"theme, exported\"/>\n"
                + "\n"
                + "</manifest>";

        String lowerPriority = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" \n"
                + "         android:exported=\"true\"\n"
                + "         android:theme=\"@oldtheme\"/>\n"
                + "\n"
                + "</manifest>";

        XmlDocument refDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "higherPriority"), higherPriority);
        XmlDocument otherDocument =
                loadXmlLib(TestUtils.sourceFile(getClass(), "lowerPriority"), lowerPriority);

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

        List<XmlAttribute> attributes = activityOne.get().getAttributes();
        assertEquals(2, attributes.size());
        assertTrue(activityOne.get().getAttribute(
                XmlNode.fromXmlName("android:name")).isPresent());
        assertTrue(activityOne.get().getAttribute(
                XmlNode.fromNSName(SdkConstants.TOOLS_URI, "tools", "remove")).isPresent());
    }

    @Test
    public void testDeepAttributeRemoval()
            throws ParserConfigurationException, SAXException, IOException {
        String higherPriority = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\"\n"
                + "         tools:remove=\"theme, exported\"/>\n"
                + "\n"
                + "</manifest>";

        String lowerPriority = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" \n"
                + "         android:screenOrientation=\"landscape\"\n"
                + "         android:theme=\"@oldtheme\"/>\n"
                + "\n"
                + "</manifest>";

        String evenLowerPriority = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" \n"
                + "         android:theme=\"@oldtheme\"\n"
                + "         android:exported=\"true\"/>\n"
                + "\n"
                + "</manifest>";

        XmlDocument highPriority =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "highPriority"), higherPriority);
        XmlDocument lowPriority =
                loadXmlLib(TestUtils.sourceFile(getClass(), "lowPriority"), lowerPriority);
        XmlDocument lowestPriority =
                loadXmlLib(TestUtils.sourceFile(getClass(), "lowestPriority"), evenLowerPriority);

        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(
                new StdLogger(StdLogger.Level.VERBOSE));
        Optional<XmlDocument> result =
                highPriority.merge(lowPriority, mergingReportBuilder, () -> {});
        assertTrue(result.isPresent());
        XmlDocument resultDocument = result.get();
        result = resultDocument.merge(lowestPriority, mergingReportBuilder, () -> {});
        assertTrue(result.isPresent());
        resultDocument = result.get();

        Optional<XmlElement> activityOne = resultDocument.getRootNode()
                .getNodeByTypeAndKey(ManifestModel.NodeTypes.ACTIVITY,
                        "com.example.lib3.activityOne");
        assertTrue(activityOne.isPresent());

        List<XmlAttribute> attributes = activityOne.get().getAttributes();
        assertEquals(3, attributes.size());
        assertTrue(activityOne.get().getAttribute(
                XmlNode.fromXmlName("android:name")).isPresent());
        assertTrue(activityOne.get().getAttribute(
                XmlNode.fromXmlName("android:screenOrientation")).isPresent());
        assertTrue(activityOne.get().getAttribute(
                XmlNode.fromNSName(SdkConstants.TOOLS_URI, "tools", "remove")).isPresent());

        Actions actions = mergingReportBuilder.getActionRecorder().build();
        // check the recorded actions.
        List<Actions.AttributeRecord> attributeRecords =
                actions.getAttributeRecords(activityOne.get().getId(),
                        XmlNode.fromXmlName("android:theme"));
        assertNotNull(attributeRecords);

        // theme was removed twice...
        assertEquals(2, attributeRecords.size());
        Actions.AttributeRecord attributeRecord = attributeRecords.get(0);
        assertEquals(Actions.ActionType.REJECTED, attributeRecord.getActionType());
        assertEquals(AttributeOperationType.REMOVE, attributeRecord.getOperationType());
        assertEquals("XmlAttributeTest#lowPriority",
                attributeRecord.getActionLocation().getFile().print(true));
        assertEquals(7, attributeRecord.getActionLocation().getPosition().getStartLine());

        attributeRecord = attributeRecords.get(1);
        assertEquals(Actions.ActionType.REJECTED, attributeRecord.getActionType());
        assertEquals(AttributeOperationType.REMOVE, attributeRecord.getOperationType());
        assertEquals("XmlAttributeTest#lowestPriority",
                attributeRecord.getActionLocation().getFile().print(true));
        assertEquals(6, attributeRecord.getActionLocation().getPosition().getStartLine());
    }

    @Test
    public void testDefaultValueIllegalOverriding()
            throws ParserConfigurationException, SAXException, IOException {
        String higherPriority = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                // implicit required=true attribute present.
                + "    <uses-library android:name=\"libraryOne\"/>\n"
                + "    <permission android:name=\"permissionOne\"/>\n"
                + "\n"
                + "</manifest>";

        String lowerPriority = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <uses-library android:name=\"libraryOne\" android:required=\"false\"/>\n"
                + "    <permission android:name=\"permissionOne\" "
                + "          android:protectionLevel=\"dangerous\"/>\n"
                + "\n"
                + "</manifest>";

        XmlDocument refDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "higherPriority"), higherPriority);
        XmlDocument otherDocument =
                loadXmlLib(TestUtils.sourceFile(getClass(), "lowerPriority"), lowerPriority);

        MergingReport.Builder mergingReportBuilder = new MergingReport.Builder(
                new StdLogger(StdLogger.Level.VERBOSE));
        Optional<XmlDocument> result =
                refDocument.merge(otherDocument, mergingReportBuilder, () -> {});
        assertTrue(result.isPresent());

    }

    @Test
    public void testToolsAttributeMerging()
            throws ParserConfigurationException, SAXException, IOException {
        String higherPriority = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\"\n"
                + "         tools:remove=\"theme,exported\"/>\n"
                + "\n"
                + "</manifest>";

        String lowerPriority = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" \n"
                +"          tools:remove=\"bar\"/>\n"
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

        Optional<XmlElement> activityOne = result.get().getRootNode()
                .getNodeByTypeAndKey(ManifestModel.NodeTypes.ACTIVITY,
                        "com.example.lib3.activityOne");
        assertTrue(activityOne.isPresent());

        // verify that only android:name and tools:remove remains in the result.
        List<XmlAttribute> attributes = activityOne.get().getAttributes();
        assertEquals(2, attributes.size());
        assertTrue(activityOne.get().getAttribute(
                XmlNode.fromXmlName("android:name")).isPresent());
        Optional<XmlAttribute> toolsRemove = activityOne.get().getAttribute(
                XmlNode.fromNSName(SdkConstants.TOOLS_URI, "tools", "remove"));
        assertTrue(toolsRemove.isPresent());
        assertEquals("theme,exported,bar", toolsRemove.get().getValue());

    }

    @Test
    public void testToolsNodeAttributeNotMerging()
            throws ParserConfigurationException, SAXException, IOException {
        String higherPriority = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "    <activity android:name=\"activityOne\"\n"
                + "         tools:node=\"replace\"/>\n"
                + "\n"
                + "</manifest>";

        String lowerPriority = ""
                + "<manifest\n"
                + "    xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                + "    package=\"com.example.lib3\">\n"
                + "\n"
                + "\n"
                + "    <activity android:name=\"activityOne\" \n"
                +"          tools:node=\"remove\"/>\n"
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

        Optional<XmlElement> activityOne = result.get().getRootNode()
                .getNodeByTypeAndKey(ManifestModel.NodeTypes.ACTIVITY,
                        "com.example.lib3.activityOne");
        assertTrue(activityOne.isPresent());

        // verify that only android:name and tools:remove remains in the result.
        List<XmlAttribute> attributes = activityOne.get().getAttributes();
        assertEquals(2, attributes.size());
        assertTrue(activityOne.get().getAttribute(
                XmlNode.fromXmlName("android:name")).isPresent());
        Optional<XmlAttribute> toolsRemove = activityOne.get().getAttribute(
                XmlNode.fromNSName(SdkConstants.TOOLS_URI, "tools", "node"));
        assertTrue(toolsRemove.isPresent());
        assertEquals("remove", toolsRemove.get().getValue());
        XmlElement e = refDocument.getByTypeAndKey(ManifestModel.NodeTypes.ACTIVITY, null).get();
        assertTrue(refDocument.originalNodeOperation.get(e.getXml()).toXmlName().equals("replace"));
    }

    private XmlDocument loadXmlDoc(SourceFile location, String input)
            throws ParserConfigurationException, SAXException, IOException {
        return TestUtils.xmlDocumentFromString(location, input, mModel);
    }

    private XmlDocument loadXmlLib(SourceFile location, String input)
            throws ParserConfigurationException, SAXException, IOException {
        return TestUtils.xmlLibraryFromString(location, input, mModel);
    }

    @Test
    public void testConflictErrorProvenance()
            throws ParserConfigurationException, SAXException, IOException {
        String highPriority =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\""
                        + " package=\"com.example.app\">\n"
                        + "    <activity android:name=\".HighActivity\""
                        + " android:label=\"HighLabel\"/>\n"
                        + "</manifest>";

        String lowPriority =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\""
                        + " package=\"com.example.app\">\n"
                        + "    <activity android:name=\".HighActivity\""
                        + " android:label=\"LowLabel\"/>\n" // CONFLICT
                        + "</manifest>";

        XmlDocument highDocument =
                loadXmlDoc(TestUtils.sourceFile(getClass(), "HighSource"), highPriority);
        XmlDocument lowDocument =
                loadXmlLib(TestUtils.sourceFile(getClass(), "LowSource"), lowPriority);

        MergingReport.Builder mergingReportBuilder =
                new MergingReport.Builder(new StdLogger(StdLogger.Level.VERBOSE));

        highDocument.merge(lowDocument, mergingReportBuilder, () -> {});

        List<Record> allRecords = mergingReportBuilder.build().getLoggingRecords();
        List<Record> errorRecords =
                allRecords.stream()
                        .filter(r -> r.getSeverity() == Severity.ERROR)
                        .collect(Collectors.toList());

        assertEquals("Expected one conflict ERROR to be generated.", 1, errorRecords.size());

        String errorMessage = errorRecords.get(0).getMessage();
        assertTrue(
                "Error message must contain the short name of the high-priority manifest.",
                errorMessage.contains("XmlAttributeTest#HighSource"));
        assertTrue(
                "Error message must include the conflicting value (LowLabel) from the"
                        + " low-priority manifest.",
                errorMessage.contains("value=(LowLabel)"));
    }

    @Test
    public void testAutomaticallyRejectedWarningProvenance()
            throws ParserConfigurationException, SAXException, IOException {
        String highPriority =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\""
                        + " package=\"com.example.app\">\n"
                        + "    <activity android:name=\".ActivityOne\""
                        + " android:label=\"HighLabel\"/>\n"
                        + "</manifest>";

        String lowPriority =
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\""
                        + " package=\"com.example.app\">\n"
                        + "    <activity android:name=\".ActivityOne\""
                        + " android:label=\"LowLabel\"/>\n" // CONFLICT
                        + "</manifest>";

        ManifestModel autoRejectModel = new ManifestModel(/* autoReject= */ true);

        XmlDocument highDocument =
                TestUtils.xmlDocumentFromString(
                        TestUtils.sourceFile(getClass(), "HighSource"),
                        highPriority,
                        autoRejectModel);

        XmlDocument lowDocument =
                TestUtils.xmlLibraryFromString(
                        TestUtils.sourceFile(getClass(), "LowSource"),
                        lowPriority,
                        autoRejectModel);

        MergingReport.Builder mergingReportBuilder =
                new MergingReport.Builder(new StdLogger(StdLogger.Level.VERBOSE));

        Optional<XmlDocument> result =
                highDocument.merge(lowDocument, mergingReportBuilder, () -> {});
        assertTrue(result.isPresent());

        List<Record> allRecords = mergingReportBuilder.build().getLoggingRecords();
        List<Record> warningRecords =
                allRecords.stream()
                        .filter(r -> r.getSeverity() == Severity.WARNING)
                        .collect(Collectors.toList());

        assertEquals(
                "Expected one auto-rejected WARNING to be generated.", 1, warningRecords.size());

        String warningMessage = warningRecords.get(0).getMessage();
        assertTrue(
                "Warning message should point to the higher-priority file's value. Actual: "
                        + warningMessage,
                warningMessage.contains("value=(HighLabel) from XmlAttributeTest#HighSource"));
    }

    @Test
    public void testDeepConflictErrorProvenance()
            throws ParserConfigurationException, SAXException, IOException {
        String activityName = "com.example.common.MainActivity";

        String libA =
                ""
                        + "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\""
                        + " package=\"com.example.libA\">\n"
                        + "    <activity android:name=\""
                        + activityName
                        + "\" android:label=\"HighLabel\"/>\n"
                        + "</manifest>";

        String libB =
                ""
                        + "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                        + "    package=\"com.example.libB\">\n"
                        + "    <activity android:name=\""
                        + activityName
                        + "\" "
                        + "              android:label=\"LowLabel\" "
                        + "              tools:replace=\"android:label\"/>\n"
                        + "</manifest>";

        String app =
                ""
                        + "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\""
                        + " package=\"com.example.app\">\n"
                        + "    <activity android:name=\""
                        + activityName
                        + "\" android:label=\"HighLabel\"/>\n"
                        + "</manifest>";

        XmlDocument xmlLibA = loadXmlLib(TestUtils.sourceFile(getClass(), "LibA"), libA);
        XmlDocument xmlLibB = loadXmlLib(TestUtils.sourceFile(getClass(), "LibB"), libB);
        XmlDocument xmlApp = loadXmlDoc(TestUtils.sourceFile(getClass(), "App"), app);

        MergingReport.Builder mergingReportBuilder =
                new MergingReport.Builder(new StdLogger(StdLogger.Level.VERBOSE));

        Optional<XmlDocument> intermediate = xmlLibB.merge(xmlLibA, mergingReportBuilder, () -> {});
        assertTrue("Step 1 (LibA -> LibB) should succeed", intermediate.isPresent());
        XmlDocument mergedLib = intermediate.get();

        xmlApp.merge(mergedLib, mergingReportBuilder, () -> {});

        List<Record> allRecords = mergingReportBuilder.build().getLoggingRecords();
        List<Record> errorRecords =
                allRecords.stream()
                        .filter(r -> r.getSeverity() == Severity.ERROR)
                        .collect(Collectors.toList());

        assertEquals("Expected exactly one conflict ERROR.", 1, errorRecords.size());

        String errorMessage = errorRecords.get(0).getMessage();

        assertTrue(
                "Error message should blame the intermediate override (LibB), not the original"
                        + " source (LibA). Actual message: "
                        + errorMessage,
                errorMessage.contains("XmlAttributeTest#LibB"));

        assertTrue(
                "Error message must include the conflicting value (LowLabel) from LibB.",
                errorMessage.contains("value=(LowLabel)"));
    }

    @Test
    public void testDeepConflictWarningProvenance()
            throws ParserConfigurationException, SAXException, IOException {
        String activityName = "com.example.common.MainActivity";

        String libA =
                ""
                        + "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\""
                        + " package=\"com.example.libA\">\n"
                        + "    <activity android:name=\""
                        + activityName
                        + "\" android:label=\"HighLabel\"/>\n"
                        + "</manifest>";

        String libB =
                ""
                        + "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                        + "    xmlns:tools=\"http://schemas.android.com/tools\"\n"
                        + "    package=\"com.example.libB\">\n"
                        + "    <activity android:name=\""
                        + activityName
                        + "\" "
                        + "              android:label=\"LowLabel\" "
                        + "              tools:replace=\"android:label\"/>\n"
                        + "</manifest>";

        String app =
                ""
                        + "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\""
                        + " package=\"com.example.app\">\n"
                        + "    <activity android:name=\""
                        + activityName
                        + "\" android:label=\"HighLabel\"/>\n"
                        + "</manifest>";

        ManifestModel autoRejectModel = new ManifestModel(/* autoReject= */ true);

        XmlDocument xmlLibA =
                TestUtils.xmlLibraryFromString(
                        TestUtils.sourceFile(getClass(), "LibA"), libA, autoRejectModel);
        XmlDocument xmlLibB =
                TestUtils.xmlLibraryFromString(
                        TestUtils.sourceFile(getClass(), "LibB"), libB, autoRejectModel);
        XmlDocument xmlApp =
                TestUtils.xmlDocumentFromString(
                        TestUtils.sourceFile(getClass(), "App"), app, autoRejectModel);

        MergingReport.Builder mergingReportBuilder =
                new MergingReport.Builder(new StdLogger(StdLogger.Level.VERBOSE));

        Optional<XmlDocument> intermediate = xmlLibB.merge(xmlLibA, mergingReportBuilder, () -> {});
        assertTrue(intermediate.isPresent());
        XmlDocument mergedLib = intermediate.get();

        Optional<XmlDocument> result = xmlApp.merge(mergedLib, mergingReportBuilder, () -> {});
        assertTrue("Auto-reject merge should succeed", result.isPresent());

        List<Record> allRecords = mergingReportBuilder.build().getLoggingRecords();
        List<Record> warningRecords =
                allRecords.stream()
                        .filter(r -> r.getSeverity() == Severity.WARNING)
                        .collect(Collectors.toList());

        assertEquals(
                "Expected ignored library tools:replace WARNING and one conflict WARNING.",
                2,
                warningRecords.size());
        assertTrue(
                "Expected ignored library tools:replace warning.",
                warningRecords.stream()
                        .anyMatch(r -> r.getMessage().contains("tools: merge directives")));

        List<Record> conflictWarnings =
                warningRecords.stream()
                        .filter(r -> !r.getMessage().contains("tools: merge directives"))
                        .collect(Collectors.toList());
        assertEquals("Expected exactly one conflict WARNING.", 1, conflictWarnings.size());

        String warningMessage = conflictWarnings.get(0).getMessage();

        assertTrue(
                "Warning message should blame the intermediate override (LibB). Actual: "
                        + warningMessage,
                warningMessage.contains("XmlAttributeTest#LibB"));
    }
}
