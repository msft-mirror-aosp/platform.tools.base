/*
 * Copyright (C) 2013 The Android Open Source Project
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

package com.android.ide.common.resources;

import junit.framework.TestCase;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public class LocaleManagerTest extends TestCase {
    public void testIntegrity() {
        // Make sure we get a name for every single region and language
        // and that (with the exception of the aliases) they are all unique

        // Make sure all the languages codes are lowercase, and that all the
        // region codes are upper case, and that nothing is empty
        // Make sure the region names have been capitalized
        List<String> languages = LocaleManager.getLanguageCodes(true);
        List<String> regions = LocaleManager.getRegionCodes(true);

        for (String language : languages) {
            assertFalse(language.isEmpty());
            assertTrue(language.length() == 2 || language.length() == 3);
            assertEquals(language.toLowerCase(Locale.US), language);
            String name = LocaleManager.getLanguageName(language);
            assertNotNull(name);
            assertFalse(name.isEmpty());
            assertTrue(name, name.length() >= 2 && Character.isUpperCase(name.charAt(0)));
        }

        for (String region : regions) {
            assertFalse(region.isEmpty());
            assertTrue(region.length() == 2 || region.length() == 3);
            assertEquals(region.toUpperCase(Locale.US), region);
            String name = LocaleManager.getRegionName(region);
            assertNotNull(name);
            assertFalse(name.isEmpty());
            assertTrue(name, name.length() > 2 && Character.isUpperCase(name.charAt(0)));
        }

        // Verify ISO 15924 script table integrity (sortedness, uniqueness, Title Case, non-empty
        // names)
        List<String> scripts = LocaleManager.getScriptCodes();
        assertFalse(scripts.isEmpty());
        Set<String> scriptSet = new HashSet<>(scripts);
        assertEquals("ISO_15924_CODES must contain unique codes", scripts.size(), scriptSet.size());
        Set<String> selfNamedScripts =
                Set.of(
                        "Ahom", "Cham", "Jamo", "Kawi", "Loma", "Modi", "Moon", "Newa", "Thai",
                        "Toto");
        String prevScript = null;
        for (String script : scripts) {
            assertEquals("Script code must be 4 characters: " + script, 4, script.length());
            assertTrue(
                    "Script code must be Title Case ASCII: " + script,
                    script.matches("[A-Z][a-z]{3}"));
            if (prevScript != null) {
                assertTrue(
                        "ISO_15924_CODES must be sorted strictly ascending: "
                                + prevScript
                                + " vs "
                                + script,
                        prevScript.compareTo(script) < 0);
            }
            prevScript = script;
            assertTrue(script, LocaleManager.isValidScriptCode(script));
            String name = LocaleManager.getScriptName(script);
            assertNotNull("Missing script name for " + script, name);
            assertFalse("Empty script name for " + script, name.isEmpty());
            if (name.equals(script)) {
                assertTrue(
                        "Unexpected untranslated raw script code: " + script,
                        selfNamedScripts.contains(script));
            }
            assertTrue(name, name.length() >= 2 && Character.isUpperCase(name.charAt(0)));
        }

        // Verify LANGUAGE_SCRIPT / LANGUAGE_SCRIPTS index bounds, uniqueness, and tail sortedness
        // (index 0 may be the CLDR likely script, mirroring getRelevantRegions; indices 1..n-1 are
        // sorted)
        for (String language : languages) {
            List<String> relevantScripts = LocaleManager.getRelevantScripts(language);
            Set<String> seen = new HashSet<>();
            for (int i = 0; i < relevantScripts.size(); i++) {
                String script = relevantScripts.get(i);
                assertTrue(
                        "Relevant script not in ISO_15924_CODES: " + script,
                        scriptSet.contains(script));
                assertTrue(
                        "Duplicate relevant script for " + language + ": " + script,
                        seen.add(script));
                assertTrue(LocaleManager.isValidScriptCode(script));
                assertNotNull(LocaleManager.getScriptName(script));
                if (i >= 2) {
                    assertTrue(
                            "Non-primary relevant scripts for "
                                    + language
                                    + " must be sorted: "
                                    + relevantScripts,
                            relevantScripts.get(i - 1).compareTo(script) < 0);
                }
            }
        }
    }

    public void testGetLanguageNames() {
        assertEquals("English", LocaleManager.getLanguageName("en"));
        assertEquals("Norwegian Bokm\u00e5l", LocaleManager.getLanguageName("nb"));
        assertEquals("Norwegian", LocaleManager.getLanguageName("no"));
        assertEquals("French", LocaleManager.getLanguageName("fr"));
        assertEquals("German", LocaleManager.getLanguageName("de"));
        assertEquals("Hindi", LocaleManager.getLanguageName("hi"));

        // Check deprecated codes
        assertEquals("Indonesian", LocaleManager.getLanguageName("id"));
        assertEquals("Indonesian", LocaleManager.getLanguageName("in"));
        assertEquals("Indonesian", LocaleManager.getLanguageName("ind"));
        assertEquals("Hebrew", LocaleManager.getLanguageName("he"));
        assertEquals("Hebrew", LocaleManager.getLanguageName("iw"));
        assertEquals("Hebrew", LocaleManager.getLanguageName("heb"));
        assertEquals("Yiddish", LocaleManager.getLanguageName("yi"));
        assertEquals("Yiddish", LocaleManager.getLanguageName("ji"));
        assertEquals("Yiddish", LocaleManager.getLanguageName("yid"));

        // 3 letter language lookup
        assertEquals("English", LocaleManager.getLanguageName("eng"));
        assertEquals("Norwegian", LocaleManager.getLanguageName("nor"));
        assertEquals("French", LocaleManager.getLanguageName("fra"));
    }

    public void testGetRegionNames() {
        assertEquals("United States", LocaleManager.getRegionName("US"));
        assertEquals("Norway", LocaleManager.getRegionName("NO"));
        assertEquals("France", LocaleManager.getRegionName("FR"));
        assertEquals("India", LocaleManager.getRegionName("IN"));

        // 3 letter region lookup (uppercase ISO 3166-2 and lowercase BCP 47 normalized)
        assertEquals("United States", LocaleManager.getRegionName("USA"));
        assertEquals("United States", LocaleManager.getRegionName("usa"));
        assertEquals("Norway", LocaleManager.getRegionName("NOR"));
        assertEquals("Norway", LocaleManager.getRegionName("nor"));
        assertEquals("France", LocaleManager.getRegionName("FRA"));
        assertEquals("Aruba", LocaleManager.getRegionName("abw"));
    }

    public void testGetLanguageCodes() {
        for (String code : LocaleManager.getLanguageCodes(false)) {
            assertEquals(2, code.length());
        }
        for (String code : LocaleManager.getRegionCodes(false)) {
            assertEquals(2, code.length());
        }

        // Check languages including 3 letters: make sure we find both
        boolean found2 = false;
        boolean found3 = false;
        for (String code : LocaleManager.getLanguageCodes(true)) {
            int length = code.length();
            if (length == 3) {
                found3 = true;
            }
            if (length == 2) {
                found2 = true;
            }
            assertTrue(length == 2 || length == 3);
        }
        assertTrue(found2);
        assertTrue(found3);

        /* Turns out we don't have 3-letter regions imported yet
        found2 = false;
        found3 = false;
        for (String code : LocaleManager.getRegionCodes(true)) {
            int length = code.length();
            if (length == 3) {
                found3 = true;
            }
            if (length == 2) {
                found2 = true;
            }
            assertTrue(length == 2 || length == 3);
            if (found3) {
                System.out.println(code + " : " + LocaleManager.getRegionName(code));
            }
        }
        assertTrue(found2);
        assertTrue(found3);
        */
    }

    @SuppressWarnings("ArraysAsListWithZeroOrOneArgument")
    public void testGetRelevantRegions() {
        assertEquals(Collections.emptyList(), LocaleManager.getRelevantRegions("no"));
        assertEquals(Arrays.asList("NO", "SJ"), LocaleManager.getRelevantRegions("nb"));
        assertEquals(Arrays.asList("DK","GL"), LocaleManager.getRelevantRegions("da"));
        assertTrue(LocaleManager.getRelevantRegions("en").contains("US"));
        assertTrue(LocaleManager.getRelevantRegions("en").contains("GB"));

        // 3 letter lookup
        assertTrue(LocaleManager.getRelevantRegions("eng").contains("US"));
    }

    public void testAlpha23Conversions() {
        assertEquals("nob", LocaleManager.getLanguageAlpha3("nb"));
        assertEquals("nb", LocaleManager.getLanguageAlpha2("nob"));
        assertEquals("NOR", LocaleManager.getRegionAlpha3("NO"));
        assertEquals("NO", LocaleManager.getRegionAlpha2("NOR"));
        assertEquals("NO", LocaleManager.getRegionAlpha2("nor"));
        assertTrue(LocaleManager.isValidRegionCode("ABW"));
        assertTrue(LocaleManager.isValidRegionCode("abw"));

        // Check deprecated codes
        assertEquals("in", LocaleManager.getLanguageAlpha2("ind"));
        assertEquals("ind", LocaleManager.getLanguageAlpha3("in"));
        assertEquals("ind", LocaleManager.getLanguageAlpha3("id"));
        assertEquals("iw", LocaleManager.getLanguageAlpha2("heb"));
        assertEquals("heb", LocaleManager.getLanguageAlpha3("he"));
        assertEquals("heb", LocaleManager.getLanguageAlpha3("iw"));
        assertEquals("ji", LocaleManager.getLanguageAlpha2("yid"));
        assertEquals("yid", LocaleManager.getLanguageAlpha3("yi"));
        assertEquals("yid", LocaleManager.getLanguageAlpha3("ji"));
    }

    public void testScriptNamesAndPseudoScriptExclusions() {
        assertEquals("Simplified Han", LocaleManager.getScriptName("Hans"));
        assertEquals("Traditional Han", LocaleManager.getScriptName("Hant"));
        assertEquals("Latin", LocaleManager.getScriptName("Latn"));
        assertEquals("Cyrillic", LocaleManager.getScriptName("Cyrl"));
        assertEquals("Arabic", LocaleManager.getScriptName("Arab"));
        assertEquals("Gurmukhi", LocaleManager.getScriptName("Guru"));
        assertEquals("Hebrew", LocaleManager.getScriptName("Hebr"));

        // Valid ISO 15924 scripts whose English CLDR display name matches their 4-letter code
        for (String selfNamed : new String[] {"Thai", "Cham", "Kawi", "Loma", "Modi", "Toto"}) {
            assertTrue(
                    "Expected valid script: " + selfNamed,
                    LocaleManager.isValidScriptCode(selfNamed));
            assertEquals(selfNamed, LocaleManager.getScriptName(selfNamed));
        }
        assertTrue(LocaleManager.getRelevantScripts("th").contains("Thai"));

        assertTrue(LocaleManager.isValidScriptCode("Hans"));
        assertTrue(LocaleManager.isValidScriptCode("Hant"));
        assertTrue(LocaleManager.isValidScriptCode("Latn"));

        // Pseudo, special, deprecated, and private-use ISO 15924 scripts must be excluded
        List<String> allScripts = LocaleManager.getScriptCodes();
        for (String excluded :
                new String[] {
                    "Zyyy", "Zinh", "Zzzz", "Zxxx", "Zmth", "Zsym", "Zsye", "Qaai", "Qaaa", "Qabx"
                }) {
            assertFalse(
                    "Excluded script should not be valid: " + excluded,
                    LocaleManager.isValidScriptCode(excluded));
            assertNull(
                    "Excluded script should have null name: " + excluded,
                    LocaleManager.getScriptName(excluded));
            assertFalse(
                    "Excluded script should not appear in getScriptCodes(): " + excluded,
                    allScripts.contains(excluded));
        }
    }

    public void testIso639_3AdditionsAndExclusions() {
        // Cantonese (yue) — CLDR likely region (HK) and likely script (Hant) must appear first
        assertTrue(LocaleManager.isValidLanguageCode("yue"));
        assertEquals("Cantonese", LocaleManager.getLanguageName("yue"));
        assertTrue(LocaleManager.getLanguageCodes(true).contains("yue"));
        assertEquals("HK", LocaleManager.getDefaultLanguageRegion("yue"));
        assertEquals(Arrays.asList("HK", "CN"), LocaleManager.getRelevantRegions("yue"));
        assertEquals(Arrays.asList("Hant", "Hans"), LocaleManager.getRelevantScripts("yue"));

        // Other newly added multi-region ISO 639-3 languages use CLDR likely region first
        assertEquals("IQ", LocaleManager.getDefaultLanguageRegion("ckb"));
        assertEquals(Arrays.asList("IQ", "IR"), LocaleManager.getRelevantRegions("ckb"));
        assertEquals("UG", LocaleManager.getDefaultLanguageRegion("teo"));
        assertEquals(Arrays.asList("UG", "KE"), LocaleManager.getRelevantRegions("teo"));

        // Mandarin Chinese (cmn)
        assertTrue(LocaleManager.isValidLanguageCode("cmn"));
        assertEquals("Mandarin Chinese", LocaleManager.getLanguageName("cmn"));
        assertTrue(LocaleManager.getLanguageCodes(true).contains("cmn"));
        assertTrue(
                LocaleManager.getRelevantRegions("cmn")
                        .containsAll(Arrays.asList("CN", "TW", "SG")));
        assertEquals(Arrays.asList("Hans", "Hant"), LocaleManager.getRelevantScripts("cmn"));

        // Min Nan Chinese (nan)
        assertTrue(LocaleManager.isValidLanguageCode("nan"));
        assertEquals("Min Nan Chinese", LocaleManager.getLanguageName("nan"));
        assertTrue(LocaleManager.getLanguageCodes(true).contains("nan"));
        assertTrue(
                LocaleManager.getRelevantRegions("nan")
                        .containsAll(Arrays.asList("TW", "CN", "SG", "MY")));
        assertEquals(
                Arrays.asList("Hans", "Hant", "Latn"), LocaleManager.getRelevantScripts("nan"));

        // Multi-script 2-letter languages (CLDR likely script first, then alphabetical)
        assertEquals(Arrays.asList("Hans", "Hant"), LocaleManager.getRelevantScripts("zh"));
        assertEquals(Arrays.asList("Cyrl", "Latn"), LocaleManager.getRelevantScripts("sr"));
        assertEquals(Arrays.asList("Latn", "Arab", "Cyrl"), LocaleManager.getRelevantScripts("uz"));
        assertEquals(Arrays.asList("Guru", "Arab"), LocaleManager.getRelevantScripts("pa"));
        assertEquals(Arrays.asList("Latn", "Cyrl"), LocaleManager.getRelevantScripts("az"));

        // Non-linguistic, reserved, and conflicting codes must be excluded
        List<String> allLanguages = LocaleManager.getLanguageCodes(true);
        for (String excluded :
                new String[] {"car", "zxx", "und", "mul", "mis", "root", "qaa", "qtz"}) {
            assertFalse(
                    "Excluded language should not be valid: " + excluded,
                    LocaleManager.isValidLanguageCode(excluded));
            assertFalse(
                    "Excluded language should not appear in getLanguageCodes(true): " + excluded,
                    allLanguages.contains(excluded));
        }
    }

    public void testScriptDefensiveEdgeCasesAndAliasParity() {
        // Legacy and modern 2-letter aliases must return identical relevant scripts
        assertEquals(
                LocaleManager.getRelevantScripts("iw"), LocaleManager.getRelevantScripts("he"));
        assertTrue(LocaleManager.getRelevantScripts("he").contains("Hebr"));
        assertTrue(LocaleManager.getRelevantScripts("iw").contains("Hebr"));

        assertEquals(
                LocaleManager.getRelevantScripts("in"), LocaleManager.getRelevantScripts("id"));
        assertTrue(LocaleManager.getRelevantScripts("id").contains("Latn"));

        assertEquals(
                LocaleManager.getRelevantScripts("ji"), LocaleManager.getRelevantScripts("yi"));
        assertTrue(LocaleManager.getRelevantScripts("yi").contains("Hebr"));

        // 3-letter ISO 639-2/3 codes must resolve consistently
        assertEquals(
                LocaleManager.getRelevantScripts("zh"), LocaleManager.getRelevantScripts("zho"));
        assertEquals(
                LocaleManager.getRelevantScripts("iw"), LocaleManager.getRelevantScripts("heb"));

        // Defensive handling under -ea: malformed/unknown language inputs return emptyList without
        // AssertionError
        for (String badLang :
                new String[] {null, "", "__", "a", "abcd", "ZH", "zzz", "123", "en-US"}) {
            assertEquals(
                    "Expected empty scripts for invalid language: " + badLang,
                    Collections.emptyList(),
                    LocaleManager.getRelevantScripts(badLang));
        }

        // Defensive handling: malformed/wrong-case/null/unknown script inputs return
        // null/false cleanly
        for (String badScript :
                new String[] {
                    null, "", "__", "Han", "Hants", "hant", "HANT", "hAnt", "1234", "Xxxx"
                }) {
            assertFalse(
                    "Expected false for invalid script: " + badScript,
                    LocaleManager.isValidScriptCode(badScript));
            assertNull(
                    "Expected null for invalid script: " + badScript,
                    LocaleManager.getScriptName(badScript));
        }

        // Returned script lists must be consistently unmodifiable (0, 1, and 2+ scripts)
        for (String lang : new String[] {"zzz", "en", "zh"}) {
            List<String> scripts = LocaleManager.getRelevantScripts(lang);
            try {
                scripts.add("Latn");
                fail("Expected UnsupportedOperationException mutating scripts for " + lang);
            } catch (UnsupportedOperationException expected) {
                // Expected
            }
        }
    }

    public void testIsValidRegionSyntax() {
        for (String valid :
                new String[] {"US", "HK", "ZZ", "USA", "usa", "UsA", "zzz", "419", "999"}) {
            assertTrue(
                    "Expected valid region syntax: " + valid,
                    LocaleManager.isValidRegionSyntax(valid));
            // Must never trigger AssertionError in getRegionName under -ea
            LocaleManager.getRegionName(valid);
        }
        for (String invalid :
                new String[] {
                    null,
                    "",
                    "__",
                    "U",
                    "us",
                    "Us",
                    "12",
                    "a9",
                    "9a9",
                    "1a2",
                    "ABCD",
                    "\u00C9\u00C9",
                    "\u0661\u0662\u0663"
                }) {
            assertFalse(
                    "Expected invalid region syntax: " + invalid,
                    LocaleManager.isValidRegionSyntax(invalid));
        }
    }
}
