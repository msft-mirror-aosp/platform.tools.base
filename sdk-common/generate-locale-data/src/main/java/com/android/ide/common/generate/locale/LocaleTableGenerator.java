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

package com.android.ide.common.generate.locale;

import com.google.common.base.Charsets;
import com.google.common.base.Joiner;
import com.google.common.base.Splitter;
import com.google.common.collect.ArrayListMultimap;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.Lists;
import com.google.common.collect.Maps;
import com.google.common.collect.Multimap;
import com.google.common.io.ByteStreams;
import com.google.common.io.Files;
import com.ibm.icu.lang.UScript;
import com.ibm.icu.text.DisplayContext;
import com.ibm.icu.text.LocaleDisplayNames;
import com.ibm.icu.util.ULocale;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.MissingResourceException;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarInputStream;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Code which generates the lookup tables in sdk-common's LocaleManager.
 *
 * <p>This uses ICU data to look up language codes, language names, script codes, script names,
 * region codes, region names, and language-to-region / language-to-script mappings, augments these
 * with data from ISO 639, ISO 3166, UN M.49, and curated ISO 639-3 macrolanguage children, and then
 * generates code tables for {@code LocaleManager}.
 *
 * <p>Usage:
 *
 * <pre>
 * java -ea com.android.ide.common.generate.locale.LocaleTableGenerator \
 *     [--repo-root /path/to/studio-main] [--seed-existing]
 * </pre>
 *
 * <p>When {@code --repo-root} (or system property {@code locale.generator.repoRoot}) is supplied,
 * {@code LocaleManager.java} is updated in place. When {@code --seed-existing} is supplied, the
 * existing {@code LocaleManager.java} language/region tables are seeded first so offline ISO/UNSD
 * spec files are not required to preserve existing entries while updating ICU/script tables.
 */
public class LocaleTableGenerator {
    private static final boolean DEBUG = true;
    private static final boolean ESCAPE_UNICODE = false;
    private static final String LOCALE_MANAGER_REL_PATH =
            "tools/base/sdk-common/src/main/java/com/android/ide/common/resources/LocaleManager.java";

    /** Non-linguistic, reserved, or conflicting codes excluded from Android locale tables. */
    private static final Set<String> EXCLUDED_LANGUAGES =
            Set.of("", "root", "car", "zxx", "und", "mul", "mis");

    /** Special/non-linguistic ISO 15924 script codes excluded from Android script tables. */
    private static final Set<String> EXCLUDED_SCRIPTS =
            Set.of("Zyyy", "Zinh", "Zzzz", "Zxxx", "Zmth", "Zsym", "Zsye", "Qaai");

    private static final class CuratedIso639_3Override {
        final String iso3;
        final String displayName;
        final Set<String> regions;
        final Set<String> scripts;

        CuratedIso639_3Override(
                String iso3, String displayName, Set<String> regions, Set<String> scripts) {
            this.iso3 = iso3;
            this.displayName = displayName;
            this.regions = regions;
            this.scripts = scripts;
        }
    }

    /**
     * Curated BCP 47 ISO 639-3 macrolanguage children absent from ICU's {@code
     * ULocale.getAvailableLocales()} (or subject to ICU canonicalization such as {@code cmn ->
     * zh}). Keyed on the literal ISO 639-3 code. Candidate regions and scripts are unordered sets;
     * final output ordering puts the default region or CLDR likely script first, then sorts the
     * rest alphabetically.
     */
    private static final List<CuratedIso639_3Override> CURATED_ISO_639_3_OVERRIDES =
            List.of(
                    new CuratedIso639_3Override(
                            "cmn",
                            "Mandarin Chinese",
                            Set.of("CHN", "SGP", "TWN"),
                            Set.of("Hans", "Hant")),
                    new CuratedIso639_3Override(
                            "nan",
                            "Min Nan Chinese",
                            Set.of("CHN", "MYS", "SGP", "TWN"),
                            Set.of("Hans", "Hant", "Latn")));

    /**
     * NO_SUBSTITUTE returns null for untranslated codes instead of echoing the raw 4-letter code,
     * allowing valid self-named ISO 15924 scripts (e.g., Thai, Cham, Modi) to be retained.
     */
    private static final LocaleDisplayNames ENGLISH_DISPLAY_NAMES =
            LocaleDisplayNames.getInstance(ULocale.ENGLISH, DisplayContext.NO_SUBSTITUTE);

    private final File mRepoRoot;

    private final Map<String, String> mLanguage3to2;
    private final Map<String, String> mRegion3to2;
    private final Map<String, String> mLanguage2to3;
    private final Map<String, String> mRegion2to3;
    private final Map<String, String> mRegionName;
    private final Map<String, String> mLanguageName;
    private final Map<String, String> mScriptName;
    private final Map<String, String> mSeededDefaultRegions;
    private final Multimap<String, String> mAssociatedRegions;
    private final Multimap<String, String> mAssociatedScripts;
    private final List<String> mLanguage2Codes;
    private final List<String> mLanguage3Codes;
    private final List<String> mRegion2Codes;
    private final List<String> mRegion3Codes;
    private final List<String> mScriptCodes;
    private final Map<String, Integer> mLanguage2Index;
    private final Map<String, Integer> mLanguage3Index;
    private final Map<String, Integer> mRegion2Index;
    private final Map<String, Integer> mRegion3Index;
    private final Map<String, Integer> mScriptIndex;
    private final Map<String, List<String>> mRegionLists;
    private final Map<String, List<String>> mScriptLists;

    static final class CliOptions {
        final File repoRoot;
        final boolean seedExisting;

        CliOptions(File repoRoot, boolean seedExisting) {
            this.repoRoot = repoRoot;
            this.seedExisting = seedExisting;
        }
    }

    static CliOptions parseArgs(String[] args, String defaultRepoRoot) {
        String repoRootPath = defaultRepoRoot != null ? defaultRepoRoot : "";
        boolean seedExisting = false;
        for (int i = 0; i < args.length; i++) {
            if ("--repo-root".equals(args[i])) {
                if (i + 1 >= args.length || args[i + 1].startsWith("--")) {
                    throw new IllegalArgumentException("--repo-root requires a path argument");
                }
                repoRootPath = args[++i];
            } else if ("--seed-existing".equals(args[i])) {
                seedExisting = true;
            } else {
                throw new IllegalArgumentException(
                        "Unknown argument: "
                                + args[i]
                                + " (supported: --repo-root <path>, --seed-existing)");
            }
        }
        File repoRoot = repoRootPath.isEmpty() ? null : new File(repoRootPath);
        return new CliOptions(repoRoot, seedExisting);
    }

    @SuppressWarnings("")
    public static void main(String[] args) {
        ensureAssertionsEnabled();
        CliOptions options = parseArgs(args, System.getProperty("locale.generator.repoRoot", ""));
        new LocaleTableGenerator(options.repoRoot, options.seedExisting).generate();
    }

    @SuppressWarnings({"AssertWithSideEffects", "AssertionSideEffect", "ConstantConditions"})
    private static void ensureAssertionsEnabled() {
        boolean assertionsEnabled = false;
        assert assertionsEnabled = true; // Intentional side-effect
        if (!assertionsEnabled) {
            System.err.println("Run this generator with assertions enabled (-ea) -- edit the ");
            System.err.println("Run Configuration; click on Modify options, then add VM Option,");
            System.err.println("then add -ea.");
            System.exit(-1);
        }
    }

