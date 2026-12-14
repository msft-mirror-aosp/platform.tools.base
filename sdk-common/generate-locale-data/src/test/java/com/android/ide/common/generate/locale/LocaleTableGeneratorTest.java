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
package com.android.ide.common.generate.locale;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.android.ide.common.generate.locale.LocaleTableGenerator.CliOptions;
import com.android.ide.common.generate.locale.LocaleTableGenerator.ExistingLocaleManagerReader;

import com.google.common.collect.ArrayListMultimap;
import com.google.common.collect.Multimap;

import org.junit.Test;

import java.io.File;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class LocaleTableGeneratorTest {
    @Test
    public void parseStringArrayHandlesWrappedConcatenationsCommentsAndEscapes() {
        String source =
                "class LocaleManager {\n"
                        + "    private static final String[] ISO_639_2_NAMES = new String[] {\n"
                        + "        \"Church Slavic; Old Slavonic; Old\"\n"
                        + "                + \" Church Slavonic\", // Code \"chu\" with }; inside"
                        + " comment\n"
                        + "        /* block comment with \"ignored\", }; */\n"
                        + "        \"Norwegian Bokm\\u00e5l\",\n"
                        + "        \"Literal with \\\"quotes\\\" and }; braces\"\n"
                        + "    };\n"
                        + "}\n";

        List<String> parsed =
                ExistingLocaleManagerReader.parseStringArray(source, "ISO_639_2_NAMES");
        assertEquals(
                Arrays.asList(
                        "Church Slavic; Old Slavonic; Old Church Slavonic",
                        "Norwegian Bokm\u00e5l",
                        "Literal with \"quotes\" and }; braces"),
                parsed);
    }

    @Test
    public void parseIntArrayAndWrappedPerLanguageRegionArrays() {
        String source =
                "class LocaleManager {\n"
                        + "    private static final int[] LANGUAGE_REGION = new int[] {\n"
                        + "        -1, /* 999 */ 0, // 42\n"
                        + "        1\n"
                        + "    };\n"
                        + "    private static final int[] REGIONS_YUE =\n"
                        + "            new int[] {\n"
                        + "                0, // CHN\n"
                        + "                1\n"
                        + "            };\n"
                        + "}\n";

        assertEquals(
                Arrays.asList(-1, 0, 1),
                ExistingLocaleManagerReader.parseIntArray(source, "LANGUAGE_REGION"));

        Map<String, List<String>> regions =
                ExistingLocaleManagerReader.parsePerLanguageRegionArrays(
                        source, Arrays.asList("CHN", "HKG"));
        assertEquals(Arrays.asList("CHN", "HKG"), regions.get("yue"));
    }

    @Test
    public void parseArgsValidatesFlagsAndMissingValues() {
        CliOptions defaults = LocaleTableGenerator.parseArgs(new String[0], "");
        assertNull(defaults.repoRoot);
        assertFalse(defaults.seedExisting);

        CliOptions valid =
                LocaleTableGenerator.parseArgs(
                        new String[] {"--repo-root", "/tmp/studio", "--seed-existing"}, "");
        assertEquals(new File("/tmp/studio"), valid.repoRoot);
        assertTrue(valid.seedExisting);

        for (String[] invalid :
                new String[][] {
                    {"--repo-root"},
                    {"--repo-root", "--seed-existing"},
                    {"--reporoot", "/tmp/studio"},
                    {"--unknown"},
                }) {
            assertThrows(
                    "Expected IllegalArgumentException for " + Arrays.toString(invalid),
                    IllegalArgumentException.class,
                    () -> LocaleTableGenerator.parseArgs(invalid, ""));
        }
    }

    @Test
    public void resolveScriptDisplayNameAcceptsSelfNamedAndRejectsUnknownOrExcluded() {
        assertEquals("Traditional Han", LocaleTableGenerator.resolveScriptDisplayName("Hant"));
        assertEquals("Simplified Han", LocaleTableGenerator.resolveScriptDisplayName("Hans"));
        for (String selfNamed : new String[] {"Thai", "Cham", "Kawi", "Loma", "Modi", "Toto"}) {
            assertEquals(selfNamed, LocaleTableGenerator.resolveScriptDisplayName(selfNamed));
        }
        for (String rejected : new String[] {null, "", "Xxxx", "Zzzz", "Zyyy", "Qaaa", "Qabx"}) {
            assertNull(
                    "Expected null for rejected script: " + rejected,
                    LocaleTableGenerator.resolveScriptDisplayName(rejected));
        }
    }

    @Test
    public void importIcuLocaleEntryEnforcesTwoToThreeMappingInvariants() {
        Map<String, String> languageName = new HashMap<>();
        Map<String, String> language2to3 = new HashMap<>();
        Map<String, String> regionName = new HashMap<>();
        Map<String, String> region2to3 = new HashMap<>();
        Multimap<String, String> associatedRegions = ArrayListMultimap.create();

        // Full regeneration: rejected displayLanguage must not leave dangling language2to3 entry
        LocaleTableGenerator.importIcuLocaleEntry(
                "xx",
                "xxx",
                "xx",
                "US",
                "USA",
                "United States",
                Collections.emptySet(),
                languageName,
                language2to3,
                regionName,
                region2to3,
                associatedRegions);
        assertTrue(languageName.isEmpty());
        assertTrue(language2to3.isEmpty());

        // Full regeneration: empty displayCountry must not leave dangling region2to3 entry
        LocaleTableGenerator.importIcuLocaleEntry(
                "en",
                "eng",
                "English",
                "ZZ",
                "ZZZ",
                "",
                Collections.emptySet(),
                languageName,
                language2to3,
                regionName,
                region2to3,
                associatedRegions);
        assertEquals("English", languageName.get("eng"));
        assertEquals("eng", language2to3.get("en"));
        assertTrue(regionName.isEmpty());
        assertTrue(region2to3.isEmpty());
        assertTrue(associatedRegions.isEmpty());

        // Full regeneration: valid language and region populate both maps and associations
        LocaleTableGenerator.importIcuLocaleEntry(
                "zh",
                "zho",
                "Chinese",
                "HK",
                "HKG",
                "Hong Kong",
                Collections.emptySet(),
                languageName,
                language2to3,
                regionName,
                region2to3,
                associatedRegions);
        assertEquals("Chinese", languageName.get("zho"));
        assertEquals("zho", language2to3.get("zh"));
        assertEquals("Hong Kong", regionName.get("HKG"));
        assertEquals("HKG", region2to3.get("HK"));
        assertTrue(associatedRegions.containsEntry("zho", "HKG"));

        // preserveBaseline mode: keeps baseline language2to3/region maps untouched while layering
        // new 3-letter ISO 639-3 languages and their region associations
        Set<String> preserved = Set.of("zho");
        LocaleTableGenerator.importIcuLocaleEntry(
                "zh",
                "zho",
                "Chinese Overwritten",
                "TW",
                "TWN",
                "Taiwan",
                preserved,
                languageName,
                language2to3,
                regionName,
                region2to3,
                associatedRegions);
        assertEquals("Chinese", languageName.get("zho"));
        assertFalse(regionName.containsKey("TWN"));
        assertFalse(region2to3.containsKey("TW"));
        assertFalse(associatedRegions.containsEntry("zho", "TWN"));

        LocaleTableGenerator.importIcuLocaleEntry(
                "yue",
                "yue",
                "Cantonese",
                "HK",
                "HKG",
                "Hong Kong",
                preserved,
                languageName,
                language2to3,
                regionName,
                region2to3,
                associatedRegions);
        assertEquals("Cantonese", languageName.get("yue"));
        assertFalse(language2to3.containsKey("yue"));
        assertTrue(associatedRegions.containsEntry("yue", "HKG"));
    }

    @Test
    public void orderScriptsPlacesLikelyScriptFirstAndSortsRemaining() {
        Map<String, String> lang3to2 =
                Map.of(
                        "aze", "az",
                        "bos", "bs",
                        "pan", "pa",
                        "srp", "sr",
                        "uzb", "uz",
                        "zho", "zh");

        assertEquals(
                Arrays.asList("Hant", "Hans"),
                LocaleTableGenerator.orderScripts("yue", lang3to2, Arrays.asList("Hans", "Hant")));
        assertEquals(
                Arrays.asList("Guru", "Arab"),
                LocaleTableGenerator.orderScripts("pan", lang3to2, Arrays.asList("Arab", "Guru")));
        assertEquals(
                Arrays.asList("Latn", "Arab", "Cyrl"),
                LocaleTableGenerator.orderScripts(
                        "uzb", lang3to2, Arrays.asList("Arab", "Cyrl", "Latn")));
        assertEquals(
                Arrays.asList("Latn", "Cyrl"),
                LocaleTableGenerator.orderScripts("aze", lang3to2, Arrays.asList("Cyrl", "Latn")));
        assertEquals(
                Arrays.asList("Hans", "Hant"),
                LocaleTableGenerator.orderScripts("zho", lang3to2, Arrays.asList("Hant", "Hans")));
        assertEquals(
                Arrays.asList("Cyrl", "Latn"),
                LocaleTableGenerator.orderScripts("srp", lang3to2, Arrays.asList("Latn", "Cyrl")));
        assertEquals(
                Arrays.asList("Hans", "Hant", "Latn"),
                LocaleTableGenerator.orderScripts(
                        "nan", lang3to2, Arrays.asList("Latn", "Hant", "Hans")));
        // When likely script is absent from candidates, fall back to alphabetical order
        assertEquals(
                Arrays.asList("Arab", "Cyrl"),
                LocaleTableGenerator.orderScripts("uzb", lang3to2, Arrays.asList("Cyrl", "Arab")));
    }

    private static String minimalLocaleManagerSource(
            String lang3Codes,
            String lang3Names,
            String lang2Codes,
            String lang2To3,
            String lang3To2,
            String reg3Codes,
            String reg3Names,
            String reg2Codes,
            String reg2To3,
            String reg3To2,
            String langRegion,
            String extraMembers) {
        return "class LocaleManager {\n"
                + "  private static final String[] ISO_639_2_CODES = new String[] "
                + lang3Codes
                + ";\n"
                + "  private static final String[] ISO_639_2_NAMES = new String[] "
                + lang3Names
                + ";\n"
                + "  private static final String[] ISO_639_1_CODES = new String[] "
                + lang2Codes
                + ";\n"
                + "  private static final int[] ISO_639_1_TO_2 = new int[] "
                + lang2To3
                + ";\n"
                + "  private static final int[] ISO_639_2_TO_1 = new int[] "
                + lang3To2
                + ";\n"
                + "  private static final String[] ISO_3166_2_CODES = new String[] "
                + reg3Codes
                + ";\n"
                + "  private static final String[] ISO_3166_2_NAMES = new String[] "
                + reg3Names
                + ";\n"
                + "  private static final String[] ISO_3166_1_CODES = new String[] "
                + reg2Codes
                + ";\n"
                + "  private static final int[] ISO_3166_1_TO_2 = new int[] "
                + reg2To3
                + ";\n"
                + "  private static final int[] ISO_3166_2_TO_1 = new int[] "
                + reg3To2
                + ";\n"
                + "  private static final int[] LANGUAGE_REGION = new int[] "
                + langRegion
                + ";\n"
                + extraMembers
                + "}\n";
    }

    @Test
    public void existingLocaleManagerReaderIgnoresCommentsStringsCharLiteralsAndEqualityChecks() {
        String source =
                "class LocaleManager {\n"
                    + "  private static final char QUOTE = '\"';\n"
                    + "  // ISO_639_2_CODES = null;\n"
                    + "  /* ISO_639_2_CODES = new String[] {\"bad\"}; */\n"
                    + "  private static final String DOC = \"\\\"ISO_639_2_CODES = null;\\\"\";\n"
                    + "  static boolean f() { if (ISO_639_2_CODES == null) { return false; } return"
                    + " true; }\n"
                    + "  private static final String[] ISO_639_2_CODES = new String[] {\"eng\"};\n"
                    + "  // private static final int[] REGIONS_YUE = new int[] { 99 };\n"
                    + "  private static final int[] REGIONS_YUE = new int[] { 1, 0 };\n"
                    + "  /* private static final int[] REGIONS_YUE = new int[] { 0, 1 }; */\n"
                    + "}\n";
        assertEquals(
                Collections.singletonList("eng"),
                ExistingLocaleManagerReader.parseStringArray(source, "ISO_639_2_CODES"));
        Map<String, List<String>> regions =
                ExistingLocaleManagerReader.parsePerLanguageRegionArrays(
                        source, Arrays.asList("CHN", "HKG"));
        assertEquals(Arrays.asList("HKG", "CHN"), regions.get("yue"));
    }

    @Test
    public void existingLocaleManagerReaderReadPopulatesSeededDefaultsAndFallbacks() {
        String source =
                minimalLocaleManagerSource(
                        "{\"eng\", \"fra\", \"deu\", \"und\", \"zho\"}",
                        "{\"English\", \"French\", \"German\", \"Undetermined\", \"Chinese\"}",
                        "{\"en\", \"fr\", \"de\", \"zh\"}",
                        "{0, 1, 2, 4}",
                        "{0, 1, 2, -1, 3}",
                        "{\"AIA\", \"USA\", \"FRA\", \"DEU\"}",
                        "{\"Anguilla\", \"United States\", \"France\", \"Germany\"}",
                        "{\"AI\", \"US\", \"FR\", \"DE\"}",
                        "{0, 1, 2, 3}",
                        "{0, 1, 2, 3}",
                        "{0, 2, 3, -1, -1}",
                        "  private static final int[] REGIONS_ENG = new int[] { 0, 1 };\n"
                                + "  private static final int[] REGIONS_DEU = new int[] {};\n");
        ExistingLocaleManagerReader.BaselineSnapshot snapshot =
                ExistingLocaleManagerReader.read(source);

        assertEquals(Set.of("eng", "fra", "deu", "zho"), snapshot.seededLanguages);
        assertEquals(Arrays.asList("AIA", "USA"), snapshot.associatedRegions.get("eng"));
        assertEquals("AIA", snapshot.seededDefaultRegions.get("eng"));
        assertEquals("FRA", snapshot.seededDefaultRegions.get("fra"));
        // Empty REGIONS_DEU falls back to LANGUAGE_REGION entry (DEU)
        assertEquals(Collections.singletonList("DEU"), snapshot.associatedRegions.get("deu"));
        assertEquals("DEU", snapshot.seededDefaultRegions.get("deu"));
        // Language with -1 default region has no seeded default
        assertNull(snapshot.seededDefaultRegions.get("zho"));

        // Feeding snapshot.seededDefaultRegions into resolveDefaultRegion preserves baseline
        // default
        assertEquals(
                "AIA",
                LocaleTableGenerator.resolveDefaultRegion(
                        "eng",
                        snapshot.associatedRegions.get("eng"),
                        snapshot.seededDefaultRegions,
                        snapshot.language3to2,
                        snapshot.region2to3));
    }

    @Test
    public void existingLocaleManagerReaderThrowsOnMissingOrMalformedFields() {
        IllegalArgumentException missing =
                assertThrows(
                        IllegalArgumentException.class,
                        () ->
                                ExistingLocaleManagerReader.parseStringArray(
                                        "class Empty {}", "ISO_639_2_CODES"));
        assertTrue(missing.getMessage(), missing.getMessage().contains("ISO_639_2_CODES"));

        IllegalArgumentException malformed =
                assertThrows(
                        IllegalArgumentException.class,
                        () ->
                                ExistingLocaleManagerReader.parseIntArray(
                                        "class Broken {\n"
                                            + "  private static final int[] LANGUAGE_REGION ="
                                            + " null;\n"
                                            + "  private static final int[] OTHER = new int[] { 1,"
                                            + " 2 };\n"
                                            + "}\n",
                                        "LANGUAGE_REGION"));
        assertTrue(malformed.getMessage(), malformed.getMessage().contains("LANGUAGE_REGION"));
    }

    @Test
    public void existingLocaleManagerReaderThrowsOnMismatchedParallelArraySizes() {
        String mismatched =
                minimalLocaleManagerSource(
                        "{\"eng\", \"fra\"}",
                        "{\"English\"}",
                        "{\"en\"}",
                        "{0}",
                        "{0, -1}",
                        "{}",
                        "{}",
                        "{}",
                        "{}",
                        "{}",
                        "{-1, -1}",
                        "");
        IllegalArgumentException ex =
                assertThrows(
                        IllegalArgumentException.class,
                        () -> ExistingLocaleManagerReader.read(mismatched));
        assertTrue(
                ex.getMessage(),
                ex.getMessage().contains("ISO_639_2_CODES (2) != ISO_639_2_NAMES (1)"));
    }

    @Test
    public void existingLocaleManagerReaderThrowsOnOutOfBoundsIndices() {
        String badLang2To3 =
                minimalLocaleManagerSource(
                        "{\"eng\"}",
                        "{\"English\"}",
                        "{\"en\"}",
                        "{99}",
                        "{0}",
                        "{}",
                        "{}",
                        "{}",
                        "{}",
                        "{}",
                        "{-1}",
                        "");
        IllegalArgumentException langEx =
                assertThrows(
                        IllegalArgumentException.class,
                        () -> ExistingLocaleManagerReader.read(badLang2To3));
        assertTrue(langEx.getMessage(), langEx.getMessage().contains("ISO_639_1_TO_2"));

        String badLangRegion =
                minimalLocaleManagerSource(
                        "{\"eng\"}",
                        "{\"English\"}",
                        "{\"en\"}",
                        "{0}",
                        "{0}",
                        "{\"USA\"}",
                        "{\"United States\"}",
                        "{\"US\"}",
                        "{0}",
                        "{0}",
                        "{-2}",
                        "");
        IllegalArgumentException regionEx =
                assertThrows(
                        IllegalArgumentException.class,
                        () -> ExistingLocaleManagerReader.read(badLangRegion));
        assertTrue(regionEx.getMessage(), regionEx.getMessage().contains("LANGUAGE_REGION"));

        String badMultiRegion =
                minimalLocaleManagerSource(
                        "{\"eng\"}",
                        "{\"English\"}",
                        "{\"en\"}",
                        "{0}",
                        "{0}",
                        "{\"USA\"}",
                        "{\"United States\"}",
                        "{\"US\"}",
                        "{0}",
                        "{0}",
                        "{0}",
                        "  private static final int[] REGIONS_ENG = new int[] { 0, 5 };\n");
        IllegalArgumentException multiEx =
                assertThrows(
                        IllegalArgumentException.class,
                        () -> ExistingLocaleManagerReader.read(badMultiRegion));
        assertTrue(multiEx.getMessage(), multiEx.getMessage().contains("REGIONS_ENG"));
    }

    @Test
    public void resolveDefaultRegionUsesLikelySubtagForNonBaselineAndPreservesBaseline() {
        Map<String, String> lang3to2 = Map.of("eng", "en");
        Map<String, String> region2to3 =
                Map.of(
                        "HK", "HKG",
                        "CN", "CHN",
                        "IQ", "IRQ",
                        "IR", "IRN",
                        "UG", "UGA",
                        "KE", "KEN",
                        "US", "USA");
        Map<String, String> seededDefaults = Map.of("eng", "AIA");

        // Non-baseline multi-region languages use CLDR likely region
        assertEquals(
                "HKG",
                LocaleTableGenerator.resolveDefaultRegion(
                        "yue", Arrays.asList("CHN", "HKG"), seededDefaults, lang3to2, region2to3));
        assertEquals(
                "IRQ",
                LocaleTableGenerator.resolveDefaultRegion(
                        "ckb", Arrays.asList("IRN", "IRQ"), seededDefaults, lang3to2, region2to3));
        assertEquals(
                "UGA",
                LocaleTableGenerator.resolveDefaultRegion(
                        "teo", Arrays.asList("KEN", "UGA"), seededDefaults, lang3to2, region2to3));
        // Seeded baseline languages preserve their baseline default rather than overriding with ICU
        assertEquals(
                "AIA",
                LocaleTableGenerator.resolveDefaultRegion(
                        "eng", Arrays.asList("AIA", "USA"), seededDefaults, lang3to2, region2to3));
    }
}
