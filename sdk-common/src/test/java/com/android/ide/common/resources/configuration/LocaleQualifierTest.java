/*
 * Copyright (C) 2015 The Android Open Source Project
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

package com.android.ide.common.resources.configuration;

import static com.android.ide.common.resources.configuration.LocaleQualifier.FAKE_VALUE;
import static com.android.ide.common.resources.configuration.LocaleQualifier.getQualifier;
import static com.android.ide.common.resources.configuration.LocaleQualifier.isNormalizedCase;
import static com.android.ide.common.resources.configuration.LocaleQualifier.normalizeCase;
import static com.android.ide.common.resources.configuration.LocaleQualifier.parseBcp47;

import com.android.ide.common.resources.LocaleManager;
import com.android.resources.NightMode;
import com.android.resources.ResourceFolderType;

import junit.framework.TestCase;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class LocaleQualifierTest extends TestCase {

    private FolderConfiguration config;
    private LocaleQualifier lq;

    @Override
    public void setUp()  throws Exception {
        super.setUp();
        config = new FolderConfiguration();
        lq = new LocaleQualifier();
    }

    @Override
    protected void tearDown() throws Exception {
        super.tearDown();
        config = null;
        lq = null;
    }

    public void testCheckAndSet() {
        assertEquals(true, lq.checkAndSet("b+kok", config)); //$NON-NLS-1$
        assertTrue(config.getLocaleQualifier() != null);
        assertEquals("kok", config.getLocaleQualifier().toString()); //$NON-NLS-1$
    }

    public void testCheckAndSetCaseInsensitive() {
        assertEquals(true, lq.checkAndSet("b+KOK", config)); //$NON-NLS-1$
        assertTrue(config.getLocaleQualifier() != null);
        assertEquals("kok", config.getLocaleQualifier().toString()); //$NON-NLS-1$
    }

    public void testFailures() {
        assertEquals(false, lq.checkAndSet("", config)); //$NON-NLS-1$
        assertEquals(false, lq.checkAndSet("abcd", config)); //$NON-NLS-1$
        assertEquals(false, lq.checkAndSet("en-USofA", config)); //$NON-NLS-1$
    }

    @SuppressWarnings("ConstantConditions")
    public void testGetQualifier() {
        assertNull(getQualifier("v4")); // version qualifier shouldn't match

        assertNull(getQualifier(""));
        assertEquals("en", getQualifier("en").getLanguage());
        assertNull(getQualifier("en").getRegion());
        assertNull(getQualifier("en").getScript());
        assertEquals("en", getQualifier("EN").getLanguage());
        assertEquals("en", getQualifier("EN").getFull());

        assertEquals("en", getQualifier("en-rUS").getLanguage());
        assertEquals("US", getQualifier("en-rUS").getRegion());
        assertNull(getQualifier("en-rUS").getScript());
        assertEquals("en", getQualifier("EN-RUS").getLanguage());
        assertEquals("en", getQualifier("EN-RUS").getLanguage());
        assertEquals("US", getQualifier("EN-RUS").getRegion());
        assertNull(getQualifier("EN-RUS").getScript());
        assertEquals("en-rUS", getQualifier("EN-RUS").getFull());

        assertEquals("eng", getQualifier("eng").getLanguage());
        assertNull(getQualifier("eng").getRegion());
        assertNull(getQualifier("eng").getScript());
        assertEquals("eng", getQualifier("ENG").getLanguage());
        assertEquals("eng", getQualifier("ENG").getFull());

        assertEquals("foo", getQualifier("foo").getLanguage());
        assertNull(getQualifier("car")); // car mode: not recognized as language

        assertEquals("eng", getQualifier("eng-rUS").getLanguage());
        assertEquals("US", getQualifier("eng-rUS").getRegion());
        assertNull(getQualifier("eng-rUS").getScript());
        assertEquals("eng", getQualifier("ENG-RUS").getLanguage());
        assertEquals("eng", getQualifier("ENG-RUS").getLanguage());
        assertEquals("US", getQualifier("ENG-RUS").getRegion());
        assertNull(getQualifier("ENG-RUS").getScript());
        assertEquals("eng-rUS", getQualifier("ENG-RUS").getFull());
        assertNull(getQualifier("eng-rUSA"));

        assertNull(getQualifier("kok-rIND"));
        assertEquals("kok", getQualifier("b+kok").getLanguage());
        assertNull(getQualifier("b+kok").getRegion());
        assertEquals("kok", getQualifier("b+kok+VARIANT").getLanguage());
        assertNull(getQualifier("b+kok+VARIANT").getRegion());
        assertEquals("kok", getQualifier("b+kok+Knda+419+VARIANT").getLanguage());
        assertEquals("419", getQualifier("b+kok+Knda+419+VARIANT").getRegion());
        assertEquals("Knda", getQualifier("b+kok+Knda+419+VARIANT").getScript());
        assertEquals("kok", getQualifier("b+kok+VARIANT").getLanguage());
        assertNull(getQualifier("b+kok+VARIANT").getRegion());
        assertEquals("kok", getQualifier("b+kok+IN").getLanguage());
        assertEquals("IN", getQualifier("b+kok+IN").getRegion());
        assertEquals("kok", getQualifier("b+kok+Knda").getLanguage());
        assertNull(getQualifier("b+kok+Knda").getRegion());
        assertEquals("kok", getQualifier("b+kok+Knda+419").getLanguage());
        assertEquals("419", getQualifier("b+kok+Knda+419").getRegion());
        assertEquals("b+kok+Knda+419", getQualifier("b+KOK+knda+419").getFull());

        assertEquals("es-r419", getQualifier("es-r419").getFull());
    }

    public void testSetRegion() {
        LocaleQualifier qualifier = getQualifier("en");
        assertNotNull(qualifier);
        qualifier.setRegionSegment("rUS");
        assertEquals("en", qualifier.getLanguage());
        assertEquals("US", qualifier.getRegion());
        assertEquals("en-rUS", qualifier.getFull());

        // Case check
        qualifier = getQualifier("EN");
        assertNotNull(qualifier);
        qualifier.setRegionSegment("Rus");
        assertEquals("en", qualifier.getLanguage());
        assertEquals("US", qualifier.getRegion());
        assertEquals("en-rUS", qualifier.getFull());

        // 3 letter language
        qualifier = getQualifier("eng");
        assertNotNull(qualifier);
        qualifier.setRegionSegment("rUS");
        assertEquals("eng", qualifier.getLanguage());
        assertEquals("US", qualifier.getRegion());
        assertEquals("eng-rUS", qualifier.getFull());
    }

    public void testEquals() {
        LocaleQualifier qualifier1 = getQualifier("b+KOK+knda+419");
        LocaleQualifier qualifier2 = getQualifier("b+kok+knda+419");
        assertNotNull(qualifier1);
        assertNotNull(qualifier2);
        assertEquals(qualifier1, qualifier2);
        assertEquals(qualifier2, qualifier1);

        qualifier2 = getQualifier("b+kok+knda");
        assertNotNull(qualifier2);
        assertFalse(qualifier1.equals(qualifier2));
        assertFalse(qualifier2.equals(qualifier1));

        // Equivalent, with different syntax
        qualifier1 = getQualifier("b+en+US");
        qualifier2 = getQualifier("en-rUS");
        assertNotNull(qualifier1);
        assertNotNull(qualifier1);
        assertNotNull(qualifier2);
        assertEquals(qualifier1, qualifier2);
        assertEquals(qualifier2, qualifier1);

        qualifier1 = getQualifier("b+eng+US");
        qualifier2 = getQualifier("eng-rUS");
        assertNotNull(qualifier1);
        assertNotNull(qualifier1);
        assertNotNull(qualifier2);
        assertEquals(qualifier1, qualifier2);
        assertEquals(qualifier2, qualifier1);
    }

    @SuppressWarnings("ConstantConditions")
    public void testParseBcp47() {

        assertNull(parseBcp47("kok-rIN"));
        assertEquals("kok", parseBcp47("b+kok").getLanguage());
        assertNull(parseBcp47("b+kok").getRegion());

        assertEquals("kok", parseBcp47("b+kok+VARIANT").getLanguage());
        assertNull(parseBcp47("b+kok+VARIANT").getRegion());

        assertEquals("kok", parseBcp47("b+kok+Knda+419+VARIANT").getLanguage());
        assertEquals("419", parseBcp47("b+kok+Knda+419+VARIANT").getRegion());
        assertEquals("Knda", parseBcp47("b+kok+Knda+419+VARIANT").getScript());

        assertEquals("kok", parseBcp47("b+kok+VARIANT").getLanguage());
        assertNull(parseBcp47("b+kok+VARIANT").getRegion());

        assertEquals("kok", parseBcp47("b+kok+IN").getLanguage());
        assertEquals("IN", parseBcp47("b+kok+IN").getRegion());

        assertEquals("kok", parseBcp47("b+kok+Knda").getLanguage());
        assertEquals("Knda", parseBcp47("b+kok+Knda").getScript());
        assertNull(parseBcp47("b+kok+Knda").getRegion());

        assertEquals("kok", parseBcp47("b+kok+Knda+419").getLanguage());
        assertEquals("419", parseBcp47("b+kok+Knda+419").getRegion());
        assertEquals("Knda", parseBcp47("b+kok+Knda+419").getScript());
    }

    @SuppressWarnings("ConstantConditions")
    public void testGetLanguageAndGetRegion() {
        assertEquals(true, lq.checkAndSet("b+kok", config)); //$NON-NLS-1$
        assertEquals("kok", config.getLocaleQualifier().getValue());
        assertEquals("kok", config.getLocaleQualifier().getLanguage());
        assertEquals("kok", config.getLocaleQualifier().getLanguage());
        assertNull("kok", config.getLocaleQualifier().getRegion());

        assertEquals(true, lq.checkAndSet("b+kok+VARIANT", config)); //$NON-NLS-1$
        assertEquals("b+kok+variant", config.getLocaleQualifier().getValue());
        assertEquals("kok", config.getLocaleQualifier().getLanguage());
        assertNull("kok", config.getLocaleQualifier().getRegion());

        assertEquals(true, lq.checkAndSet("b+kok+Knda+419+VARIANT", config)); //$NON-NLS-1$
        assertEquals("b+kok+Knda+419+variant", config.getLocaleQualifier().getValue());
        assertEquals("kok", config.getLocaleQualifier().getLanguage());
        assertEquals("419", config.getLocaleQualifier().getRegion());

        assertEquals(true, lq.checkAndSet("b+kok+IN", config)); //$NON-NLS-1$
        assertEquals("kok-rIN", config.getLocaleQualifier().getValue());
        assertEquals("kok", config.getLocaleQualifier().getLanguage());
        assertEquals("IN", config.getLocaleQualifier().getRegion());

        assertEquals(true, lq.checkAndSet("b+kok+Knda", config)); //$NON-NLS-1$
        assertEquals("b+kok+Knda", config.getLocaleQualifier().getValue());
        assertEquals("kok", config.getLocaleQualifier().getLanguage());
        assertNull(config.getLocaleQualifier().getRegion());

        assertEquals(true, lq.checkAndSet("b+kok+Knda+419", config)); //$NON-NLS-1$
        assertEquals("b+kok+Knda+419", config.getLocaleQualifier().getValue());
        assertEquals("kok", config.getLocaleQualifier().getLanguage());
        assertEquals("419", config.getLocaleQualifier().getRegion());
    }

    public void testIsNormalCase() {
        // Language
        assertFalse(isNormalizedCase("LL"));
        assertFalse(isNormalizedCase("Ll"));
        assertFalse(isNormalizedCase("lL"));
        assertFalse(isNormalizedCase("LLL"));
        assertTrue(isNormalizedCase("ll"));
        assertTrue(isNormalizedCase("lll"));

        // Language + Region
        assertFalse(isNormalizedCase("LL-rRR"));
        assertFalse(isNormalizedCase("ll-rrr"));
        assertFalse(isNormalizedCase("LL-rrr"));
        assertFalse(isNormalizedCase("ll-RRR"));
        assertFalse(isNormalizedCase("lL-frR"));
        assertFalse(isNormalizedCase("Ll-fRr"));
        assertFalse(isNormalizedCase("llL-frr"));
        assertTrue(isNormalizedCase("ll-rRR"));
        assertTrue(isNormalizedCase("lll-rRR"));

        // BCP 47
        assertFalse(isNormalizedCase("b+en+CA+x+ca".toLowerCase(Locale.US)));
        assertTrue(isNormalizedCase("b+en+CA+x+ca"));
        assertFalse(isNormalizedCase("b+sgn+BE+FR".toLowerCase(Locale.US)));
        assertTrue(isNormalizedCase("b+sgn+BE+FR"));
        assertFalse(isNormalizedCase("b+az+Latn+x+latn".toLowerCase(Locale.US)));
        assertTrue(isNormalizedCase("b+az+Latn+x+latn"));
        assertFalse(isNormalizedCase("b+MN+cYRL+mn".toLowerCase(Locale.US)));
        assertTrue(isNormalizedCase("b+mn+Cyrl+MN"));
        assertFalse(isNormalizedCase("b+zh+CN+a+myext+x+private".toLowerCase(Locale.US)));
        assertTrue(isNormalizedCase("b+zh+CN+a+myext+x+private"));
    }

    public void testNormalizeCase() {
        assertEquals("bb", normalizeCase("BB"));
        assertEquals("ll-rRR", normalizeCase("LL-Rrr"));
        assertEquals("lll-rRR", normalizeCase("LLL-Rrr"));

        assertEquals("b+en+CA+x+ca", normalizeCase("b+en+CA+x+ca".toLowerCase(Locale.US)));
        assertEquals("b+sgn+BE+FR", normalizeCase("b+sgn+BE+FR".toLowerCase(Locale.US)));
        assertEquals("b+az+Latn+x+latn", normalizeCase("b+az+Latn+x+latn".toLowerCase(Locale.US)));
        assertEquals("b+mn+Cyrl+MN", normalizeCase("b+MN+cYRL+mn".toLowerCase(Locale.US)));
        assertEquals("b+zh+CN+a+myext+x+private", normalizeCase(
                "b+zh+CN+a+myext+x+private".toLowerCase(Locale.US)));
    }

    @SuppressWarnings("ConstantConditions")
    public void testIsMatchFor() {
        assertTrue(getQualifier("en").isMatchFor(getQualifier("en")));
        assertFalse(getQualifier("en").isMatchFor(getQualifier("fr")));
        assertFalse(getQualifier("fr").isMatchFor(getQualifier("en")));

        assertTrue(getQualifier("en-rUS").isMatchFor(getQualifier("en-rUS")));
        assertFalse(getQualifier("en-rUS").isMatchFor(getQualifier("en-rGB")));
        assertFalse(getQualifier("en-rGB").isMatchFor(getQualifier("en-rUS")));
        assertFalse(getQualifier("fr-rGB").isMatchFor(getQualifier("en-rGB")));

        assertTrue(getQualifier("en-rUS").isMatchFor(getQualifier("en-rUS")));
        assertTrue(getQualifier("en-rUS").isMatchFor(getQualifier("en")));
        assertTrue(getQualifier("b+en+US").isMatchFor(getQualifier("b+en+US")));
        assertTrue(getQualifier("b+en+US").isMatchFor(getQualifier("b+en")));
        assertTrue(getQualifier("b+en+US").isMatchFor(getQualifier("en")));

        assertTrue(getQualifier("b+en+US").isMatchFor(getQualifier("b+en+US")));
        assertTrue(getQualifier("b+en+Knda+US").isMatchFor(getQualifier("b+en+Knda+US")));
        assertTrue(getQualifier("b+en+Knda+US").isMatchFor(getQualifier("b+en")));

        // Pseudolocale checks:
        assertTrue(getQualifier("en-rXA").isPseudoLocale());
        assertTrue(getQualifier("b+en+XA").isPseudoLocale());
        assertTrue(getQualifier("ar-rXB").isPseudoLocale());
        assertTrue(getQualifier("b+ar+XB").isPseudoLocale());
        assertFalse(getQualifier("en").isPseudoLocale());
        assertFalse(getQualifier("en-rUS").isPseudoLocale());
        assertFalse(getQualifier("ar").isPseudoLocale());

        // Pseudolocale resources match only when requested
        assertTrue(getQualifier("en-rXA").isMatchFor(getQualifier("en-rXA")));
        assertFalse(getQualifier("en-rXA").isMatchFor(getQualifier("en")));
        assertFalse(getQualifier("en-rXA").isMatchFor(getQualifier("en-rUS")));
        assertTrue(getQualifier("ar-rXB").isMatchFor(getQualifier("ar-rXB")));
        assertFalse(getQualifier("ar-rXB").isMatchFor(getQualifier("ar")));

        // Non-pseudolocale resources can serve as fallback for pseudolocale requests
        assertTrue(getQualifier("en").isMatchFor(getQualifier("en-rXA")));

        // Apparently isMatchFor is a bit more general than you would think; it
        // can't restrict as shown in these two conditions because then other
        // configuration matching code will fail
        //assertFalse(getQualifier("en").isMatchFor(getQualifier("en-rUS")));
        //assertFalse(getQualifier("b+en").isMatchFor(getQualifier("b+en+Knda+US")));
    }

    public void testIsBetterMatchThan() {
        ResourceQualifier reference = getQualifier("fr-rCA");
        ResourceQualifier exactMatch = getQualifier("fr-rCA");
        ResourceQualifier partialMatch = getQualifier("fr");

        assertTrue(exactMatch.isBetterMatchThan(partialMatch, reference));
        assertFalse(partialMatch.isBetterMatchThan(exactMatch, reference));

        ResourceQualifier refScript = getQualifier("b+en+Knda+US");
        ResourceQualifier exactScriptMatch = getQualifier("b+en+Knda");
        ResourceQualifier exactRegionMatch = getQualifier("b+en+US");

        // Script match is considered better than region match (score 2 vs 1)
        assertTrue(exactScriptMatch.isBetterMatchThan(exactRegionMatch, refScript));
        assertFalse(exactRegionMatch.isBetterMatchThan(exactScriptMatch, refScript));

        ResourceQualifier referenceNoRegion = getQualifier("fr");
        ResourceQualifier exactMatchNoRegion = getQualifier("fr");
        ResourceQualifier extraRegion = getQualifier("fr-rCA");

        // Exact match with no region should be preferred over a match with an extra region
        assertTrue(exactMatchNoRegion.isBetterMatchThan(extraRegion, referenceNoRegion));
        assertFalse(extraRegion.isBetterMatchThan(exactMatchNoRegion, referenceNoRegion));
    }

    @SuppressWarnings("ConstantConditions")
    public void testGetTag() {
        assertEquals("en-CA", getQualifier("b+en+CA".toLowerCase(Locale.US)).getTag());
        assertEquals("eng-CA", getQualifier("b+eng+CA".toLowerCase(Locale.US)).getTag());
        assertEquals("en-CA-x-ca", getQualifier("b+en+CA+x+ca".toLowerCase(Locale.US)).getTag());
        assertEquals("en", getQualifier("EN").getTag());
        assertEquals("en-US", getQualifier("EN-rUS").getTag());
    }

    public void testHasLanguage() {
        //noinspection ConstantConditions
        assertTrue(LocaleQualifier.getQualifier("b+en+CA+x+ca").hasLanguage());
        assertTrue(new LocaleQualifier("en").hasLanguage());
        assertFalse(new LocaleQualifier(FAKE_VALUE).hasLanguage());
    }

    public void testHasRegion() {
        //noinspection ConstantConditions
        assertTrue(LocaleQualifier.getQualifier("b+en+CA+x+ca").hasRegion());
        //noinspection ConstantConditions
        assertFalse(LocaleQualifier.getQualifier("b+en").hasRegion());
        assertFalse(new LocaleQualifier(FAKE_VALUE).hasRegion());
        assertFalse(new LocaleQualifier("", FAKE_VALUE, FAKE_VALUE, null).hasRegion());
    }

    public void testDefaultMatch() {
        assertFalse(lq.isMatchFor(getQualifier("ko")));
        assertFalse(getQualifier("fr").isMatchFor(lq));
        assertTrue(lq.isMatchFor(new LocaleQualifier()));
    }

    public void testHasScript() {
        LocaleQualifier scripted = getQualifier("b+zh+Hant+HK");
        assertNotNull(scripted);
        assertTrue(scripted.hasScript());

        LocaleQualifier unscripted = getQualifier("zh-rHK");
        assertNotNull(unscripted);
        assertFalse(unscripted.hasScript());

        assertFalse(new LocaleQualifier(FAKE_VALUE).hasScript());
        assertFalse(new LocaleQualifier("", "zh", null, FAKE_VALUE).hasScript());
        assertFalse(new LocaleQualifier(null, "zh", null, FAKE_VALUE).hasScript());
        assertFalse(new LocaleQualifier("", "zh", null, "").hasScript());
        assertFalse(new LocaleQualifier("", "zh", "", null).hasRegion());
        assertFalse(new LocaleQualifier("", "", null, null).hasLanguage());
    }

    public void testFourArgConstructorBcp47OrderingAndCanonicalization() {
        assertFourArgRoundTrip("zh", "HK", "Hant", "b+zh+Hant+HK", "zh", "HK", "Hant");
        assertFourArgRoundTrip("zh", "SG", "Hans", "b+zh+Hans+SG", "zh", "SG", "Hans");
        assertFourArgRoundTrip("zh", null, "Hant", "b+zh+Hant", "zh", null, "Hant");
        assertFourArgRoundTrip("zh", null, "Hans", "b+zh+Hans", "zh", null, "Hans");
        assertFourArgRoundTrip("yue", "HK", "Hant", "b+yue+Hant+HK", "yue", "HK", "Hant");
        assertFourArgRoundTrip("es", "419", null, "b+es+419", "es", "419", null);
        assertFourArgRoundTrip("zh", "HK", null, "zh-rHK", "zh", "HK", null);
        assertFourArgRoundTrip("yue", "HK", null, "yue-rHK", "yue", "HK", null);
        assertFourArgRoundTrip("cmn", "CN", null, "cmn-rCN", "cmn", "CN", null);
        assertFourArgRoundTrip("nan", "TW", null, "nan-rTW", "nan", "TW", null);
    }

    public void testFourArgConstructorNonCanonicalCasingAndFakeValues() {
        // Non-canonical casing must normalize both mFull and component getters
        assertFourArgRoundTrip("ZH", "hk", "hant", "b+zh+Hant+HK", "zh", "HK", "Hant");
        assertFourArgRoundTrip("YUE", "hk", "HANT", "b+yue+Hant+HK", "yue", "HK", "Hant");
        assertFourArgRoundTrip("ZH", "sg", "hAnS", "b+zh+Hans+SG", "zh", "SG", "Hans");
        assertFourArgRoundTrip("ZH", "hk", null, "zh-rHK", "zh", "HK", null);

        // FAKE_VALUE ("__") in script or region must be treated as absent (never b+zh+__ or zh-r__)
        LocaleQualifier fakeScript = new LocaleQualifier(null, "zh", null, FAKE_VALUE);
        assertEquals("zh", fakeScript.getFolderSegment());
        assertEquals("zh", fakeScript.getLanguage());
        assertNull(fakeScript.getRegion());
        assertNull(fakeScript.getScript());
        assertFalse(fakeScript.hasScript());
        assertFalse(fakeScript.hasRegion());
        assertEquals(fakeScript, getQualifier(fakeScript.getFolderSegment()));

        LocaleQualifier fakeRegion = new LocaleQualifier(null, "zh", FAKE_VALUE, null);
        assertEquals("zh", fakeRegion.getFolderSegment());
        assertNull(fakeRegion.getRegion());
        assertFalse(fakeRegion.hasRegion());
        assertEquals(fakeRegion, getQualifier(fakeRegion.getFolderSegment()));

        LocaleQualifier fakeRegionWithScript = new LocaleQualifier(null, "zh", FAKE_VALUE, "Hant");
        assertEquals("b+zh+Hant", fakeRegionWithScript.getFolderSegment());
        assertNull(fakeRegionWithScript.getRegion());
        assertEquals("Hant", fakeRegionWithScript.getScript());
        assertTrue(fakeRegionWithScript.hasScript());
        assertFalse(fakeRegionWithScript.hasRegion());
        assertEquals(fakeRegionWithScript, getQualifier(fakeRegionWithScript.getFolderSegment()));

        // 3-character alphabetic regions align with BCP 47 normalizeCase() (lowercase) while
        // remaining compatible with LocaleManager.getRegionName()
        assertFourArgRoundTrip("nl", "ABW", null, "b+nl+abw", "nl", "abw", null);
        assertFourArgRoundTrip("nl", "abw", null, "b+nl+abw", "nl", "abw", null);
        assertFourArgRoundTrip("en", "USA", "Latn", "b+en+Latn+usa", "en", "usa", "Latn");
        LocaleQualifier threeLetterRegion = new LocaleQualifier(null, "nl", "ABW", null);
        LocaleQualifier parsedThreeLetter = getQualifier(threeLetterRegion.getFolderSegment());
        assertNotNull(parsedThreeLetter);
        assertEquals("Aruba", LocaleManager.getRegionName(threeLetterRegion.getRegion()));
        assertEquals("Aruba", LocaleManager.getRegionName(parsedThreeLetter.getRegion()));
        assertTrue(threeLetterRegion.isMatchFor(parsedThreeLetter));
        assertTrue(parsedThreeLetter.isMatchFor(threeLetterRegion));

        // FAKE_VALUE or empty string in language slot (including non-interned strings or with
        // non-null script/region) must always yield a fake, invalid qualifier with null
        // region/script.
        for (LocaleQualifier fakeLang :
                new LocaleQualifier[] {
                    new LocaleQualifier(null, new String(FAKE_VALUE), FAKE_VALUE, FAKE_VALUE),
                    new LocaleQualifier(null, FAKE_VALUE, null, "Hant"),
                    new LocaleQualifier(null, FAKE_VALUE, "HK", null),
                    new LocaleQualifier(null, FAKE_VALUE, "HK", "Hant"),
                    new LocaleQualifier(null, "", null, null),
                    new LocaleQualifier(null, "", "US", null),
                    new LocaleQualifier(null, "", null, "Hant"),
                    new LocaleQualifier(null, "", "HK", "Hant"),
                }) {
            assertTrue(fakeLang.hasFakeValue());
            assertFalse(fakeLang.isValid());
            assertFalse(fakeLang.hasLanguage());
            assertFalse(fakeLang.hasRegion());
            assertFalse(fakeLang.hasScript());
            assertNull(fakeLang.getRegion());
            assertNull(fakeLang.getScript());
            assertEquals(FAKE_VALUE, fakeLang.getFolderSegment());
        }
    }

    public void testFolderConfigurationWithScriptedBcp47AndMultiQualifiers() {
        FolderConfiguration multi =
                FolderConfiguration.getConfigForFolder("values-b+zh+Hant+HK-night-v24");
        assertNotNull(multi);
        LocaleQualifier locale = multi.getLocaleQualifier();
        assertNotNull(locale);
        assertEquals("b+zh+Hant+HK", locale.getFolderSegment());
        assertEquals("zh", locale.getLanguage());
        assertEquals("Hant", locale.getScript());
        assertEquals("HK", locale.getRegion());
        assertEquals(NightMode.NIGHT, multi.getNightModeQualifier().getValue());
        assertEquals(24, multi.getVersionQualifier().getVersion());
        assertEquals(
                "values-b+zh+Hant+HK-night-v24", multi.getFolderName(ResourceFolderType.VALUES));

        // since() == 1 ensures FolderConfiguration.normalize() does not auto-append -v21
        FolderConfiguration scripted =
                FolderConfiguration.getConfigForFolder("values-b+zh+Hant+HK");
        assertNotNull(scripted);
        assertEquals(1, scripted.getLocaleQualifier().since());
        scripted.normalizeByAddingImpliedVersionQualifier();
        assertEquals("values-b+zh+Hant+HK", scripted.getFolderName(ResourceFolderType.VALUES));

        // 3-letter ISO 639-3 folders round-trip cleanly through FolderConfiguration
        for (String folder :
                new String[] {
                    "values-b+zh+Hant",
                    "values-b+zh+Hans",
                    "values-b+zh+Hans+SG",
                    "values-b+yue+Hant+HK",
                    "values-yue-rHK",
                    "values-cmn-rCN",
                    "values-nan-rTW",
                }) {
            FolderConfiguration fc = FolderConfiguration.getConfigForFolder(folder);
            assertNotNull("Expected valid FolderConfiguration for " + folder, fc);
            assertEquals(folder, fc.getFolderName(ResourceFolderType.VALUES));
        }
    }

    public void testExhaustiveLocaleManagerRoundTrip() {
        int combinationsTested = 0;
        for (String language : LocaleManager.getLanguageCodes(true)) {
            List<String> scripts = new ArrayList<>();
            scripts.add(null);
            scripts.addAll(LocaleManager.getRelevantScripts(language));

            List<String> regions = new ArrayList<>();
            regions.add(null);
            regions.addAll(LocaleManager.getRelevantRegions(language));

            for (String script : scripts) {
                for (String region : regions) {
                    LocaleQualifier qualifier = new LocaleQualifier(null, language, region, script);
                    String segment = qualifier.getFolderSegment();
                    assertTrue("Not normalized case: " + segment, isNormalizedCase(segment));

                    LocaleQualifier parsed = getQualifier(segment);
                    assertNotNull("getQualifier returned null for " + segment, parsed);
                    assertEquals("Round-trip equality failed for " + segment, qualifier, parsed);
                    assertEquals(
                            "Round-trip hashCode failed for " + segment,
                            qualifier.hashCode(),
                            parsed.hashCode());
                    assertEquals(segment, qualifier.getLanguage(), parsed.getLanguage());
                    assertEquals(segment, qualifier.getScript(), parsed.getScript());
                    assertEquals(segment, qualifier.getRegion(), parsed.getRegion());
                    assertEquals(segment, qualifier.hasLanguage(), parsed.hasLanguage());
                    assertEquals(segment, qualifier.hasScript(), parsed.hasScript());
                    assertEquals(segment, qualifier.hasRegion(), parsed.hasRegion());
                    combinationsTested++;
                }
            }
        }
        assertTrue(
                "Expected > 1000 round-trip combinations, tested " + combinationsTested,
                combinationsTested > 1000);
    }

    private static void assertFourArgRoundTrip(
            String inputLanguage,
            String inputRegion,
            String inputScript,
            String expectedSegment,
            String expectedLanguage,
            String expectedRegion,
            String expectedScript) {
        LocaleQualifier qualifier =
                new LocaleQualifier(null, inputLanguage, inputRegion, inputScript);
        assertEquals(expectedSegment, qualifier.getFolderSegment());
        assertEquals(expectedSegment, qualifier.getValue());
        assertEquals(expectedLanguage, qualifier.getLanguage());
        assertEquals(expectedRegion, qualifier.getRegion());
        assertEquals(expectedScript, qualifier.getScript());
        assertEquals(expectedScript != null, qualifier.hasScript());
        assertEquals(expectedRegion != null, qualifier.hasRegion());
        assertTrue(
                "Expected normalized case for " + expectedSegment,
                isNormalizedCase(expectedSegment));

        LocaleQualifier parsed = getQualifier(qualifier.getFolderSegment());
        assertNotNull("Expected getQualifier to parse " + expectedSegment, parsed);
        assertEquals(qualifier, parsed);
        assertEquals(qualifier.hashCode(), parsed.hashCode());
        assertEquals(qualifier.getLanguage(), parsed.getLanguage());
        assertEquals(qualifier.getRegion(), parsed.getRegion());
        assertEquals(qualifier.getScript(), parsed.getScript());
    }
}