    private void importLanguageSpec() {
        // Read in contents of http://www.loc.gov/standards/iso639-2/ISO-639-2_utf-8.txt
        byte[] bytes = new byte[0];
        try {
            HttpURLConnection connection = null;
            InputStream stream =
                    LocaleTableGenerator.class.getResourceAsStream("/ISO-639-2_utf-8.txt");
            if (stream == null) {
                // Try to fetch it remotely
                URL url = new URL("https://www.loc.gov/standards/iso639-2/ISO-639-2_utf-8.txt");
                connection = (HttpURLConnection) url.openConnection();
                stream = connection.getInputStream();
                if (stream == null) {
                    System.err.println("Couldn't find 639-2 spec; download from "
                            + "http://www.loc.gov/standards/iso639-2/ISO-639-2_utf-8.txt and place "
                            + "in source folder");
                    System.exit(-1);
                }
            }
            bytes = ByteStreams.toByteArray(stream);
            stream.close();
            if (connection != null) {
                connection.disconnect();
            }
        } catch (IOException e) {
            assert false;
        }
        if (bytes.length == 0L) {
            System.err.println("Could not read language spec");
            System.exit(-1);
        }
        String spec = new String(bytes, Charsets.UTF_8);
        if (spec.charAt(0) == '\ufeff') { // Strip off UTF-8 BOM
            spec = spec.substring(1);
        }
        int count3 = 0;
        int count2 = 0;
        int matched = 0;
        for (String line : Splitter.on('\n').trimResults().omitEmptyStrings().split(spec)) {
            String[] components = line.split("\\|");
            assert components.length == 5 : line;
            String iso2 = components[2];
            String iso3 = components[0];
            String languageName = components[3];
            assert iso3 != null : line;
            assert iso2 != null : line;
            assert languageName != null : line;
            if (iso3.contains("-") || languageName.contains("Reserved")) {
                // e.g. "qaa-qtz|||Reserved for local use|"
                continue;
            }
            assert iso3.length() == 3 : iso3;

            // 3 languages in that spec have deprecated codes which will not work right;
            // see LocaleFolderDetector#DEPRECATED_CODE for details
            switch (iso2) {
                case "he":
                    iso2 = "iw";
                    break;
                case "id":
                    iso2 = "in";
                    break;
                case "yi":
                    iso2 = "ji";
                    break;
            }

            if (!iso2.isEmpty() && mLanguage2to3.containsKey(iso2)) {
                // We already know about this one
                matched++;
                continue;
            } else if (isExcludedLanguage(iso3)) {
                // Non-linguistic, reserved, or conflicting code (e.g., zxx, und, mul, mis, car)
                continue;
            }
            if (!iso2.isEmpty()) {
                assert iso2.length() == 2 : iso2;
                mLanguage2to3.put(iso2, iso3);
                count2++;
            }
            if (!mLanguageName.containsKey(iso3)) {
                count3++;
                mLanguageName.put(iso3, languageName);
            }
        }

        if (DEBUG) {
            System.out.println("Added in " + count3 + " extra language codes from the "
                    + "ISO-639-2 spec, " + count2
                    + " of them for 2-letter codes, and " + matched
                    + " were ignored because we had ICU data.");
        }
    }

    private int findTagContentBegin(String html, String tag, int from) {
        int offset = from;
        while (offset < html.length()) {
            if (html.charAt(offset) == '<' && html.regionMatches(offset + 1, tag, 0, tag.length())) {
                while (html.charAt(offset) != '>') {
                    offset++;
                }
                return offset + 1;
            }
            offset++;
        }

        return -1;
    }

    private String getTagContent(String html, int start) {
        int end = html.indexOf('<', start);
        return html.substring(start, end).trim();
    }

    private void importRegionSpec() {
        try {
            InputStream stream = LocaleTableGenerator.class.getResourceAsStream("/obp.html");
            if (stream == null) {
                System.err.println(
                        "Visit https://www.iso.org/obp/ui/#search/code/ to see the full set of ISO"
                                + " 2 and 3 codes,");
                System.err.println(
                        "switch the \"Results per page\" dropdown to the max (300), and save the"
                                + " page.");
                System.err.println(
                        "Then check the .html file into the"
                                + " sdk-common/generate-locale-data/src/main/resources/");
                System.err.println("folder and rerun.");
                System.exit(-1);
            }

            byte[] bytes = ByteStreams.toByteArray(stream);
            String s = new String(bytes, Charsets.UTF_8);

            int count3 = 0;
            int matched = 0;
            int found = 0;

            for (String line : s.split("<tr")) {
                int offset = findTagContentBegin(line, "button", 0);
                if (offset == -1) {
                    continue;
                }
                String region = getTagContent(line, offset);
                int skip = findTagContentBegin(line, "td", offset);
                if (skip == -1) {
                    continue;
                }
                int iso2Begin = findTagContentBegin(line, "td", skip);
                if (iso2Begin == -1) {
                    continue;
                }
                String iso2 = getTagContent(line, iso2Begin);
                int iso3Begin = findTagContentBegin(line, "td", iso2Begin);
                if (iso3Begin == -1) {
                    continue;
                }

                String iso3 = getTagContent(line, iso3Begin);
                found++;

                String icuRegionName = mRegionName.get(iso3);
                String icuRegion3 = mRegion2to3.get(iso2);
                if (icuRegion3 == null || icuRegionName == null) {
                    mRegion2to3.put(iso2, iso3);
                    mRegionName.put(iso3, region);
                    count3++; // AQ/ATA (Antarctica)
                } else if (!iso3.equals(icuRegion3)) {
                    assert false : "Unexpected disagreement in the data; ICU vs ISO spec";
                } else {
                    matched++;
                }
            }

            if (found < 100) {
                System.err.println("Only found " + found + " entries in the obp database file.");
                System.err.println("This is suspicious and probably means the formatting changed");
                System.err.println("and the code to extract info from the HTML table needs to");
                System.err.println("be updated.");
                System.exit(-1);
            }
            if (DEBUG) {
                System.out.println("Added in " + count3 + " extra region codes from the OBP spec, "
                        + "and " + matched + " were ignored because we already had ICU data.");
            }

        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    private void importLanguageSpec639_3() {
        // This method reads in additional language data for iso-639-3; however, this is apparently
        // a MUCH larger spec -- it adds in over 7000 new languages, so leaving this out for now.
        //noinspection ConstantConditions
        if (true) {
            // If you put this back in sometime in the future, be sure to add attribution to
            //     ISO 639-3: http://www.iso639-3.sil.org/
            // to the LocaleManager javadoc.
            return;
        }

        InputStream stream = LocaleTableGenerator.class.getResourceAsStream("/iso-639-3.zip");
        if (stream == null) {
            System.err.println(""
                    + "Visit https://iso639-3.sil.org/code_tables/download_tables and\n"
                    + "download the UTF code tables zip file, then rename and copy it into\n"
                    + "    sdk-common/generate-locale-data/src/main/resources/iso-639-3.zip\n"
                    + "and rerun.");
            System.exit(-1);
        }

        int count3 = 0;
        int count2 = 0;
        int matched = 0;

        try {
            JarInputStream jarInputStream = new JarInputStream(stream);
            boolean found = false;
            while (true) {
                JarEntry entry = jarInputStream.getNextJarEntry();
                if (entry == null) {
                    break;
                } else if (entry.isDirectory()) {
                    continue;
                }
                String name = entry.getName();
                if (name.matches("iso-639-3_Code_Tables_\\d+/iso-639-3_\\d+\\.tab")) {
                    found = true;
                    byte[] bytes = ByteStreams.toByteArray(jarInputStream);
                    String s = new String(bytes, Charsets.UTF_8).replace("\r\n", "\n");
                    Pattern pattern =
                            Pattern.compile(
                                    "([^\t]*)\t([^\t]*)\t([^\t]*)\t([^\t]*)\t([^\t]*)\t([^\t]*)"
                                            + "\t([^\t]*)\t([^\t]*)");
                    for (String line : s.split("\n")) {
                        Matcher matcher = pattern.matcher(line);
                        if (matcher.find()) {
                            String iso3 = matcher.group(1); // id
                            String iso2 = matcher.group(3); // part 2t
                            String languageName = matcher.group(7); // ref_name
                            if (iso3.equals("Id") || languageName.equals("Ref_Name")) {
                                // This i the header line
                                continue;
                            }
                            if (!mLanguageName.containsKey(iso3)) {
                                if ("zxx".equals(iso3)) {
                                    // "No linguistic content
                                    continue;
                                }
                                mLanguageName.put(iso3, languageName);
                                count3++;
                                if (!iso2.isEmpty()) {
                                    mLanguage2to3.put(iso2, iso3);
                                    count2++;
                                }
                            } else {
                                matched++;
                            }
                        }
                    }
                }
            }
            jarInputStream.close();
            if (!found) {
                System.err.println("Didn't find the ISO 639-3 table file in the zip; the naming");
                System.err.println("scheme must have changed since this code was written.");
                System.exit(-1);
            }

            if (DEBUG) {
                System.out.println("Added in " + count3 + " extra language codes from the "
                        + "ISO-639-2 spec, " + count2
                        + " of them for 2-letter codes, and " + matched
                        + " were ignored because we had ICU data.");
            }
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    public LocaleTableGenerator() {
        this(null, false);
    }

    public LocaleTableGenerator(File repoRoot, boolean seedExisting) {
        mRepoRoot = repoRoot;
        mLanguage2to3 = Maps.newHashMap();
        mRegion2to3 = Maps.newHashMap();
        mLanguageName = Maps.newHashMap();
        mRegionName = Maps.newHashMap();
        mScriptName = Maps.newHashMap();
        mSeededDefaultRegions = Maps.newHashMap();
        mAssociatedRegions = ArrayListMultimap.create();
        mAssociatedScripts = ArrayListMultimap.create();
        mLanguage3to2 = Maps.newHashMap();
        mRegion3to2 = Maps.newHashMap();

        if (seedExisting) {
            // Seed existing language/region tables from LocaleManager when offline ISO/UNSD spec
            // files are not present, then layer new ICU 3-letter languages and regions on top.
            Set<String> preservedLanguages = loadBaselineSnapshot();
            importFromIcu4j(preservedLanguages);
        } else {
            // Full regeneration from ICU4J + ISO 639-2/3, ISO 3166, and UN M.49 specs.
            importFromIcu4j(Collections.emptySet());
            importLanguageSpec();
            importRegionSpec();
            importLanguageSpec639_3();
            importUNM49();
            for (Map.Entry<String, String> entry : mLanguage2to3.entrySet()) {
                mLanguage3to2.put(entry.getValue(), entry.getKey());
            }
            for (Map.Entry<String, String> entry : mRegion2to3.entrySet()) {
                mRegion3to2.put(entry.getValue(), entry.getKey());
            }
        }

        // Augment with curated ISO 639-3 macrolanguage children (e.g., cmn, nan).
        importCuratedIso639_3Overrides();

        // Populate ISO 15924 script names and language-to-script mappings from ICU4J.
        importScriptsFromIcu4j();

        // Register deprecated codes manually. This is done *after* we produce the
        // reverse map above, such that we make sure we don't accidentally have
        // the 3-letter new code map back and override the proper 3-letter code
        // with the deprecated code
        if (!mLanguageName.containsKey("ind")) {
            mLanguageName.put("ind", "Indonesian");
        }
        if (!mLanguageName.containsKey("yid")) {
            mLanguageName.put("yid", "Yiddish");
        }
        if (!mLanguageName.containsKey("heb")) {
            mLanguageName.put("heb", "Hebrew");
        }
        mLanguage2to3.put("in", "ind"); // proper 3-letter code, but NOT mapping back: should be id
        mLanguage2to3.put("ji", "yid"); // proper 3-letter code, but NOT mapping back: should be yi
        mLanguage2to3.put("iw", "heb"); // proper 3-letter code, but NOT mapping back: should be he
        // Make sure the forward map (from 3 to 2) is also using the primary (new) code
        mLanguage3to2.put("ind", "in");
        mLanguage3to2.put("heb", "iw");
        mLanguage3to2.put("yid", "ji");

        mLanguage2Codes = sorted(mLanguage2to3.keySet());
        mLanguage3Codes = sorted(mLanguageName.keySet());
        mRegion2Codes = sorted(mRegion2to3.keySet());
        mRegion3Codes = sorted(mRegionName.keySet());
        mScriptCodes = sorted(mScriptName.keySet());

        mLanguage2Index = Maps.newHashMap();
        for (int i = 0, n = mLanguage2Codes.size(); i < n; i++) {
            mLanguage2Index.put(mLanguage2Codes.get(i), i);
        }
        mLanguage3Index = Maps.newHashMap();
        for (int i = 0, n = mLanguage3Codes.size(); i < n; i++) {
            mLanguage3Index.put(mLanguage3Codes.get(i), i);
        }
        mRegion2Index = Maps.newHashMap();
        for (int i = 0, n = mRegion2Codes.size(); i < n; i++) {
            mRegion2Index.put(mRegion2Codes.get(i), i);
        }
        mRegion3Index = Maps.newHashMap();
        for (int i = 0, n = mRegion3Codes.size(); i < n; i++) {
            mRegion3Index.put(mRegion3Codes.get(i), i);
        }
        mScriptIndex = Maps.newHashMap();
        for (int i = 0, n = mScriptCodes.size(); i < n; i++) {
            mScriptIndex.put(mScriptCodes.get(i), i);
        }

        // Compute list of ordered regions
        mRegionLists = Maps.newHashMap();
        for (String code : mLanguage3Codes) {
            Collection<String> regions = mAssociatedRegions.get(code);
            final String defaultRegion = getDefaultRegionFor(code);
            if (regions.size() < 2) {
                if (regions.size() == 1 && defaultRegion != null) {
                    assert regions.iterator().next().equals(defaultRegion);
                    mRegionLists.put(code, Collections.singletonList(defaultRegion));
                } else if (regions.size() == 1) {
                    mRegionLists.put(code, Collections.singletonList(regions.iterator().next()));
                } else if (defaultRegion != null) {
                    mRegionLists.put(code, Collections.singletonList(defaultRegion));
                }
            } else {
                final List<String> sorted = Lists.newArrayList(regions);
                sorted.sort((o1, o2) -> {
                    int delta = defaultFirstComparator(defaultRegion).compare(o1, o2);
                    assert delta != 0 : "Found more than one occurrence of " + o1 + " in " + sorted;
                    return delta;
                });
                mRegionLists.put(code, sorted);
            }
        }

        // Compute ordered list of relevant scripts per language, placing the CLDR likely script
        // first (mirroring mRegionLists) so LANGUAGE_SCRIPT stores the primary script.
        mScriptLists = Maps.newHashMap();
        for (String code : mLanguage3Codes) {
            Collection<String> scripts = mAssociatedScripts.get(code);
            if (!scripts.isEmpty()) {
                mScriptLists.put(code, orderScripts(code, mLanguage3to2, scripts));
            }
        }
    }

    private static Comparator<String> defaultFirstComparator(String preferred) {
        return Comparator.<String, Boolean>comparing(s -> !s.equals(preferred))
                .thenComparing(Comparator.naturalOrder());
    }

    static List<String> orderScripts(
            String languageCode, Map<String, String> language3to2, Collection<String> scripts) {
        Set<String> uniqueScripts = new LinkedHashSet<>(scripts);
        if (uniqueScripts.size() < 2) {
            return Lists.newArrayList(uniqueScripts);
        }
        String lookupCode = language3to2.getOrDefault(languageCode, languageCode);
        String likelyScript = ULocale.addLikelySubtags(new ULocale(lookupCode)).getScript();
        String defaultScript =
                !isExcludedScript(likelyScript) && uniqueScripts.contains(likelyScript)
                        ? likelyScript
                        : null;
        List<String> ordered = Lists.newArrayList(uniqueScripts);
        ordered.sort(defaultFirstComparator(defaultScript));
        return ordered;
    }

    private static boolean isExcludedLanguage(String language) {
        if (language == null || !language.matches("[a-z]{2,3}")) {
            return true;
        }
        if (EXCLUDED_LANGUAGES.contains(language)) {
            return true;
        }
        return language.length() == 3
                && language.compareTo("qaa") >= 0
                && language.compareTo("qtz") <= 0;
    }

    private static boolean isExcludedScript(String script) {
        if (script == null || !script.matches("[A-Z][a-z]{3}")) {
            return true;
        }
        if (EXCLUDED_SCRIPTS.contains(script)) {
            return true;
        }
        return script.compareTo("Qaaa") >= 0 && script.compareTo("Qabx") <= 0;
    }

    private String resolveIso3Language(ULocale locale, boolean preferMappedTwoLetter) {
        String language = locale.getLanguage();
        if (isExcludedLanguage(language)) {
            return null;
        }
        String language3;
        if (language.length() == 3) {
            language3 = language;
        } else {
            language3 = preferMappedTwoLetter ? mLanguage2to3.get(language) : null;
            if (language3 == null) {
                try {
                    language3 = locale.getISO3Language();
                } catch (MissingResourceException e) {
                    return null;
                }
            }
        }
        if (language3 == null || language3.length() != 3 || isExcludedLanguage(language3)) {
            return null;
        }
        return language3;
    }

    private void importFromIcu4j(Set<String> preservedLanguages) {
        for (ULocale locale : ULocale.getAvailableLocales()) {
            String language = locale.getLanguage();
            String language3 = resolveIso3Language(locale, false);
            if (language3 == null) {
                continue;
            }
            String displayLanguage = locale.getDisplayLanguage(ULocale.ENGLISH);
            String region3;
            try {
                region3 = locale.getISO3Country();
            } catch (MissingResourceException e) {
                region3 = "";
            }
            String region2 = locale.getCountry();
            String displayCountry = locale.getDisplayCountry(ULocale.ENGLISH);
            importIcuLocaleEntry(
                    language,
                    language3,
                    displayLanguage,
                    region2,
                    region3,
                    displayCountry,
                    preservedLanguages,
                    mLanguageName,
                    mLanguage2to3,
                    mRegionName,
                    mRegion2to3,
                    mAssociatedRegions);
        }
    }

    static void importIcuLocaleEntry(
            String language,
            String language3,
            String displayLanguage,
            String region2,
            String region3,
            String displayCountry,
            Set<String> preservedLanguages,
            Map<String, String> languageName,
            Map<String, String> language2to3,
            Map<String, String> regionName,
            Map<String, String> region2to3,
            Multimap<String, String> associatedRegions) {
        boolean preserveBaseline = !preservedLanguages.isEmpty();
        boolean isPreservedLanguage = preservedLanguages.contains(language3);
        if (!preserveBaseline || !languageName.containsKey(language3)) {
            if (displayLanguage == null
                    || displayLanguage.length() < 2
                    || !Character.isUpperCase(displayLanguage.charAt(0))) {
                return;
            }
            languageName.put(language3, displayLanguage);
            if (!preserveBaseline && language != null && language.length() == 2) {
                language2to3.put(language, language3);
            }
        }

        if (region3 != null && region3.length() == 3) {
            if (!preserveBaseline) {
                if (displayCountry != null && !displayCountry.isEmpty()) {
                    regionName.put(region3, displayCountry);
                }
                if (region2 != null
                        && region2.length() == 2
                        && !region3.equals(region2)
                        && regionName.containsKey(region3)) {
                    region2to3.put(region2, region3);
                }
            }
            if (regionName.containsKey(region3)
                    && !isPreservedLanguage
                    && !associatedRegions.containsEntry(language3, region3)) {
                associatedRegions.put(language3, region3);
            }
        }
    }

    private void importCuratedIso639_3Overrides() {
        for (CuratedIso639_3Override entry : CURATED_ISO_639_3_OVERRIDES) {
            assert entry.iso3.length() == 3 : entry.iso3;
            assert entry.displayName.length() >= 2
                            && Character.isUpperCase(entry.displayName.charAt(0))
                    : entry.displayName;
            mLanguageName.putIfAbsent(entry.iso3, entry.displayName);
            for (String region3 : entry.regions) {
                if (mRegionName.containsKey(region3)
                        && !mAssociatedRegions.containsEntry(entry.iso3, region3)) {
                    mAssociatedRegions.put(entry.iso3, region3);
                }
            }
            for (String script : entry.scripts) {
                registerScript(entry.iso3, script);
            }
        }
    }

    private void importScriptsFromIcu4j() {
        for (ULocale locale : ULocale.getAvailableLocales()) {
            String language3 = resolveIso3Language(locale, true);
            if (language3 == null || !mLanguageName.containsKey(language3)) {
                continue;
            }

            String explicitScript = locale.getScript();
            if (!isExcludedScript(explicitScript)) {
                registerScript(language3, explicitScript);
            }

            ULocale maximized = ULocale.addLikelySubtags(locale);
            String likelyScript = maximized.getScript();
            if (!isExcludedScript(likelyScript)) {
                registerScript(language3, likelyScript);
            }
        }

        // Populate full catalog of valid ISO 15924 scripts from ICU UScript.
        for (int scriptCode = 0; scriptCode < UScript.CODE_LIMIT; scriptCode++) {
            String shortName = UScript.getShortName(scriptCode);
            if (!isExcludedScript(shortName)) {
                registerScriptName(shortName);
            }
        }
    }

    private void registerScript(String language3, String script) {
        if (registerScriptName(script) && !mAssociatedScripts.containsEntry(language3, script)) {
            mAssociatedScripts.put(language3, script);
        }
    }

    static String resolveScriptDisplayName(String script) {
        if (isExcludedScript(script)) {
            return null;
        }
        if (UScript.getCodeFromName(script) == UScript.INVALID_CODE) {
            return null;
        }
        String displayName = ENGLISH_DISPLAY_NAMES.scriptDisplayName(script);
        if (displayName == null
                || displayName.length() < 2
                || !Character.isUpperCase(displayName.charAt(0))) {
            return null;
        }
        return displayName;
    }

    private boolean registerScriptName(String script) {
        if (mScriptName.containsKey(script)) {
            return true;
        }
        String displayName = resolveScriptDisplayName(script);
        if (displayName == null) {
            return false;
        }
        mScriptName.put(script, displayName);
        return true;
    }

    private Set<String> loadBaselineSnapshot() {
        if (mRepoRoot == null) {
            throw new IllegalArgumentException("--seed-existing requires --repo-root <path>");
        }
        File file = new File(mRepoRoot, LOCALE_MANAGER_REL_PATH);
        if (!file.exists()) {
            throw new IllegalArgumentException("Did not find " + file + " for --seed-existing");
        }
        try {
            String content = Files.asCharSource(file, Charsets.UTF_8).read();
            ExistingLocaleManagerReader.BaselineSnapshot snapshot =
                    ExistingLocaleManagerReader.read(content);
            mLanguageName.putAll(snapshot.languageName);
            mLanguage2to3.putAll(snapshot.language2to3);
            mLanguage3to2.putAll(snapshot.language3to2);
            mRegionName.putAll(snapshot.regionName);
            mRegion2to3.putAll(snapshot.region2to3);
            mRegion3to2.putAll(snapshot.region3to2);
            mAssociatedRegions.putAll(snapshot.associatedRegions);
            mSeededDefaultRegions.putAll(snapshot.seededDefaultRegions);
            return snapshot.seededLanguages;
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * Isolated reader for seeding baseline language/region tables from an existing checked-in
     * {@code LocaleManager.java} when offline ISO/UNSD spec downloads are unavailable. Uses a
     * comment- and escape-aware Java array-element lexer so google-java-format wrapped strings
     * (e.g., {@code "a" + "b"}) and line-wrapped declarations parse reliably.
     */
    static final class ExistingLocaleManagerReader {
        private static final Pattern REGIONS_ARRAY_HEADER =
                Pattern.compile(
                        "private\\s+static\\s+final\\s+int\\[\\]\\s+REGIONS_([A-Z]{3})\\s*=\\s*new\\s+int\\[\\]\\s*\\{");

        static final class BaselineSnapshot {
            final Set<String> seededLanguages = new HashSet<>();
            final Map<String, String> languageName = Maps.newHashMap();
            final Map<String, String> language2to3 = Maps.newHashMap();
            final Map<String, String> language3to2 = Maps.newHashMap();
            final Map<String, String> regionName = Maps.newHashMap();
            final Map<String, String> region2to3 = Maps.newHashMap();
            final Map<String, String> region3to2 = Maps.newHashMap();
            final Multimap<String, String> associatedRegions = ArrayListMultimap.create();
            final Map<String, String> seededDefaultRegions = Maps.newHashMap();
        }

        private final String withoutComments;
        private final String codeOnly;

        ExistingLocaleManagerReader(String content) {
            char[] noComments = content.toCharArray();
            char[] noCommentsOrLiterals = content.toCharArray();
            boolean inString = false;
            boolean inChar = false;
            boolean inLineComment = false;
            boolean inBlockComment = false;
            for (int i = 0; i < noComments.length; i++) {
                char c = noComments[i];
                char next = i + 1 < noComments.length ? noComments[i + 1] : 0;
                if (inLineComment) {
                    if (c == '\n') {
                        inLineComment = false;
                    } else {
                        noComments[i] = ' ';
                        noCommentsOrLiterals[i] = ' ';
                    }
                } else if (inBlockComment) {
                    if (c == '*' && next == '/') {
                        noComments[i] = ' ';
                        noCommentsOrLiterals[i] = ' ';
                        noComments[++i] = ' ';
                        noCommentsOrLiterals[i] = ' ';
                        inBlockComment = false;
                    } else if (c != '\n') {
                        noComments[i] = ' ';
                        noCommentsOrLiterals[i] = ' ';
                    }
                } else if (inString) {
                    if (c == '\\' && i + 1 < noComments.length) {
                        noCommentsOrLiterals[i] = ' ';
                        noCommentsOrLiterals[++i] = ' ';
                    } else if (c == '"') {
                        noCommentsOrLiterals[i] = ' ';
                        inString = false;
                    } else if (c != '\n') {
                        noCommentsOrLiterals[i] = ' ';
                    }
                } else if (inChar) {
                    if (c == '\\' && i + 1 < noComments.length) {
                        noCommentsOrLiterals[i] = ' ';
                        noCommentsOrLiterals[++i] = ' ';
                    } else if (c == '\'') {
                        noCommentsOrLiterals[i] = ' ';
                        inChar = false;
                    } else if (c != '\n') {
                        noCommentsOrLiterals[i] = ' ';
                    }
                } else if (c == '/' && next == '/') {
                    noComments[i] = ' ';
                    noCommentsOrLiterals[i] = ' ';
                    noComments[++i] = ' ';
                    noCommentsOrLiterals[i] = ' ';
                    inLineComment = true;
                } else if (c == '/' && next == '*') {
                    noComments[i] = ' ';
                    noCommentsOrLiterals[i] = ' ';
                    noComments[++i] = ' ';
                    noCommentsOrLiterals[i] = ' ';
                    inBlockComment = true;
                } else if (c == '"') {
                    noCommentsOrLiterals[i] = ' ';
                    inString = true;
                } else if (c == '\'') {
                    noCommentsOrLiterals[i] = ' ';
                    inChar = true;
                }
            }
            this.withoutComments = new String(noComments);
            this.codeOnly = new String(noCommentsOrLiterals);
        }

        static BaselineSnapshot read(String content) {
            return new ExistingLocaleManagerReader(content).readSnapshot();
        }

        BaselineSnapshot readSnapshot() {
            BaselineSnapshot snapshot = new BaselineSnapshot();
            List<String> lang3Codes = parseStringArray("ISO_639_2_CODES");
            List<String> lang3Names = parseStringArray("ISO_639_2_NAMES");
            List<String> lang2Codes = parseStringArray("ISO_639_1_CODES");
            List<Integer> lang2To3 = parseIntArray("ISO_639_1_TO_2");
            List<Integer> lang3To2 = parseIntArray("ISO_639_2_TO_1");

            List<String> reg3Codes = parseStringArray("ISO_3166_2_CODES");
            List<String> reg3Names = parseStringArray("ISO_3166_2_NAMES");
            List<String> reg2Codes = parseStringArray("ISO_3166_1_CODES");
            List<Integer> reg2To3 = parseIntArray("ISO_3166_1_TO_2");
            List<Integer> reg3To2 = parseIntArray("ISO_3166_2_TO_1");
            List<Integer> langRegion = parseIntArray("LANGUAGE_REGION");

            requireSameSize("ISO_639_2_CODES", lang3Codes, "ISO_639_2_NAMES", lang3Names);
            requireSameSize("ISO_639_1_CODES", lang2Codes, "ISO_639_1_TO_2", lang2To3);
            requireSameSize("ISO_639_2_CODES", lang3Codes, "ISO_639_2_TO_1", lang3To2);
            requireSameSize("ISO_3166_2_CODES", reg3Codes, "ISO_3166_2_NAMES", reg3Names);
            requireSameSize("ISO_3166_1_CODES", reg2Codes, "ISO_3166_1_TO_2", reg2To3);
            requireSameSize("ISO_3166_2_CODES", reg3Codes, "ISO_3166_2_TO_1", reg3To2);
            requireSameSize("ISO_639_2_CODES", lang3Codes, "LANGUAGE_REGION", langRegion);

            for (int i = 0; i < lang3Codes.size(); i++) {
                String iso3 = lang3Codes.get(i);
                if (isExcludedLanguage(iso3)) {
                    continue;
                }
                snapshot.seededLanguages.add(iso3);
                snapshot.languageName.put(iso3, lang3Names.get(i));
                int iso2Idx = lang3To2.get(i);
                if (iso2Idx != -1) {
                    snapshot.language3to2.put(
                            iso3, getIndexed(lang2Codes, iso2Idx, "ISO_639_2_TO_1"));
                }
            }
            for (int i = 0; i < lang2Codes.size(); i++) {
                String iso3 = getIndexed(lang3Codes, lang2To3.get(i), "ISO_639_1_TO_2");
                if (!isExcludedLanguage(iso3)) {
                    snapshot.language2to3.put(lang2Codes.get(i), iso3);
                }
            }
            for (int i = 0; i < reg3Codes.size(); i++) {
                snapshot.regionName.put(reg3Codes.get(i), reg3Names.get(i));
                int iso2Idx = reg3To2.get(i);
                if (iso2Idx != -1) {
                    snapshot.region3to2.put(
                            reg3Codes.get(i), getIndexed(reg2Codes, iso2Idx, "ISO_3166_2_TO_1"));
                }
            }
            for (int i = 0; i < reg2Codes.size(); i++) {
                snapshot.region2to3.put(
                        reg2Codes.get(i), getIndexed(reg3Codes, reg2To3.get(i), "ISO_3166_1_TO_2"));
            }

            Map<String, List<String>> existingMultiRegions =
                    parsePerLanguageRegionArrays(reg3Codes);
            for (int i = 0; i < lang3Codes.size(); i++) {
                String iso3 = lang3Codes.get(i);
                if (isExcludedLanguage(iso3)) {
                    continue;
                }
                List<String> multi = existingMultiRegions.get(iso3);
                if (multi != null && !multi.isEmpty()) {
                    for (String r : multi) {
                        snapshot.associatedRegions.put(iso3, r);
                    }
                    snapshot.seededDefaultRegions.put(iso3, multi.get(0));
                } else if (langRegion.get(i) != -1) {
                    String reg3 = getIndexed(reg3Codes, langRegion.get(i), "LANGUAGE_REGION");
                    snapshot.associatedRegions.put(iso3, reg3);
                    snapshot.seededDefaultRegions.put(iso3, reg3);
                }
            }
            return snapshot;
        }

        static Map<String, List<String>> parsePerLanguageRegionArrays(
                String content, List<String> reg3Codes) {
            return new ExistingLocaleManagerReader(content).parsePerLanguageRegionArrays(reg3Codes);
        }

        Map<String, List<String>> parsePerLanguageRegionArrays(List<String> reg3Codes) {
            Map<String, List<String>> existingMultiRegions = Maps.newHashMap();
            Matcher headerMatcher = REGIONS_ARRAY_HEADER.matcher(codeOnly);
            while (headerMatcher.find()) {
                String iso3 = headerMatcher.group(1).toLowerCase(Locale.US);
                int openBrace = headerMatcher.end() - 1;
                String body = extractBracedBody(openBrace);
                List<String> regs = new ArrayList<>();
                Matcher numMatcher = Pattern.compile("-?\\d+").matcher(body);
                while (numMatcher.find()) {
                    regs.add(
                            getIndexed(
                                    reg3Codes,
                                    Integer.parseInt(numMatcher.group()),
                                    "REGIONS_" + headerMatcher.group(1)));
                }
                existingMultiRegions.put(iso3, regs);
            }
            return existingMultiRegions;
        }

        static List<String> parseStringArray(String content, String fieldName) {
            return new ExistingLocaleManagerReader(content).parseStringArray(fieldName);
        }

        List<String> parseStringArray(String fieldName) {
            String body = extractArrayBody(fieldName);
            List<String> result = new ArrayList<>();
            StringBuilder current = null;
            for (int i = 0; i < body.length(); i++) {
                char c = body.charAt(i);
                if (c == '"') {
                    if (current == null) {
                        current = new StringBuilder();
                    }
                    int end = findClosingQuote(body, i + 1);
                    current.append(unescapeJavaString(body.substring(i + 1, end)));
                    i = end;
                } else if (c == ',' && current != null) {
                    result.add(current.toString());
                    current = null;
                }
            }
            if (current != null) {
                result.add(current.toString());
            }
            return result;
        }

        static List<Integer> parseIntArray(String content, String fieldName) {
            return new ExistingLocaleManagerReader(content).parseIntArray(fieldName);
        }

        List<Integer> parseIntArray(String fieldName) {
            String body = extractArrayBody(fieldName);
            List<Integer> result = new ArrayList<>();
            Matcher m = Pattern.compile("-?\\d+").matcher(body);
            while (m.find()) {
                result.add(Integer.parseInt(m.group()));
            }
            return result;
        }

        private static void requireSameSize(
                String firstName, List<?> first, String secondName, List<?> second) {
            if (first.size() != second.size()) {
                throw new IllegalArgumentException(
                        firstName
                                + " ("
                                + first.size()
                                + ") != "
                                + secondName
                                + " ("
                                + second.size()
                                + ")");
            }
        }

        private static <T> T getIndexed(List<T> list, int index, String context) {
            if (index < 0 || index >= list.size()) {
                throw new IllegalArgumentException(
                        "Index out of bounds in "
                                + context
                                + ": "
                                + index
                                + " (size "
                                + list.size()
                                + ")");
            }
            return list.get(index);
        }

        private String extractArrayBody(String fieldName) {
            Matcher matcher =
                    Pattern.compile("\\b" + Pattern.quote(fieldName) + "\\s*=(?!=)")
                            .matcher(codeOnly);
            if (!matcher.find()) {
                throw new IllegalArgumentException("Could not find " + fieldName);
            }
            int open = codeOnly.indexOf('{', matcher.end());
            int semi = codeOnly.indexOf(';', matcher.end());
            if (open == -1 || (semi != -1 && semi < open)) {
                throw new IllegalArgumentException("Malformed array " + fieldName);
            }
            return extractBracedBody(open);
        }

        private String extractBracedBody(int openBraceIndex) {
            int depth = 0;
            for (int i = openBraceIndex; i < codeOnly.length(); i++) {
                char c = codeOnly.charAt(i);
                if (c == '{') {
                    depth++;
                } else if (c == '}' && --depth == 0) {
                    return withoutComments.substring(openBraceIndex + 1, i);
                }
            }
            throw new IllegalArgumentException(
                    "Unclosed brace starting at offset " + openBraceIndex);
        }

        private static int findClosingQuote(String src, int start) {
            for (int i = start; i < src.length(); i++) {
                char c = src.charAt(i);
                if (c == '\\') {
                    i++;
                } else if (c == '"') {
                    return i;
                }
            }
            throw new IllegalArgumentException("Unterminated string literal at offset " + start);
        }

        private static String unescapeJavaString(String s) {
            StringBuilder sb = new StringBuilder(s.length());
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c == '\\' && i + 1 < s.length()) {
                    char next = s.charAt(++i);
                    switch (next) {
                        case 'u':
                            if (i + 4 < s.length()) {
                                sb.append((char) Integer.parseInt(s.substring(i + 1, i + 5), 16));
                                i += 4;
                            } else {
                                sb.append("\\u");
                            }
                            break;
                        case '"':
                        case '\\':
                            sb.append(next);
                            break;
                        case 'n':
                            sb.append('\n');
                            break;
                        case 'r':
                            sb.append('\r');
                            break;
                        case 't':
                            sb.append('\t');
                            break;
                        default:
                            sb.append('\\').append(next);
                            break;
                    }
                } else {
                    sb.append(c);
                }
            }
            return sb.toString();
        }
    }

    @SuppressWarnings("UnusedDeclaration")
    private void registerMacroLanguage(String iso2, String iso3) {
        if (!mLanguage2to3.containsKey(iso2)) {
            assert mLanguageName.containsKey(iso3) : iso2;
            mLanguage2to3.put(iso2, iso3);
        }
    }

    private void importUNM49() {
        String fileContent;

        try {
            InputStream stream = LocaleTableGenerator.class.getResourceAsStream("/UNSD.csv");
            if (stream == null) {
                System.err.println(
                        "Visit https://unstats.un.org/unsd/methodology/m49/overview/ to see the"
                                + " full set of M49 codes,");
                System.err.println(
                        "and click the \"CSV\" button to download the data in CSV form.");
                System.err.println(
                        "Then save the .csv file at"
                                + " sdk-common/generate-locale-data/src/main/resources/UNSD.csv and"
                                + " rerun.");
                System.exit(-1);
            }

            byte[] bytes = ByteStreams.toByteArray(stream);
            fileContent = new String(bytes, Charsets.UTF_8);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }

        if (fileContent.charAt(0) == '\ufeff') { // Strip off UTF-8 BOM
            fileContent = fileContent.substring(1);
        }

        int found = 0;
        boolean firstLine = true;
        for (String line : Splitter.on('\n').trimResults().omitEmptyStrings().split(fileContent)) {
            if (firstLine) {
                assert line.equals(
                        "Global Code;Global Name;Region Code;Region Name;Sub-region Code;Sub-region"
                            + " Name;Intermediate Region Code;Intermediate Region Name;Country or"
                            + " Area;M49 Code;ISO-alpha2 Code;ISO-alpha3 Code;Least Developed"
                            + " Countries (LDC);Land Locked Developing Countries (LLDC);Small"
                            + " Island Developing States (SIDS)");
                firstLine = false;
                continue;
            }

            List<String> fields = ImmutableList.copyOf(Splitter.on(';').trimResults().split(line));

            // Global code/name
            if (registerUNM49Region(fields.get(0), fields.get(1))) found++;

            // Region code/name
            if (registerUNM49Region(fields.get(2), fields.get(3))) found++;

            // Sub-region code/name
            if (registerUNM49Region(fields.get(4), fields.get(5))) found++;

            // Intermediate region code/name
            if (registerUNM49Region(fields.get(6), fields.get(7))) found++;

            // Country or area code/name (these fields are deliberately out of order from the others
            // above to match column order in the csv).
            if (registerUNM49Region(fields.get(9), fields.get(8))) found++;
        }

        if (DEBUG) {
            System.out.println("Added in " + found + " extra region codes from the UN M49 data.");
        }
    }

    private boolean registerUNM49Region(String regionCode, String regionName) {
        // Many fields in the M49 data are not filled out.
        if (regionCode.length() == 0) return false;

        assert regionName.length() != 0 : "regionName must have value when regionCode is present";

        if (mRegionName.containsKey(regionCode)) {
            assert mRegionName.get(regionCode).equals(regionName)
                    : "Code '" + regionCode + "' has differing values.";
            return false;
        }

        mRegionName.put(regionCode, regionName);
        return true;
    }

    private String stripTrailing(String s) {
        return s.replaceAll(" +\n", "\n");
    }

    private void generate() {
        String header =
                "    // The remainder of this class is generated by generate-locale-data\n" +
                        "    // DO NOT EDIT MANUALLY\n\n";
        String code = header + stripTrailing(generateLocaleTables());
        if (DEBUG) {
            int lines = 0;
            for (int i = 0, n = code.length(); i < n; i++) {
                if (code.charAt(i) == '\n') {
                    lines++;
                }
            }
            System.out.println("Generated " + lines + " lines.");
        }
        try {
            File tempFile = File.createTempFile("LocaleData", ".java");
            Files.asCharSink(tempFile, Charsets.UTF_8).write(code);
            System.out.println("Wrote updated locale data code fragment to " + tempFile);

            if (mRepoRoot != null && mRepoRoot.getPath().length() > 0) {
                File file = new File(mRepoRoot, LOCALE_MANAGER_REL_PATH);
                if (!file.exists()) {
                    System.out.println("Did not find " + file + ": cannot update in place");
                    System.exit(-1);
                }
                String current = Files.asCharSource(file, Charsets.UTF_8).read();
                int index = current.indexOf(header);
                if (index == -1) {
                    System.err.println("Could not find the header in " + file + ": " + header);
                    System.exit(-1);
                }
                String updated = current.substring(0, index) + code + "}\n";
                Files.asCharSink(file, Charsets.UTF_8).write(updated);
                System.out.println("Updated " + file + " in place!");
            } else {
                System.out.println(
                        "FYI: Pass --repo-root <path> (or -Dlocale.generator.repoRoot=<path>) to"
                                + " update LocaleManager.java in place.");
            }

        } catch (IOException ioe) {
            ioe.printStackTrace();
            assert false;
        }
    }

    private String generateLocaleTables() {
        StringBuilder sb = new StringBuilder(5000);

        int level = 1;
        generateLanguageTables(sb, level);
        generateRegionTables(sb, level);
        generateRegionMappingTables(sb, level);
        generateScriptTables(sb, level);
        generateScriptMappingTables(sb, level);
        generateAssertions(sb, level);

        if (DEBUG) {
            System.out.println("Number of languages=" + mLanguageName.size());
            System.out.println("Number of regions=" + mRegionName.size());
            System.out.println("Number of scripts=" + mScriptName.size());
        }

        return sb.toString();
    }

    private void generateScriptTables(StringBuilder sb, int level) {
        indent(sb, level);
        sb.append("private static final String[] ISO_15924_CODES = new String[] {\n");
        int column = 0;
        int tableIndent = level + 2;
        indent(sb, tableIndent);
        for (int i = 0, n = mScriptCodes.size(); i < n; i++) {
            String code = mScriptCodes.get(i);
            sb.append('"').append(code).append('"');
            if (i < n - 1) {
                sb.append(", ");
            }
            column++;
            if (column == 8) {
                column = 0;
                sb.append("\n");
                if (i < n - 1) {
                    indent(sb, tableIndent);
                }
            }
        }
        sb.append("\n");
        indent(sb, level);
        sb.append("};\n\n");

        indent(sb, level);
        sb.append("private static final String[] ISO_15924_NAMES = new String[] {\n");
        for (int i = 0, n = mScriptCodes.size(); i < n; i++) {
            String code = mScriptCodes.get(i);
            String name = mScriptName.get(code);
            assert name != null : code;
            indent(sb, tableIndent);
            String literal = '"' + escape(name) + '"' + (i < n - 1 ? "," : "");
            append(sb, literal, 40, false);
            sb.append("// Code ").append(code).append("\n");
        }
        indent(sb, level);
        sb.append("};\n\n");
    }

    private void generateScriptMappingTables(StringBuilder sb, int level) {
        generatePerLanguageMappingTables(
                sb,
                level,
                " scripts: ",
                "SCRIPTS_",
                "LANGUAGE_SCRIPTS",
                "LANGUAGE_SCRIPT",
                mScriptLists,
                mScriptIndex);
    }

    private void generateRegionMappingTables(StringBuilder sb, int level) {
        generatePerLanguageMappingTables(
                sb,
                level,
                ": ",
                "REGIONS_",
                "LANGUAGE_REGIONS",
                "LANGUAGE_REGION",
                mRegionLists,
                mRegion3Index);
    }

    private void generatePerLanguageMappingTables(
            StringBuilder sb,
            int level,
            String commentSeparator,
            String fieldPrefix,
            String multiTableName,
            String singleTableName,
            Map<String, List<String>> perLangItems,
            Map<String, Integer> itemIndex) {
        for (String code : mLanguage3Codes) {
            List<String> sorted = perLangItems.get(code);
            if (sorted != null && sorted.size() > 1) {
                indent(sb, level);
                sb.append("// Language ")
                        .append(code)
                        .append(commentSeparator)
                        .append(Joiner.on(",").join(sorted))
                        .append("\n");

                indent(sb, level);
                sb.append("private static final int[] ")
                        .append(getPerLanguageFieldName(fieldPrefix, code))
                        .append(" = new int[] { ");
                boolean first = true;
                for (String item : sorted) {
                    Integer index = itemIndex.get(item);
                    assert index != null : item;
                    if (first) {
                        first = false;
                    } else {
                        sb.append(",");
                    }
                    sb.append(index);
                }
                sb.append(" };\n");
            }
        }

        sb.append("\n");
        indent(sb, level);
        sb.append("private static final int[][] ")
                .append(multiTableName)
                .append(" = new int[][] {\n");
        int tableIndent = level + 2;
        indent(sb, tableIndent);
        int lineBegin = sb.length();
        for (int i = 0, n = mLanguage3Codes.size(); i < n; i++) {
            String code = mLanguage3Codes.get(i);
            List<String> sorted = perLangItems.get(code);
            if (sorted != null && sorted.size() > 1) {
                sb.append(getPerLanguageFieldName(fieldPrefix, code));
            } else {
                sb.append("null");
            }
            if (i < n - 1) {
                sb.append(", ");
            }
            if (sb.length() - lineBegin > 60) {
                sb.append("\n");
                lineBegin = sb.length();
                if (i < n - 1) {
                    indent(sb, tableIndent);
                }
            }
        }
        sb.append("\n");
        indent(sb, level);
        sb.append("};\n\n");

        indent(sb, level);
        sb.append("private static final int[] ").append(singleTableName).append(" = new int[] {\n");
        int column = 0;
        indent(sb, tableIndent);
        for (int i = 0, n = mLanguage3Codes.size(); i < n; i++) {
            String iso3 = mLanguage3Codes.get(i);
            List<String> sorted = perLangItems.get(iso3);
            int index = -1;
            if (sorted != null && !sorted.isEmpty()) {
                index = itemIndex.get(sorted.get(0));
            }
            append(sb, String.valueOf(index), 3, true);
            if (i < n - 1) {
                sb.append(", ");
            }
            column++;
            if (column == 8) {
                column = 0;
                sb.append("\n");
                if (i < n - 1) {
                    indent(sb, tableIndent);
                }
            }
        }
        sb.append("\n");
        indent(sb, level);
        sb.append("};\n\n");
    }

    private static String getPerLanguageFieldName(String prefix, String languageCode) {
        assert languageCode.length() == 3 : languageCode;
        return prefix + languageCode.toUpperCase(Locale.US);
    }

    private String getDefaultRegionFor(String languageCode) {
        return resolveDefaultRegion(
                languageCode,
                mAssociatedRegions.get(languageCode),
                mSeededDefaultRegions,
                mLanguage3to2,
                mRegion2to3);
    }

    static String resolveDefaultRegion(
            String languageCode,
            Collection<String> regions,
            Map<String, String> seededDefaultRegions,
            Map<String, String> language3to2,
            Map<String, String> region2to3) {
        assert languageCode.length() == 3 : languageCode;

        if (regions.isEmpty()) {
            return null;
        }

        String preferred = languageCode.toUpperCase(Locale.US);
        if (regions.contains(preferred)) {
            // Often the region and language code match when there's a close association
            // between the two
            return preferred;
        }

        // Violated for example for gsw (Swiss German, with regions CHE, FRA, LIE)
        if (regions.size() == 1) {
            return regions.iterator().next();
        }

        if (seededDefaultRegions.containsKey(languageCode)) {
            // Preserve existing baseline defaults so --seed-existing leaves prior tables untouched
            // and remains idempotent across repeat runs.
            String seeded = seededDefaultRegions.get(languageCode);
            return regions.contains(seeded) ? seeded : null;
        }

        String lookupCode = language3to2.getOrDefault(languageCode, languageCode);
        String likelyCountry = ULocale.addLikelySubtags(new ULocale(lookupCode)).getCountry();
        if (likelyCountry != null && !likelyCountry.isEmpty()) {
            String likelyRegion3 =
                    likelyCountry.length() == 2 ? region2to3.get(likelyCountry) : likelyCountry;
            if (likelyRegion3 != null && regions.contains(likelyRegion3)) {
                return likelyRegion3;
            }
        }

        return null;
    }

    private void generateAssertions(StringBuilder sb, int level) {
        indent(sb, level);
        sb.append("static {\n");
        level++;


        indent(sb, level);
        sb.append(
                "// These maps should have been generated programmatically; look for accidental"
                        + " edits\n");
        indent(sb, level);
        sb.append("//noinspection ConstantConditions\n");
        indent(sb, level);
        sb.append("assert ISO_639_2_CODES.length == ").append(mLanguage3Codes.size()).append(";\n");
        indent(sb, level);
        sb.append("//noinspection ConstantConditions\n");
        indent(sb, level);
        sb.append("assert ISO_639_2_NAMES.length == ").append(mLanguage3Codes.size()).append(";\n");
        indent(sb, level);
        sb.append("//noinspection ConstantConditions\n");
        indent(sb, level);
        sb.append("assert ISO_639_2_TO_1.length == ").append(mLanguage3Codes.size()).append(";\n");
        indent(sb, level);
        sb.append("//noinspection ConstantConditions\n");
        indent(sb, level);
        sb.append("assert ISO_639_1_CODES.length == ").append(mLanguage2Codes.size()).append(";\n");
        indent(sb, level);
        sb.append("//noinspection ConstantConditions\n");
        indent(sb, level);
        sb.append("assert ISO_639_1_TO_2.length == ").append(mLanguage2Codes.size()).append(";\n");
        sb.append("\n");
        indent(sb, level);
        sb.append("//noinspection ConstantConditions\n");
        indent(sb, level);
        sb.append("assert ISO_3166_2_CODES.length == ").append(mRegion3Codes.size()).append(";\n");
        indent(sb, level);
        sb.append("//noinspection ConstantConditions\n");
        indent(sb, level);
        sb.append("assert ISO_3166_2_NAMES.length == ").append(mRegion3Codes.size()).append(";\n");
        indent(sb, level);
        sb.append("//noinspection ConstantConditions\n");
        indent(sb, level);
        sb.append("assert ISO_3166_2_TO_1.length == ").append(mRegion3Codes.size()).append(";\n");
        indent(sb, level);
        sb.append("//noinspection ConstantConditions\n");
        indent(sb, level);
        sb.append("assert ISO_3166_1_CODES.length == ").append(mRegion2Codes.size()).append(";\n");
        indent(sb, level);
        sb.append("//noinspection ConstantConditions\n");
        indent(sb, level);
        sb.append("assert ISO_3166_1_TO_2.length == ").append(mRegion2Codes.size()).append(";\n");
        sb.append("\n");
        indent(sb, level);
        sb.append("//noinspection ConstantConditions\n");
        indent(sb, level);
        sb.append("assert LANGUAGE_REGION.length == ").append(mLanguage3Codes.size()).append(";\n");
        indent(sb, level);
        sb.append("//noinspection ConstantConditions\n");
        indent(sb, level);
        sb.append("assert LANGUAGE_REGIONS.length == ")
                .append(mLanguage3Codes.size())
                .append(";\n");
        sb.append("\n");
        indent(sb, level);
        sb.append("//noinspection ConstantConditions\n");
        indent(sb, level);
        sb.append("assert ISO_15924_CODES.length == ").append(mScriptCodes.size()).append(";\n");
        indent(sb, level);
        sb.append("//noinspection ConstantConditions\n");
        indent(sb, level);
        sb.append("assert ISO_15924_NAMES.length == ").append(mScriptCodes.size()).append(";\n");
        indent(sb, level);
        sb.append("//noinspection ConstantConditions\n");
        indent(sb, level);
        sb.append("assert LANGUAGE_SCRIPT.length == ").append(mLanguage3Codes.size()).append(";\n");
        indent(sb, level);
        sb.append("//noinspection ConstantConditions\n");
        indent(sb, level);
        sb.append("assert LANGUAGE_SCRIPTS.length == ")
                .append(mLanguage3Codes.size())
                .append(";\n");

        level--;
        indent(sb, level);
        sb.append("}\n");
    }

    @SuppressWarnings("UnusedDeclaration")
    private String getIso3Language(String iso2Code) {
        assert iso2Code.length() == 3 : iso2Code;
        return mLanguage2to3.get(iso2Code);
    }

    private String getIso2Language(String iso3Code) {
        assert iso3Code.length() == 3 : iso3Code + " was " + iso3Code.length() + " chars";
        return mLanguage3to2.get(iso3Code);
    }

    private String getIso2Region(String iso3Code) {
        assert iso3Code.length() == 3 : iso3Code + " was " + iso3Code.length() + " chars";
        return mRegion3to2.get(iso3Code);
    }

    private void generateLanguageTables(StringBuilder sb, int level) {

        // Format ISO 3 code table
        indent(sb, level);
        sb.append("private static final String[] ISO_639_2_CODES = new String[] {\n");
        int column = 0;
        int tableIndent = level + 2;
        indent(sb, tableIndent);
        for (int i = 0, n = mLanguage3Codes.size(); i < n; i++) {
            String code = mLanguage3Codes.get(i);
            sb.append('"').append(code).append('"');
            if (i < n - 1) {
                sb.append(", ");
            }
            column++;
            if (column == 9) {
                column = 0;
                sb.append("\n");
                if (i < n - 1) {
                    indent(sb, tableIndent);
                }
            }
        }
        sb.append("\n");
        indent(sb, level);
        sb.append("};\n");

        sb.append("\n");

        // ISO 3 language names
        indent(sb, level);
        sb.append("@SuppressWarnings(\"WrongTerminology\")\n");
        indent(sb, level);
        sb.append("private static final String[] ISO_639_2_NAMES = new String[] {\n");
        for (int i = 0, n = mLanguage3Codes.size(); i < n; i++) {
            String code = mLanguage3Codes.get(i);
            String name = mLanguageName.get(code);
            assert name != null : code;
            indent(sb, tableIndent);
            String literal = '"' + escape(name) + '"' + (i < n -1 ? "," : "");
            append(sb, literal, 40, false);
            sb.append("// Code ").append(code);
            String iso2 = getIso2Language(code);
            if (iso2 != null) {
                sb.append("/").append(iso2);
            }
            sb.append("\n");
        }
        indent(sb, level);
        sb.append("};\n");

        sb.append("\n");

        // Format ISO 2 code table
        indent(sb, level);
        sb.append("private static final String[] ISO_639_1_CODES = new String[] {\n");
        column = 0;
        indent(sb, tableIndent);

        for (int i = 0, n = mLanguage2Codes.size(); i < n; i++) {
            String code = mLanguage2Codes.get(i);
            sb.append('"').append(code).append('"');
            if (i < n - 1) {
                sb.append(", ");
            }
            column++;
            if (column == 11) {
                column = 0;
                sb.append("\n");
                if (i < n - 1) {
                    indent(sb, tableIndent);
                }
            }
        }

        sb.append("\n");
        indent(sb, level);
        sb.append("};\n");
        sb.append("\n");

        // Format iso2 to iso3 mapping table
        indent(sb, level);
        sb.append("// Each element corresponds to an ISO 639-1 code, and contains the index\n");
        indent(sb, level);
        sb.append("// for the corresponding ISO 639-2 code\n");
        indent(sb, level);
        sb.append("private static final int[] ISO_639_1_TO_2 = new int[] {\n");
        column = 0;
        indent(sb, tableIndent);
        for (int i = 0, n = mLanguage2Codes.size(); i < n; i++) {
            String iso2 = mLanguage2Codes.get(i);
            String iso3 = mLanguage2to3.get(iso2);
            int index = mLanguage3Index.get(iso3);
            append(sb, String.valueOf(index), 3, true);
            if (i < n - 1) {
                sb.append(", ");
            }
            column++;
            if (column == 11) {
                column = 0;
                sb.append("\n");
                if (i < n - 1) {
                    indent(sb, tableIndent);
                }
            }
        }
        sb.append("\n");
        indent(sb, level);
        sb.append("};\n");

        sb.append("\n");

        // Format iso3 to iso2 mapping table
        indent(sb, level);
        sb.append("// Each element corresponds to an ISO 639-2 code, and contains the index\n");
        indent(sb, level);
        sb.append("// for the corresponding ISO 639-1 code, or -1 if not represented\n");
        indent(sb, level);
        sb.append("private static final int[] ISO_639_2_TO_1 = new int[] {\n");
        column = 0;
        indent(sb, tableIndent);
        for (int i = 0, n = mLanguage3Codes.size(); i < n; i++) {
            String iso3 = mLanguage3Codes.get(i);
            int index = -1;
            String iso2 = mLanguage3to2.get(iso3);
            if (iso2 != null) {
                index = mLanguage2Index.get(iso2);
            }
            append(sb, String.valueOf(index), 3, true);
            if (i < n - 1) {
                sb.append(", ");
            }
            column++;
            if (column == 11) {
                column = 0;
                sb.append("\n");
                if (i < n - 1) {
                    indent(sb, tableIndent);
                }
            }
        }
        sb.append("\n");
        indent(sb, level);
        sb.append("};\n");
    }

    private void generateRegionTables(StringBuilder sb, int level) {
        // Format ISO 3 code table
        indent(sb, level);
        sb.append("private static final String[] ISO_3166_2_CODES = new String[] {\n");
        int column = 0;
        int tableIndent = level + 2;
        indent(sb, tableIndent);
        for (int i = 0, n = mRegion3Codes.size(); i < n; i++) {
            String code = mRegion3Codes.get(i);
            sb.append('"').append(code).append('"');
            if (i < n - 1) {
                sb.append(", ");
            }
            column++;
            if (column == 9) {
                column = 0;
                sb.append("\n");
                if (i < n - 1) {
                    indent(sb, tableIndent);
                }
            }
        }
        sb.append("\n");
        indent(sb, level);
        sb.append("};\n");

        sb.append("\n");

        // ISO 3 language names
        indent(sb, level);
        sb.append("private static final String[] ISO_3166_2_NAMES = new String[] {\n");
        for (int i = 0, n = mRegion3Codes.size(); i < n; i++) {
            String code = mRegion3Codes.get(i);
            String name = mRegionName.get(code);
            assert name != null : code;
            indent(sb, tableIndent);
            String literal = '"' + escape(name) + '"' + (i < n -1 ? "," : "");
            append(sb, literal, 40, false);
            sb.append("// Code ").append(code);
            String iso2 = getIso2Region(code);
            if (iso2 != null) {
                sb.append("/").append(iso2);
            }

            sb.append("\n");
        }
        indent(sb, level);
        sb.append("};\n");

        sb.append("\n");

        // Format ISO 2 code table
        indent(sb, level);
        sb.append("private static final String[] ISO_3166_1_CODES = new String[] {\n");
        column = 0;
        indent(sb, tableIndent);

        for (int i = 0, n = mRegion2Codes.size(); i < n; i++) {
            String code = mRegion2Codes.get(i);
            sb.append('"').append(code).append('"');
            if (i < n - 1) {
                sb.append(", ");
            }
            column++;
            if (column == 11) {
                column = 0;
                sb.append("\n");
                if (i < n - 1) {
                    indent(sb, tableIndent);
                }
            }
        }
        sb.append("\n");
        indent(sb, level);
        sb.append("};\n");
        sb.append("\n");

        // Format iso2 to iso3 mapping table
        indent(sb, level);
        sb.append("// Each element corresponds to an ISO2 code, and contains the index\n");
        indent(sb, level);
        sb.append("// for the corresponding ISO3 code\n");
        indent(sb, level);
        sb.append("private static final int[] ISO_3166_1_TO_2 = new int[] {\n");
        column = 0;
        indent(sb, tableIndent);
        for (int i = 0, n = mRegion2Codes.size(); i < n; i++) {
            String iso2 = mRegion2Codes.get(i);
            String iso3 = mRegion2to3.get(iso2);
            assert iso3 != null;
            int index = mRegion3Index.get(iso3);
            append(sb, String.valueOf(index), 3, true);
            if (i < n - 1) {
                sb.append(", ");
            }
            column++;
            if (column == 11) {
                column = 0;
                sb.append("\n");
                if (i < n - 1) {
                    indent(sb, tableIndent);
                }
            }
        }
        sb.append("\n");
        indent(sb, level);
        sb.append("};\n");

        sb.append("\n");

        // Format iso3 to iso2 mapping table
        indent(sb, level);
        sb.append("// Each element corresponds to an ISO3 code, and contains the index\n");
        indent(sb, level);
        sb.append("// for the corresponding ISO2 code, or -1 if not represented\n");
        indent(sb, level);
        sb.append("private static final int[] ISO_3166_2_TO_1 = new int[] {\n");
        column = 0;
        indent(sb, tableIndent);
        for (int i = 0, n = mRegion3Codes.size(); i < n; i++) {
            String iso3 = mRegion3Codes.get(i);
            int index = -1;
            String iso2 = mRegion3to2.get(iso3);
            if (iso2 != null) {
                index = mRegion2Index.get(iso2);
            }
            append(sb, String.valueOf(index), 3, true);
            if (i < n - 1) {
                sb.append(", ");
            }
            column++;
            if (column == 11) {
                column = 0;
                sb.append("\n");
                if (i < n - 1) {
                    indent(sb, tableIndent);
                }
            }
        }
        sb.append("\n");
        indent(sb, level);
        sb.append("};\n");
    }

    private static void append(StringBuilder sb, String string, int width, boolean rhs) {
        if (!rhs) {
            sb.append(string);
        }
        sb.append(" ".repeat(Math.max(0, width - string.length())));
        if (rhs) {
            sb.append(string);
        }
    }

    private static void indent(StringBuilder sb, int level) {
        sb.append("    ".repeat(Math.max(0, level)));
    }

    private static String escape(String s) {
        for (int i = 0, n = s.length(); i < n; i++) {
            char c = s.charAt(i);
            if (c >= 128) {
                StringBuilder sb = new StringBuilder();
                for (int j = 0, m = s.length(); j < m; j++) {
                    char d = s.charAt(j);
                    if (d < 128 || !ESCAPE_UNICODE) {
                        sb.append(d);
                    }
                    else {
                        sb.append('\\');
                        sb.append('u');
                        sb.append(String.format("%04x", (int) d));
                    }
                }
                return sb.toString();
            }
        }
        return s;
    }


    private static <T extends Comparable<? super T>> List<T> sorted(Collection<T> list) {
        List<T> sorted = Lists.newArrayList(list);
        Collections.sort(sorted);
        return sorted;
    }
}
