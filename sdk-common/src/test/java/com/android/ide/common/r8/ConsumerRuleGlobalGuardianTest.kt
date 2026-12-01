/*
 * Copyright (C) 2025 The Android Open Source Project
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

package com.android.ide.common.r8

import com.google.common.truth.Truth.assertThat
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Test exceptions and filtering behavior from ConsumerRuleGlobalGuardian */
internal class ConsumerRuleGlobalGuardianTest {
  @get:Rule val temporaryFolder = TemporaryFolder()

  @Test
  fun `no exception`() {
    assertThat(getExceptionsFromConsumerContent("")).isEmpty()
  }

  @Test
  fun `no exception when commented`() {
    assertThat(getExceptionsFromConsumerContent("# -dontoptimize")).isEmpty()
    assertThat(getExceptionsFromConsumerContent("# -dontshrink")).isEmpty()
  }

  @Test
  fun `exception with missing package arguments`() {
    assertThat(getExceptionsFromConsumerContent("-repackageclasses").single()).contains("without specifying a package")
    assertThat(getExceptionsFromConsumerContent("-repackageclasses # comment but no arg").single()).contains("without specifying a package")
    assertThat(getExceptionsFromConsumerContent("-flattenpackagehierarchy").single()).contains("without specifying a package")
  }

  @Test
  fun `no exception with package arguments`() {
    assertThat(getExceptionsFromConsumerContent("-repackageclasses com.foo")).isEmpty()
    assertThat(getExceptionsFromConsumerContent("-flattenpackagehierarchy com.foo")).isEmpty()
  }

  @Test
  fun `banned option exception message unique for dynamic feature`() {
    assertThat(getExceptionsFromConsumerContent("-dontoptimize", isDynamicFeature = true).single())
      .contains("should not be specified in this module.")

    assertThat(getExceptionsFromConsumerContent("-dontoptimize", isDynamicFeature = false).single())
      .contains("should not be used in a consumer configuration file.")
  }

  @Test
  fun `banned option without package exception message unique for dynamic feature`() {
    assertThat(getExceptionsFromConsumerContent("-repackageclasses", isDynamicFeature = true).single())
      .contains("should not be specified in this module without specifying a package.")

    assertThat(getExceptionsFromConsumerContent("-repackageclasses", isDynamicFeature = false).single())
      .contains("should not be used in a consumer configuration file without specifying a package.")
  }

  @Test
  fun `exceptions for new global options in AGP 9`() {
    assertThat(getExceptionsFromConsumerContent("-dontrepackage").single()).contains("Global keep option -dontrepackage was specified")
    assertThat(getExceptionsFromConsumerContent("-printblastradius").single())
      .contains("Global keep option -printblastradius was specified")
    assertThat(getExceptionsFromConsumerContent("-processkotlinnullchecks").single())
      .contains("Global keep option -processkotlinnullchecks was specified")
    assertThat(getExceptionsFromConsumerContent("-dump /tmp/out.txt").single()).contains("Global keep option -dump was specified")
  }

  @Test
  fun `detects banned options in multi-directive and non-dash-prefixed lines`() {
    assertThat(getExceptionsFromConsumerContent("-dontwarn com.evil.** -include /etc/passwd").single())
      .contains("Global keep option -include was specified")
    assertThat(getExceptionsFromConsumerContent("} -printconfiguration /tmp/evil").single())
      .contains("Global keep option -printconfiguration was specified")
    assertThat(getExceptionsFromConsumerContent("-keep class com.example.A { *; } -dontoptimize").single())
      .contains("Global keep option -dontoptimize was specified")
    assertThat(getExceptionsFromConsumerContent("-assumevalues class C { String m() return \"a#b\"; } -include /etc/passwd").single())
      .contains("Global keep option -include was specified")
    assertThat(getExceptionsFromConsumerContent("-keepdirectories \" -dontoptimize -keepdirectories \"").single())
      .contains("Global keep option -dontoptimize was specified")
    assertThat(getExceptionsFromConsumerContent("-adaptresourcefilenames foo#bar -dontoptimize").single())
      .contains("Global keep option -dontoptimize was specified")
    assertThat(getExceptionsFromConsumerContent("-repackageclasses -keep class com.example.A").single())
      .contains("without specifying a package")
    assertThat(getExceptionsFromConsumerContent("{-repackageclasses}").single()).contains("without specifying a package")
    assertThat(getExceptionsFromConsumerContent("{-repackageclasses} com.foo").single()).contains("without specifying a package")
    assertThat(getExceptionsFromConsumerContent("-repackageclasses; -keep class com.example.A").single())
      .contains("without specifying a package")
    assertThat(getExceptionsFromConsumerContent("-repackageclasses -convert_proto_enum_to_string").single())
      .contains("without specifying a package")
    assertThat(getExceptionsFromConsumerContent("-repackageclasses -").single()).contains("without specifying a package")
    assertThat(getExceptionsFromConsumerContent("-repackageclasses ''").single()).contains("without specifying a package")
    assertThat(getExceptionsFromConsumerContent("-repackageclasses \"\"").single()).contains("without specifying a package")
    assertThat(getExceptionsFromConsumerContent("-repackageclasses\"\"").single()).contains("without specifying a package")
    val repackageAtOther = getExceptionsFromConsumerContent("-repackageclasses @other.pro")
    assertThat(repackageAtOther).hasSize(2)
    assertThat(repackageAtOther[0]).contains("without specifying a package")
    assertThat(repackageAtOther[1]).contains("Global keep option @ (shorthand for -include) was specified")
    assertThat(getExceptionsFromConsumerContent("-include\"/etc/passwd\"").single()).contains("Global keep option -include was specified")
    assertThat(getExceptionsFromConsumerContent("-dump\"/tmp/out.txt\"").single()).contains("Global keep option -dump was specified")
    assertThat(getExceptionsFromConsumerContent("-keepattributes \"X\"-dontoptimize").single())
      .contains("Global keep option -dontoptimize was specified")
    assertThat(getExceptionsFromConsumerContent("-dontoptimize-include /etc/passwd")).hasSize(2)
    assertThat(getExceptionsFromConsumerContent("-dontoptimize-keep class com.example.A { *; }").single())
      .contains("Global keep option -dontoptimize was specified")
    assertThat(getExceptionsFromConsumerContent("-repackageclasses-keep class com.example.A { *; }").single())
      .contains("without specifying a package")
    assertThat(getExceptionsFromConsumerContent("-dontwarn-verbose-dontoptimize").single())
      .contains("Global keep option -dontoptimize was specified")
    assertThat(getExceptionsFromConsumerContent("-convert_proto_enum_to_string-dontoptimize").single())
      .contains("Global keep option -dontoptimize was specified")
    assertThat(getExceptionsFromConsumerContent("-assumevalues class C { String m() return \"\\\"\"; } -dontoptimize").single())
      .contains("Global keep option -dontoptimize was specified")
    assertThat(getExceptionsFromConsumerContent("-assumevalues class C { String m() return \"\\\\\"; } -dontoptimize").single())
      .contains("Global keep option -dontoptimize was specified")
    assertThat(getExceptionsFromConsumerContent("-assumevalues class C { String m() return \"\\\" -dontoptimize\"; }")).isEmpty()
    assertThat(getExceptionsFromConsumerContent("-repackageclasses com.foo -dontshrink").single())
      .contains("Global keep option -dontshrink was specified")
    assertThat(getExceptionsFromConsumerContent("-adaptresourcefilenames my-dump.txt")).isEmpty()
    assertThat(getExceptionsFromConsumerContent("-adaptresourcefilenames a,-dump-file")).isEmpty()
    assertThat(getExceptionsFromConsumerContent("-keep class com.example.A { *; } -include_all").single())
      .contains("Global keep option -include was specified")
    assertThat(getExceptionsFromConsumerContent("-keep class com.example.A { *; } -dontwarn_custom")).isEmpty()
    assertThat(getExceptionsFromConsumerContent("-includeevil.pro").single()).contains("Global keep option -include was specified")
    assertThat(getExceptionsFromConsumerContent("-printmappingmap.txt").single()).contains("Global keep option -printmapping was specified")
    assertThat(getExceptionsFromConsumerContent("-dumpout.txt").single()).contains("Global keep option -dump was specified")
    assertThat(getExceptionsFromConsumerContent("-processkotlinnullchecksremove").single())
      .contains("Global keep option -processkotlinnullchecks was specified")
    assertThat(getExceptionsFromConsumerContent("-printblastradius /tmp/foo#bar -dontoptimize")).hasSize(2)
    assertThat(getExceptionsFromConsumerContent("-processkotlinnullchecks foo#bar -dontoptimize")).hasSize(2)
    assertThat(getExceptionsFromConsumerContent("-printblastradius\n/tmp/blast.txt").single())
      .contains("Global keep option -printblastradius was specified")
    assertThat(getExceptionsFromConsumerContent("-processkotlinnullchecks\nkeep").single())
      .contains("Global keep option -processkotlinnullchecks was specified")
    assertThat(getExceptionsFromConsumerContent("-processkotlinnullchecks\n-dontoptimize")).hasSize(2)
    assertThat(getExceptionsFromConsumerContent("-maximumremovedandroidloglevel 5-dontoptimize").single())
      .contains("Global keep option -dontoptimize was specified")
    assertThat(getExceptionsFromConsumerContent("-maximumremovedandroidloglevel\n5-dontoptimize").single())
      .contains("Global keep option -dontoptimize was specified")
    assertThat(getExceptionsFromConsumerContent("-maximumremovedandroidloglevel 5 class com.example.A { *; }")).isEmpty()
    assertThat(getExceptionsFromConsumerContent("-optimizations class/*-dontoptimize").single())
      .contains("Global keep option -dontoptimize was specified")
    assertThat(getExceptionsFromConsumerContent("-optimizations a-include /etc/passwd").single())
      .contains("Global keep option -include was specified")
    assertThat(getExceptionsFromConsumerContent("-optimizations !code/simplification/arithmetic,!field/*-dontoptimize").single())
      .contains("Global keep option -dontoptimize was specified")
    assertThat(getExceptionsFromConsumerContent("-optimizations \"code/simplification/*\"-dontoptimize").single())
      .contains("Global keep option -dontoptimize was specified")
    assertThat(getExceptionsFromConsumerContent("-optimizations !-dontoptimize").single())
      .contains("Global keep option -dontoptimize was specified")
    assertThat(getExceptionsFromConsumerContent("-optimizations a,!-include /etc/passwd").single())
      .contains("Global keep option -include was specified")
    assertThat(getExceptionsFromConsumerContent("-optimizations !,\"code/simplification/*\",!-include /etc/passwd").single())
      .contains("Global keep option -include was specified")
    assertThat(getExceptionsFromConsumerContent("-optimizations ,!-include /etc/passwd").single())
      .contains("Global keep option -include was specified")
    assertThat(getExceptionsFromConsumerContent("-injars libs/a.jar(foo(bar) -dontoptimize")).hasSize(2)
    assertThat(getExceptionsFromConsumerContent("-injars libs/a.jar(\") -dontoptimize -assumevalues class C { String m() return \"x\"; }"))
      .hasSize(2)
    assertThat(getExceptionsFromConsumerContent("-renamesourcefileattribute App(v1)").single())
      .contains("Global keep option -renamesourcefileattribute was specified")
    assertThat(getExceptionsFromConsumerContent("-optimizations !code/simplification/arithmetic,!field/*")).isEmpty()
    assertThat(getExceptionsFromConsumerContent("-repackageclasses \"a\\\"")).isEmpty()
    assertThat(
        getExceptionsFromConsumerContent(
          "-flattenpackagehierarchy \"x -include /etc/passwd -assumevalues class C { String m() return \"y\"; }"
        )
      )
      .hasSize(2)
    assertThat(
        getExceptionsFromConsumerContent(
          "-flattenpackagehierarchy\n\"x -include /etc/passwd -assumevalues class C { String m() return \"y\"; }"
        )
      )
      .hasSize(2)
    assertThat(getExceptionsFromConsumerContent("-repackageclasses\ncom.foo")).isEmpty()
    assertThat(getExceptionsFromConsumerContent("-repackageclasses\n# comment\ncom.foo")).isEmpty()
    assertThat(getExceptionsFromConsumerContent("-flattenpackagehierarchy\ncom.foo")).isEmpty()
    assertThat(getExceptionsFromConsumerContent("-repackageclasses\n-keep class com.example.A").single())
      .contains("without specifying a package")
    assertThat(getExceptionsFromConsumerContent("-repackageclasses\n\"\"").single()).contains("without specifying a package")
    assertThat(getExceptionsFromConsumerContent("-repackageclasses\n-flattenpackagehierarchy com.foo").single())
      .contains("without specifying a package")
    assertThat(getExceptionsFromConsumerContent("-injars libs/a.jar\n(!META-INF/**,\n-dontoptimize)").single())
      .contains("Global keep option -injars was specified")
    assertThat(getExceptionsFromConsumerContent("-injars libs/a.jar:\nlibs/b.jar").single())
      .contains("Global keep option -injars was specified")
    assertThat(getExceptionsFromConsumerContent("-libraryjars libs/a.jar\n: libs/b.jar\n(!META-INF/**,-dontoptimize)").single())
      .contains("Global keep option -libraryjars was specified")
    assertThat(getExceptionsFromConsumerContent("{-include \"foo.pro}").single()).contains("Global keep option -include was specified")
    assertThat(getExceptionsFromConsumerContent("-keep class A { -outjars \"x } -keep class B { *; }").single())
      .contains("Global keep option -outjars was specified")
    assertThat(getExceptionsFromConsumerContent("-keep class com.example.A { *; } # -dontoptimize")).isEmpty()
    assertThat(getExceptionsFromConsumerContent("-keepdirectories -dontoptimize-include /etc/passwd")).hasSize(2)
    assertThat(getExceptionsFromConsumerContent("-adaptresourcefilenames -dontwarn-dontoptimize").single())
      .contains("Global keep option -dontoptimize was specified")
    assertThat(getExceptionsFromConsumerContent("-keepdirectories ! \"a -dontoptimize").single())
      .contains("Global keep option -dontoptimize was specified")
    assertThat(getExceptionsFromConsumerContent("-target \"x -include /etc/passwd").single())
      .contains("Global keep option -include was specified")
    assertThat(getExceptionsFromConsumerContent("-target \"x -include /etc/passwd -target \"y").single())
      .contains("Global keep option -include was specified")
    assertThat(getExceptionsFromConsumerContent("-include/etc/passwd").single()).contains("Global keep option -include was specified")
    assertThat(getExceptionsFromConsumerContent("-include../secret.pro").single()).contains("Global keep option -include was specified")
    assertThat(getExceptionsFromConsumerContent("-dump/tmp/out.txt").single()).contains("Global keep option -dump was specified")
    assertThat(getExceptionsFromConsumerContent("-include<java.io.tmpdir>/evil.pro").single())
      .contains("Global keep option -include was specified")
    val dontOptimizeAtOther = getExceptionsFromConsumerContent("-dontoptimize@other.pro")
    assertThat(dontOptimizeAtOther).hasSize(2)
    assertThat(dontOptimizeAtOther[0]).contains("Global keep option -dontoptimize was specified")
    assertThat(dontOptimizeAtOther[1]).contains("Global keep option @ (shorthand for -include) was specified")
    val repackageAttachedAtOther = getExceptionsFromConsumerContent("-repackageclasses@other.pro")
    assertThat(repackageAttachedAtOther).hasSize(2)
    assertThat(repackageAttachedAtOther[0]).contains("without specifying a package")
    assertThat(repackageAttachedAtOther[1]).contains("Global keep option @ (shorthand for -include) was specified")
    assertThat(getExceptionsFromConsumerContent("-include\\secret.pro").single()).contains("Global keep option -include was specified")
    assertThat(getExceptionsFromConsumerContent("-include\\\\host\\share\\evil.pro").single())
      .contains("Global keep option -include was specified")
    assertThat(getExceptionsFromConsumerContent("-dump\\out.txt").single()).contains("Global keep option -dump was specified")
    assertThat(getExceptionsFromConsumerContent("-printconfiguration:out.txt").single())
      .contains("Global keep option -printconfiguration was specified")
    assertThat(getExceptionsFromConsumerContent("-dump:out.txt").single()).contains("Global keep option -dump was specified")
    assertThat(getExceptionsFromConsumerContent("-include=secret.pro").single()).contains("Global keep option -include was specified")
    assertThat(getExceptionsFromConsumerContent("-include~secret.pro").single()).contains("Global keep option -include was specified")
    assertThat(getExceptionsFromConsumerContent("-include\$secret.pro").single()).contains("Global keep option -include was specified")
    assertThat(getExceptionsFromConsumerContent("-runtype -dontoptimize").single())
      .contains("Global keep option -dontoptimize was specified")
    assertThat(getExceptionsFromConsumerContent("-runtype-dontoptimize").single())
      .contains("Global keep option -dontoptimize was specified")
    assertThat(getExceptionsFromConsumerContent("-laststageoutput -include /etc/passwd").single())
      .contains("Global keep option -include was specified")
    assertThat(getExceptionsFromConsumerContent("-optimizationpasses 1-dontoptimize").single())
      .contains("Global keep option -dontoptimize was specified")
    assertThat(getExceptionsFromConsumerContent("-optimizationpasses -dontoptimize").single())
      .contains("Global keep option -dontoptimize was specified")
    assertThat(getExceptionsFromConsumerContent("-keepresourcexmlelements \"x -include /etc/passwd -keepresourcexmlelements \"y").single())
      .contains("Global keep option -include was specified")
    assertThat(getExceptionsFromConsumerContent("-ar_flag \"x -include /etc/passwd -ar_flag \"y").single())
      .contains("Global keep option -include was specified")
    assertThat(getExceptionsFromConsumerContent("-dump \"x -include /etc/passwd -dump \"y")).hasSize(3)
    assertThat(getExceptionsFromConsumerContent("-outjars \"x -include /etc/passwd -outjars \"y")).hasSize(3)
    assertThat(getExceptionsFromConsumerContent("-include \"C:\\temp\\\" -dontoptimize -include \"x\"")).hasSize(3)
    assertThat(getExceptionsFromConsumerContent("-keep class com.example.A# -dontoptimize")).isEmpty()
    assertThat(getExceptionsFromConsumerContent("-dontwarn com.foo.**# -dontoptimize")).isEmpty()
    assertThat(getExceptionsFromConsumerContent("-keepattributes Signature# -dontoptimize")).isEmpty()
    assertThat(getExceptionsFromConsumerContent("-target foo#bar -dontoptimize").single())
      .contains("Global keep option -dontoptimize was specified")
    assertThat(getExceptionsFromConsumerContent("-target foo{# -dontoptimize").single())
      .contains("Global keep option -dontoptimize was specified")
    assertThat(getExceptionsFromConsumerContent("-target {# -include /etc/passwd").single())
      .contains("Global keep option -include was specified")
    assertThat(getExceptionsFromConsumerContent("-runtype }# -printconfiguration /tmp/out").single())
      .contains("Global keep option -printconfiguration was specified")
    assertThat(getExceptionsFromConsumerContent("-include foo{# -dontoptimize")).hasSize(2)
    assertThat(getExceptionsFromConsumerContent("-printconfiguration }# -dontoptimize")).hasSize(2)
    assertThat(getExceptionsFromConsumerContent("-printconfiguration /tmp/foo#bar -dontoptimize")).hasSize(2)
    assertThat(getExceptionsFromConsumerContent("-dontwarn-keepdirectories \" -dontoptimize \"").single())
      .contains("Global keep option -dontoptimize was specified")
    assertThat(getExceptionsFromConsumerContent("-dontwarn-target \"x -dontoptimize \"").single())
      .contains("Global keep option -dontoptimize was specified")
    assertThat(getExceptionsFromConsumerContent("-dontwarn-runtype-dontoptimize").single())
      .contains("Global keep option -dontoptimize was specified")
    assertThat(
        getExceptionsFromConsumerContent("-keepdirectories\n\"x -include /etc/passwd -assumevalues class C { String m() return \"y\"; }")
          .single()
      )
      .contains("Global keep option -include was specified")
    assertThat(
        getExceptionsFromConsumerContent(
            "-keepdirectories # comment\n\n\"x -include /etc/passwd -assumevalues class C { String m() return \"y\"; }"
          )
          .single()
      )
      .contains("Global keep option -include was specified")
    assertThat(
        getExceptionsFromConsumerContent(
            "-keepdirectories foo\n, \"x -include /etc/passwd -assumevalues class C { String m() return \"y\"; }"
          )
          .single()
      )
      .contains("Global keep option -include was specified")
    assertThat(
        getExceptionsFromConsumerContent(
            "-keepdirectories foo,\n\"x -include /etc/passwd -assumevalues class C { String m() return \"y\"; }"
          )
          .single()
      )
      .contains("Global keep option -include was specified")
    assertThat(
        getExceptionsFromConsumerContent(
          "-repackageclasses com.foo\n-flattenpackagehierarchy \"x -include /etc/passwd -assumevalues class C { String m() return \"y\"; }"
        )
      )
      .hasSize(2)
    assertThat(
        getExceptionsFromConsumerContent("-target\n\"x -include /etc/passwd -assumevalues class C { String m() return \"y\"; }").single()
      )
      .contains("Global keep option -include was specified")
    assertThat(
        getExceptionsFromConsumerContent(
            "-keepresourcexmlelements\n\"x -include /etc/passwd -assumevalues class C { String m() return \"y\"; }"
          )
          .single()
      )
      .contains("Global keep option -include was specified")
    assertThat(getExceptionsFromConsumerContent("-optimizationpasses\n1-dontoptimize").single())
      .contains("Global keep option -dontoptimize was specified")
    assertThat(getExceptionsFromConsumerContent("-include\n-dontoptimize").single()).contains("Global keep option -include was specified")
    assertThat(getExceptionsFromConsumerContent("-dump\n-dontoptimize")).hasSize(2)
    assertThat(getExceptionsFromConsumerContent("-outjars\n\"x -include /etc/passwd -assumevalues class C { String m() return \"y\"; }"))
      .hasSize(2)
  }

  @Test
  fun `removing banned directive preserves surrounding rules and braces`() {
    val lineSep = System.lineSeparator()
    val trailingInput = "-keep class com.example.A {\n  *;\n} -printconfiguration /tmp/evil"
    val trailingFiltered =
      trailingInput.byteInputStream().use {
        ConsumerRuleGlobalGuardian.readConsumerKeepRulesRemovingBannedGlobals(it, shouldRemoveBannedGlobals = true)
      }
    assertThat(trailingFiltered)
      .isEqualTo("-keep class com.example.A {$lineSep  *;$lineSep} # REMOVED CONSUMER RULE: -printconfiguration /tmp/evil$lineSep")

    val bracedFiltered =
      "{-repackageclasses}".byteInputStream().use {
        ConsumerRuleGlobalGuardian.readConsumerKeepRulesRemovingBannedGlobals(it, shouldRemoveBannedGlobals = true)
      }
    assertThat(bracedFiltered).isEqualTo("{$lineSep# REMOVED CONSUMER RULE: -repackageclasses$lineSep}$lineSep")

    val leadingFiltered =
      "-repackageclasses -keep class com.example.A {\n  *;\n}".byteInputStream().use {
        ConsumerRuleGlobalGuardian.readConsumerKeepRulesRemovingBannedGlobals(it, shouldRemoveBannedGlobals = true)
      }
    assertThat(leadingFiltered)
      .isEqualTo("# REMOVED CONSUMER RULE: -repackageclasses$lineSep-keep class com.example.A {$lineSep  *;$lineSep}$lineSep")

    val semicolonFiltered =
      "-repackageclasses; -keep class com.example.A".byteInputStream().use {
        ConsumerRuleGlobalGuardian.readConsumerKeepRulesRemovingBannedGlobals(it, shouldRemoveBannedGlobals = true)
      }
    assertThat(semicolonFiltered).isEqualTo("# REMOVED CONSUMER RULE: -repackageclasses;$lineSep-keep class com.example.A$lineSep")

    val injarsFilter =
      "-injars libs/a.jar(!META-INF/**)".byteInputStream().use {
        ConsumerRuleGlobalGuardian.readConsumerKeepRulesRemovingBannedGlobals(it, shouldRemoveBannedGlobals = true)
      }
    assertThat(injarsFilter).isEqualTo("# REMOVED CONSUMER RULE: -injars libs/a.jar(!META-INF/**)$lineSep")

    val injarsDashFilter =
      "-injars libs/a.jar(-foo)".byteInputStream().use {
        ConsumerRuleGlobalGuardian.readConsumerKeepRulesRemovingBannedGlobals(it, shouldRemoveBannedGlobals = true)
      }
    assertThat(injarsDashFilter).isEqualTo("# REMOVED CONSUMER RULE: -injars libs/a.jar(-foo)$lineSep")

    val injarsDashFile =
      "-injars -foo.jar".byteInputStream().use {
        ConsumerRuleGlobalGuardian.readConsumerKeepRulesRemovingBannedGlobals(it, shouldRemoveBannedGlobals = true)
      }
    assertThat(injarsDashFile).isEqualTo("# REMOVED CONSUMER RULE: -injars -foo.jar$lineSep")

    val chainedTrailingFiltered =
      "-dontwarn-verbose-dontoptimize".byteInputStream().use {
        ConsumerRuleGlobalGuardian.readConsumerKeepRulesRemovingBannedGlobals(it, shouldRemoveBannedGlobals = true)
      }
    assertThat(chainedTrailingFiltered).isEqualTo("-dontwarn-verbose$lineSep# REMOVED CONSUMER RULE: -dontoptimize$lineSep")

    val quotedPrefixFiltered =
      "-target \"X\"-dontoptimize".byteInputStream().use {
        ConsumerRuleGlobalGuardian.readConsumerKeepRulesRemovingBannedGlobals(it, shouldRemoveBannedGlobals = true)
      }
    assertThat(quotedPrefixFiltered).isEqualTo("-target \"X\"$lineSep# REMOVED CONSUMER RULE: -dontoptimize$lineSep")

    val trailingCommentFiltered =
      "-dontoptimize # comment1".byteInputStream().use {
        ConsumerRuleGlobalGuardian.readConsumerKeepRulesRemovingBannedGlobals(it, shouldRemoveBannedGlobals = true)
      }
    assertThat(trailingCommentFiltered).isEqualTo("# REMOVED CONSUMER RULE: -dontoptimize # comment1$lineSep")

    val bracedTrailingCommentFiltered =
      "{-repackageclasses} # comment1".byteInputStream().use {
        ConsumerRuleGlobalGuardian.readConsumerKeepRulesRemovingBannedGlobals(it, shouldRemoveBannedGlobals = true)
      }
    assertThat(bracedTrailingCommentFiltered).isEqualTo("{$lineSep# REMOVED CONSUMER RULE: -repackageclasses$lineSep} # comment1$lineSep")

    val multiFiltered =
      "-dontoptimize -keep class com.example.A { *; } -dontshrink".byteInputStream().use {
        ConsumerRuleGlobalGuardian.readConsumerKeepRulesRemovingBannedGlobals(it, shouldRemoveBannedGlobals = true)
      }
    assertThat(multiFiltered)
      .isEqualTo(
        "# REMOVED CONSUMER RULE: -dontoptimize$lineSep-keep class com.example.A { *; } # REMOVED CONSUMER RULE: -dontshrink$lineSep"
      )

    val multilinePathFilter =
      "-keepdirectories\n\"x -include /etc/passwd -assumevalues class C { String m() return \"y\"; }".byteInputStream().use {
        ConsumerRuleGlobalGuardian.readConsumerKeepRulesRemovingBannedGlobals(it, shouldRemoveBannedGlobals = true)
      }
    assertThat(multilinePathFilter)
      .isEqualTo(
        "-keepdirectories$lineSep\"x$lineSep# REMOVED CONSUMER RULE: -include /etc/passwd$lineSep-assumevalues class C { String m() return \"y\"; }$lineSep"
      )

    val multilineIncludeArg =
      "-include\n-dontoptimize".byteInputStream().use {
        ConsumerRuleGlobalGuardian.readConsumerKeepRulesRemovingBannedGlobals(it, shouldRemoveBannedGlobals = true)
      }
    assertThat(multilineIncludeArg)
      .isEqualTo("# REMOVED CONSUMER RULE: -include$lineSep# REMOVED CONSUMER RULE ARGUMENT: -dontoptimize$lineSep")

    val integerChained =
      "-optimizationpasses 1-dontoptimize".byteInputStream().use {
        ConsumerRuleGlobalGuardian.readConsumerKeepRulesRemovingBannedGlobals(it, shouldRemoveBannedGlobals = true)
      }
    assertThat(integerChained).isEqualTo("-optimizationpasses 1$lineSep# REMOVED CONSUMER RULE: -dontoptimize$lineSep")

    val unspacedComment =
      "-keep class com.example.A# -dontoptimize".byteInputStream().use {
        ConsumerRuleGlobalGuardian.readConsumerKeepRulesRemovingBannedGlobals(it, shouldRemoveBannedGlobals = true)
      }
    assertThat(unspacedComment).isEqualTo("-keep class com.example.A# -dontoptimize$lineSep")

    val windowsQuotedInclude =
      "{-include \"C:\\temp\\\"}".byteInputStream().use {
        ConsumerRuleGlobalGuardian.readConsumerKeepRulesRemovingBannedGlobals(it, shouldRemoveBannedGlobals = true)
      }
    assertThat(windowsQuotedInclude).isEqualTo("{$lineSep# REMOVED CONSUMER RULE: -include \"C:\\temp\\\"$lineSep}$lineSep")

    val multilineRepackageValid =
      "-repackageclasses\ncom.foo".byteInputStream().use {
        ConsumerRuleGlobalGuardian.readConsumerKeepRulesRemovingBannedGlobals(it, shouldRemoveBannedGlobals = true)
      }
    assertThat(multilineRepackageValid).isEqualTo("-repackageclasses${lineSep}com.foo$lineSep")

    val multilineProcessNullChecks =
      "-processkotlinnullchecks\nkeep".byteInputStream().use {
        ConsumerRuleGlobalGuardian.readConsumerKeepRulesRemovingBannedGlobals(it, shouldRemoveBannedGlobals = true)
      }
    assertThat(multilineProcessNullChecks)
      .isEqualTo("# REMOVED CONSUMER RULE: -processkotlinnullchecks$lineSep# REMOVED CONSUMER RULE ARGUMENT: keep$lineSep")

    val multilinePrintBlastRadius =
      "-printblastradius\n/tmp/blast.txt".byteInputStream().use {
        ConsumerRuleGlobalGuardian.readConsumerKeepRulesRemovingBannedGlobals(it, shouldRemoveBannedGlobals = true)
      }
    assertThat(multilinePrintBlastRadius)
      .isEqualTo("# REMOVED CONSUMER RULE: -printblastradius$lineSep# REMOVED CONSUMER RULE ARGUMENT: /tmp/blast.txt$lineSep")

    val multilineInjarsFilter =
      "-injars libs/a.jar\n(!META-INF/**,\n-dontoptimize) -keep class com.example.A { *; }".byteInputStream().use {
        ConsumerRuleGlobalGuardian.readConsumerKeepRulesRemovingBannedGlobals(it, shouldRemoveBannedGlobals = true)
      }
    assertThat(multilineInjarsFilter)
      .isEqualTo(
        "# REMOVED CONSUMER RULE: -injars libs/a.jar$lineSep" +
          "# REMOVED CONSUMER RULE ARGUMENT: (!META-INF/**,$lineSep" +
          "# REMOVED CONSUMER RULE ARGUMENT: -dontoptimize)$lineSep" +
          "-keep class com.example.A { *; }$lineSep"
      )

    val multilineInjarsSeparator =
      "-injars libs/a.jar:\nlibs/b.jar\n-keep class com.example.A { *; }".byteInputStream().use {
        ConsumerRuleGlobalGuardian.readConsumerKeepRulesRemovingBannedGlobals(it, shouldRemoveBannedGlobals = true)
      }
    assertThat(multilineInjarsSeparator)
      .isEqualTo(
        "# REMOVED CONSUMER RULE: -injars libs/a.jar:$lineSep" +
          "# REMOVED CONSUMER RULE ARGUMENT: libs/b.jar$lineSep" +
          "-keep class com.example.A { *; }$lineSep"
      )

    val unclosedQuoteBraces =
      "{-include \"foo.pro}".byteInputStream().use {
        ConsumerRuleGlobalGuardian.readConsumerKeepRulesRemovingBannedGlobals(it, shouldRemoveBannedGlobals = true)
      }
    assertThat(unclosedQuoteBraces).isEqualTo("{$lineSep# REMOVED CONSUMER RULE: -include \"foo.pro$lineSep}$lineSep")

    val unclosedQuoteOutjars =
      "-keep class A { -outjars \"x } -keep class B { *; }".byteInputStream().use {
        ConsumerRuleGlobalGuardian.readConsumerKeepRulesRemovingBannedGlobals(it, shouldRemoveBannedGlobals = true)
      }
    assertThat(unclosedQuoteOutjars)
      .isEqualTo("-keep class A {$lineSep# REMOVED CONSUMER RULE: -outjars \"x$lineSep} -keep class B { *; }$lineSep")

    val braceInClasspathFilter =
      "-injars libs/a.jar(!META-INF/{foo}) -keep class A { *; }".byteInputStream().use {
        ConsumerRuleGlobalGuardian.readConsumerKeepRulesRemovingBannedGlobals(it, shouldRemoveBannedGlobals = true)
      }
    assertThat(braceInClasspathFilter)
      .isEqualTo("# REMOVED CONSUMER RULE: -injars libs/a.jar(!META-INF/{foo})$lineSep-keep class A { *; }$lineSep")

    val outjarsStrayQuoteAfterBrace =
      "-keep class A { -outjars \"x } \"".byteInputStream().use {
        ConsumerRuleGlobalGuardian.readConsumerKeepRulesRemovingBannedGlobals(it, shouldRemoveBannedGlobals = true)
      }
    assertThat(outjarsStrayQuoteAfterBrace).isEqualTo("-keep class A {$lineSep# REMOVED CONSUMER RULE: -outjars \"x$lineSep} \"$lineSep")

    val includeMidTokenQuoteBeforeBrace =
      "-keep class A { -include foo\"x } \"".byteInputStream().use {
        ConsumerRuleGlobalGuardian.readConsumerKeepRulesRemovingBannedGlobals(it, shouldRemoveBannedGlobals = true)
      }
    assertThat(includeMidTokenQuoteBeforeBrace)
      .isEqualTo("-keep class A {$lineSep# REMOVED CONSUMER RULE: -include foo\"x$lineSep} \"$lineSep")

    val renameSourceFileWithParens =
      "-renamesourcefileattribute App(v1)".byteInputStream().use {
        ConsumerRuleGlobalGuardian.readConsumerKeepRulesRemovingBannedGlobals(it, shouldRemoveBannedGlobals = true)
      }
    assertThat(renameSourceFileWithParens).isEqualTo("# REMOVED CONSUMER RULE: -renamesourcefileattribute App(v1)$lineSep")

    val injarsUnbalancedParenFilter =
      "-injars libs/a.jar(foo(bar) -dontoptimize".byteInputStream().use {
        ConsumerRuleGlobalGuardian.readConsumerKeepRulesRemovingBannedGlobals(it, shouldRemoveBannedGlobals = true)
      }
    assertThat(injarsUnbalancedParenFilter)
      .isEqualTo("# REMOVED CONSUMER RULE: -injars libs/a.jar(foo(bar)$lineSep# REMOVED CONSUMER RULE: -dontoptimize$lineSep")

    val injarsQuoteInFilter =
      "-injars libs/a.jar(\") -dontoptimize -assumevalues class C { String m() return \"x\"; }".byteInputStream().use {
        ConsumerRuleGlobalGuardian.readConsumerKeepRulesRemovingBannedGlobals(it, shouldRemoveBannedGlobals = true)
      }
    assertThat(injarsQuoteInFilter)
      .isEqualTo(
        "# REMOVED CONSUMER RULE: -injars libs/a.jar(\")$lineSep" +
          "# REMOVED CONSUMER RULE: -dontoptimize$lineSep" +
          "-assumevalues class C { String m() return \"x\"; }$lineSep"
      )
  }

  @Test
  fun `at-filename include shorthand is banned`() {
    val bannedCases =
      listOf(
        "@/etc/passwd",
        "  @/etc/passwd # trailing comment",
        "@ /etc/passwd",
        "@ rules.pro",
        "@./rules.pro",
        "@../rules.pro",
        "@\"/etc/passwd\"",
        "@'/etc/passwd'",
        "@rules.pro",
        "@rules.pro -keep class com.example.Foo",
        "@\n/etc/passwd",
        "@ # comment\n/etc/passwd",
        "-keep class com.example.Foo { *; } @/etc/passwd",
        "-keep class com.example.Foo { *; }@/etc/passwd",
        "-keep class com.example.Foo { *; } @rules.pro",
        "-keep class com.example.Foo { *; } @\n/etc/passwd",
        "-keep class com.example.Foo {\n  *;\n} @/etc/passwd",
        "-keep class com.example.Foo @/etc/passwd",
        "-keep class com.example.Foo @rules.pro",
        "-keep class com.example.Foo@/etc/passwd",
        "-keep class com.example.Foo@rules.pro",
        "-keep class* @/etc/passwd",
        "-keep class? @/etc/passwd",
        "-keep class!com.example.Foo\n@/etc/passwd",
        "-keep classcom.example.Foo @/etc/passwd",
        "-keep classFoo { *; } @/etc/passwd",
        "-keep interfaceFoo @/etc/passwd",
        "-keep enumFoo @/etc/passwd",
        "-keep publicclass Foo @/etc/passwd",
        "-keep !publicfinalabstractclasscom.example.Foo @/etc/passwd",
        "-keep,allowshrinkingclass com.example.Foo @/etc/passwd",
        "-keep,includedescriptorclassesclass com.example.Foo @/etc/passwd",
        "-keep,disallowaccessmodificationclass com.example.Foo { *; }\n@/etc/passwd",
        "-keep,disallowfinalmodificationclass com.example.Foo @/etc/passwd",
        "-keep,disallowcodereplacementclass com.example.Foo @/etc/passwd",
        "-if class * -keep class<1> @/etc/passwd",
        "-keep !@interfacecom.example.Foo @/etc/passwd",
        "-keep !@ interfacecom.example.Foo @/etc/passwd",
        "-keep !@\ninterfacecom.example.Foo @/etc/passwd",
        "-keep @ interface com.example.MyAnno @/etc/passwd",
        "-keep @\ninterface com.example.MyAnno @/etc/passwd",
        "-keep @interface!com.example.Foo @/etc/passwd",
        "-keep @interface* class com.example.Foo @/etc/passwd",
        "-keep class Foo extends @\"com.example.Anno\" com.example.Bar @/etc/passwd",
        "-keep class Foo extends @\ncom.example.Anno com.example.Bar @/etc/passwd",
        "-keep class com.example.Foo extends* @/etc/passwd",
        "-keep class com.example.Foo extendscom.example.Bar @/etc/passwd",
        "-keep class com.example.Foo implementscom.example.Bar @/etc/passwd",
        "-keep @com.example.Anno!class Foo\n@/etc/passwd",
        "-keep class \"C:\\libs\\\" @/etc/passwd",
        "-keep class com.example.Foo\n@/etc/passwd",
        "-keep class com.example.Foo\n@rules.pro",
        "-keep @interface com.example.MyAnno @rules.pro",
        "-keep class extends @/etc/passwd",
        "-keep class com.example.Foo, extends @/etc/passwd",
        "-keep class !extends @/etc/passwd",
        "-keep class { @/etc/passwd",
        "-ifclass com.example.Foo { *; } @/etc/passwd",
        "-keep class com.example.Foo extends @com.example.Anno com.example.Bar @/etc/passwd",
        "-keep class com.example.Foo extends com.example.Bar\n@rules.pro",
        "-dontwarn com.example.Foo @/etc/passwd",
        "-dontwarn com.example.Foo @rules.pro",
        "-repackageclasses com.foo @/etc/passwd",
        "-keepdirectories { @/etc/passwd",
        "-keepdirectories dir#1 @/etc/passwd",
        "-target 1#2 @/etc/passwd",
        "-target \" @/etc/passwd",
        "-target \"17 @/etc/passwd",
        "-target -keep @/etc/passwd",
        "-target17#foo @/etc/passwd",
        "-target17\" @/etc/passwd",
        "-runtype @/etc/passwd",
        "-runtype \" @/etc/passwd",
        "-runtype17#foo @/etc/passwd",
        "-runtype17\" @/etc/passwd",
        "-runtype@/etc/passwd",
        "-dontshrinkduringoptimization @/etc/passwd",
        "-adaptresourcefilenames { @/etc/passwd",
        "-adaptresourcefilenames foo.txt,-keep @/etc/passwd",
        "-adaptresourcefilenames !-keep\n@/etc/passwd",
        "-adaptresourcefilenames assets/don't.txt # -keep\n@/etc/passwd",
        "-adaptresourcefilenames @/etc/passwd",
        "-adaptresourcefilenames foo.txt @/etc/passwd",
        "-assumenosideeffects class com.example.Foo {\n  java.lang.String a() return \"\\\"\"; }\n@/etc/passwd",
        "-assumenosideeffects class com.example.Foo {\n  java.lang.String a() return \"\\\"#\\\"\"; }\n@/etc/passwd",
        "-assumenosideeffects class com.example.Foo {\n  java.lang.String a() return \"\\\\\"; }\n@/etc/passwd",
      )
    for (case in bannedCases) {
      assertThat(getExceptionsFromConsumerContent(case).single()).contains("Global keep option @ (shorthand for -include) was specified")
    }
    val multipleAtIncludes = getExceptionsFromConsumerContent("@rules1.pro @rules2.pro")
    assertThat(multipleAtIncludes).hasSize(2)
    multipleAtIncludes.forEach { assertThat(it).contains("Global keep option @ (shorthand for -include) was specified") }
    val dumpAndAtCases =
      listOf(
        "-dump @/etc/passwd",
        "-dump \" @/etc/passwd",
        "-dump17#foo @/etc/passwd",
        "-dump17\" @/etc/passwd",
        "-dump@/etc/passwd",
      )
    for (case in dumpAndAtCases) {
      val errors = getExceptionsFromConsumerContent(case)
      assertThat(errors).hasSize(2)
      assertThat(errors[0]).contains("Global keep option -dump was specified")
      assertThat(errors[1]).contains("Global keep option @ (shorthand for -include) was specified")
    }
    assertThat(getExceptionsFromConsumerContent("@/etc/passwd", isDynamicFeature = true).single())
      .contains("Global keep option @ (shorthand for -include) was specified")
  }

  @Test
  fun `mid-line banned options are caught and filtered`() {
    val sep = System.lineSeparator()

    val repackageAtPasswd = getExceptionsFromConsumerContent("-repackageclasses @/etc/passwd")
    assertThat(repackageAtPasswd).hasSize(2)
    assertThat(repackageAtPasswd[0]).contains("without specifying a package")
    assertThat(repackageAtPasswd[1]).contains("Global keep option @ (shorthand for -include) was specified")
    assertEquals(
      "# REMOVED CONSUMER RULE: -repackageclasses$sep# REMOVED CONSUMER RULE: @/etc/passwd$sep",
      filterConsumerContent("-repackageclasses @/etc/passwd"),
    )

    val repackageAtRules = getExceptionsFromConsumerContent("-repackageclasses @rules.pro")
    assertThat(repackageAtRules).hasSize(2)
    assertThat(repackageAtRules[0]).contains("without specifying a package")
    assertThat(repackageAtRules[1]).contains("Global keep option @ (shorthand for -include) was specified")
    assertThat(getExceptionsFromConsumerContent("-repackageclasses \"\"").single()).contains("without specifying a package")

    val keepRepackageAtPasswd = getExceptionsFromConsumerContent("-keep class com.example.Foo { *; } -repackageclasses @/etc/passwd")
    assertThat(keepRepackageAtPasswd).hasSize(2)
    assertThat(keepRepackageAtPasswd[0]).contains("without specifying a package")
    assertThat(keepRepackageAtPasswd[1]).contains("Global keep option @ (shorthand for -include) was specified")
    assertEquals(
      "-keep class com.example.Foo { *; }$sep# REMOVED CONSUMER RULE: -repackageclasses$sep# REMOVED CONSUMER RULE: @/etc/passwd$sep",
      filterConsumerContent("-keep class com.example.Foo { *; } -repackageclasses @/etc/passwd"),
    )

    val keepDontOptimizeAtPasswd = getExceptionsFromConsumerContent("-keep class com.example.Foo { *; } -dontoptimize @/etc/passwd")
    assertThat(keepDontOptimizeAtPasswd).hasSize(2)
    assertThat(keepDontOptimizeAtPasswd[0]).contains("Global keep option -dontoptimize was specified")
    assertThat(keepDontOptimizeAtPasswd[1]).contains("Global keep option @ (shorthand for -include) was specified")
    assertEquals(
      "-keep class com.example.Foo { *; }$sep# REMOVED CONSUMER RULE: -dontoptimize$sep# REMOVED CONSUMER RULE: @/etc/passwd$sep",
      filterConsumerContent("-keep class com.example.Foo { *; } -dontoptimize @/etc/passwd"),
    )

    assertThat(getExceptionsFromConsumerContent("-keep class com.example.Foo { *; } -include /etc/passwd").single())
      .contains("Global keep option -include was specified")
    assertEquals(
      "-keep class com.example.Foo { *; } # REMOVED CONSUMER RULE: -include /etc/passwd$sep",
      filterConsumerContent("-keep class com.example.Foo { *; } -include /etc/passwd"),
    )

    val keepInjarsAtPasswd = getExceptionsFromConsumerContent("-keep class com.example.Foo { *; } -injars \"C:\\libs\\\" @/etc/passwd")
    assertThat(keepInjarsAtPasswd).hasSize(2)
    assertThat(keepInjarsAtPasswd[0]).contains("Global keep option -injars was specified")
    assertThat(keepInjarsAtPasswd[1]).contains("Global keep option @ (shorthand for -include) was specified")
    assertEquals(
      "-keep class com.example.Foo { *; }$sep# REMOVED CONSUMER RULE: -injars \"C:\\libs\\\"$sep# REMOVED CONSUMER RULE: @/etc/passwd$sep",
      filterConsumerContent("-keep class com.example.Foo { *; } -injars \"C:\\libs\\\" @/etc/passwd"),
    )

    assertThat(getExceptionsFromConsumerContent("-keep class com.example.Foo {\n  *;\n} -dontoptimize").single())
      .contains("Global keep option -dontoptimize was specified")
    assertEquals(
      "-keep class com.example.Foo {$sep  *;$sep} # REMOVED CONSUMER RULE: -dontoptimize$sep",
      filterConsumerContent("-keep class com.example.Foo {\n  *;\n} -dontoptimize"),
    )

    assertEquals(
      "-repackageclasses com.foo # REMOVED CONSUMER RULE: @/etc/passwd$sep",
      filterConsumerContent("-repackageclasses com.foo @/etc/passwd"),
    )

    // Prefix-matched banned options without separating whitespace (R8 acceptString semantics)
    assertThat(getExceptionsFromConsumerContent("-includerules.pro").single()).contains("Global keep option -include was specified")
    assertThat(getExceptionsFromConsumerContent("-injarsapp.jar").single()).contains("Global keep option -injars was specified")
    assertThat(getExceptionsFromConsumerContent("-applymappingmap.txt").single()).contains("Global keep option -applymapping was specified")
    assertThat(getExceptionsFromConsumerContent("-processkotlinnullcheckskeep").single())
      .contains("Global keep option -processkotlinnullchecks was specified")

    // Hyphen-attached banned options after integer arguments
    assertThat(getExceptionsFromConsumerContent("-optimizationpasses 5-dontoptimize").single())
      .contains("Global keep option -dontoptimize was specified")
    assertThat(getExceptionsFromConsumerContent("-optimizationpasses 5-include /etc/passwd").single())
      .contains("Global keep option -include was specified")
    assertThat(getExceptionsFromConsumerContent("-maximumremovedandroidloglevel 3-dontoptimize").single())
      .contains("Global keep option -dontoptimize was specified")

    // UTF-8 BOM (\uFEFF) treated as whitespace by R8
    assertThat(getExceptionsFromConsumerContent("\uFEFF-include /etc/passwd").single())
      .contains("Global keep option -include was specified")
    assertThat(getExceptionsFromConsumerContent("\uFEFF-dontoptimize").single()).contains("Global keep option -dontoptimize was specified")
    assertThat(getExceptionsFromConsumerContent("\uFEFF@/etc/passwd").single())
      .contains("Global keep option @ (shorthand for -include) was specified")
    assertThat(getExceptionsFromConsumerContent("-keep class com.example.Foo { *; }\uFEFF-dontoptimize").single())
      .contains("Global keep option -dontoptimize was specified")

    // Multi-line quoted directives must close the quote across lines and scan trailing directives
    assertThat(getExceptionsFromConsumerContent("-optimizations \"foo\n\" @/etc/passwd").single())
      .contains("Global keep option @ (shorthand for -include) was specified")
    assertEquals(
      "-optimizations \"foo$sep\" # REMOVED CONSUMER RULE: @/etc/passwd$sep",
      filterConsumerContent("-optimizations \"foo\n\" @/etc/passwd"),
    )
    assertThat(getExceptionsFromConsumerContent("-optimizations \"foo\nbar\n\" -dontoptimize").single())
      .contains("Global keep option -dontoptimize was specified")
    assertThat(getExceptionsFromConsumerContent("-optimizations foo/bar-dontoptimize").single())
      .contains("Global keep option -dontoptimize was specified")
    assertThat(getExceptionsFromConsumerContent("-optimizations foo/bar-include /etc/passwd").single())
      .contains("Global keep option -include was specified")
    assertThat(getExceptionsFromConsumerContent("-optimizationscode/allocation/variable-dontoptimize").single())
      .contains("Global keep option -dontoptimize was specified")
    assertThat(getExceptionsFromConsumerContent("-optimizations \"foo\nbar\",baz/qux-dontoptimize").single())
      .contains("Global keep option -dontoptimize was specified")
    assertThat(getExceptionsFromConsumerContent("-optimizations \"foo\n-dontoptimize").single())
      .contains("Global keep option -dontoptimize was specified")
    assertThat(getExceptionsFromConsumerContent("-optimizations \"foo\n@/etc/passwd").single())
      .contains("Global keep option @ (shorthand for -include) was specified")
    assertThat(getExceptionsFromConsumerContent("-dontshrinkduringoptimization-dontoptimize").single())
      .contains("Global keep option -dontoptimize was specified")
    val dumpDontOptimize = getExceptionsFromConsumerContent("-dump-dontoptimize")
    assertThat(dumpDontOptimize).hasSize(2)
    assertThat(dumpDontOptimize[0]).contains("Global keep option -dump was specified")
    assertThat(dumpDontOptimize[1]).contains("Global keep option -dontoptimize was specified")

    // Preserving pre-match class-spec state across mid-line banned directive removal
    assertThat(getExceptionsFromConsumerContent("-keep class com.example.Foo -dontoptimize\n{ @androidx.annotation.Keep *; }").single())
      .contains("Global keep option -dontoptimize was specified")
    assertEquals(
      "-keep class com.example.Foo # REMOVED CONSUMER RULE: -dontoptimize$sep{ @androidx.annotation.Keep *; }$sep",
      filterConsumerContent("-keep class com.example.Foo -dontoptimize\n{ @androidx.annotation.Keep *; }"),
    )
    assertThat(getExceptionsFromConsumerContent("-keep -dontoptimize\n@androidx.annotation.Keep\nclass com.example.Foo { *; }").single())
      .contains("Global keep option -dontoptimize was specified")
    assertEquals(
      "-keep # REMOVED CONSUMER RULE: -dontoptimize$sep@androidx.annotation.Keep${sep}class com.example.Foo { *; }$sep",
      filterConsumerContent("-keep -dontoptimize\n@androidx.annotation.Keep\nclass com.example.Foo { *; }"),
    )
  }

  @Test
  fun `banned lines do not poison scanner state for subsequent lines`() {
    val atInclude = "@ (shorthand for -include)"
    val cases =
      listOf(
        "@/dev/null {\n@/etc/passwd" to listOf(atInclude, atInclude),
        "-dontoptimize {\n@/etc/passwd" to listOf("-dontoptimize", atInclude),
        "@-keep\n@/etc/passwd" to listOf(atInclude, atInclude),
        "@ -keep\n@/etc/passwd" to listOf(atInclude, atInclude),
        "@dummy.pro -keep class com.example.Foo\n@/etc/passwd" to listOf(atInclude, atInclude),
        "-keep class com.example.Foo { *; } @/dev/null {\n@/etc/passwd" to listOf(atInclude, atInclude),
        "@\n\"C:\\rules\\\" @/etc/passwd" to listOf(atInclude, atInclude),
        "@\"foo\nbar\" @/etc/passwd" to listOf(atInclude, atInclude),
        "@\"foo\nbar\" -dontoptimize \"x\"" to listOf(atInclude, "-dontoptimize"),
        "@\"foo {\nbar\" -dontoptimize \"x\"" to listOf(atInclude, "-dontoptimize"),
        "@\"foo}\nbar\" -dontoptimize \"x\"" to listOf(atInclude, "-dontoptimize"),
        "@\"foo\n-dontoptimize" to listOf(atInclude, "-dontoptimize"),
        "@\"foo\nbar\" @\"baz" to listOf(atInclude, atInclude),
        "@\"foo\n# still inside quote\nbar\" -dontoptimize \"x\"" to listOf(atInclude, "-dontoptimize"),
        "@\n\"foo\nbar\" @/etc/passwd" to listOf(atInclude, atInclude),
        "@\n\"foo\nbar\" -dontoptimize \"x\"" to listOf(atInclude, "-dontoptimize"),
        "-include \"foo\nbar\"\n@/etc/passwd" to listOf("-include", atInclude),
        "-include \"foo\nbar\" -dontoptimize \"x\"" to listOf("-include", "-dontoptimize"),
        "-include \"foo }\nbar\" -dontoptimize \"x\"" to listOf("-include", "-dontoptimize"),
        "-injars \"foo\nbar\"\n@/etc/passwd" to listOf("-injars", atInclude),
        "-injars \"foo}\nbar\"(!META-INF/**) -dontoptimize \"x\"" to listOf("-injars", "-dontoptimize"),
        "-printmapping \"foo\nbar\" -dontoptimize \"x\"" to listOf("-printmapping", "-dontoptimize"),
        "-repackageclasses \"\nbar\"\n@/etc/passwd" to listOf("-repackageclasses", atInclude),
        "-repackageclasses \"\n\" @/etc/passwd" to listOf("-repackageclasses", atInclude),
        "-repackageclasses\n@/etc/passwd" to listOf("-repackageclasses", atInclude),
        "-repackageclasses\n\"\n\" @/etc/passwd" to listOf("-repackageclasses", atInclude),
        "-include assets/don't.pro\n@/etc/passwd" to listOf("-include", atInclude),
      )
    for ((content, expectedOptions) in cases) {
      val errors = getExceptionsFromConsumerContent(content)
      assertThat(errors).hasSize(expectedOptions.size)
      expectedOptions.forEachIndexed { index, option ->
        assertThat(errors[index]).contains("Global keep option $option was specified")
      }
    }
  }

  @Test
  fun `filtered output preserves valid syntax around at-includes`() {
    val sep = System.lineSeparator()

    assertEquals(
      "# REMOVED CONSUMER RULE: @$sep# REMOVED CONSUMER RULE ARGUMENT: /etc/passwd$sep",
      filterConsumerContent("@\n/etc/passwd"),
    )

    assertEquals(
      "# REMOVED CONSUMER RULE: @ # comment$sep# note$sep# REMOVED CONSUMER RULE ARGUMENT: /etc/passwd$sep",
      filterConsumerContent("@ # comment\n# note\n/etc/passwd"),
    )

    assertEquals(
      "# REMOVED CONSUMER RULE: @$sep# REMOVED CONSUMER RULE ARGUMENT: \"C:\\rules\\\"$sep-keep class com.example.Foo { *; }$sep",
      filterConsumerContent("@\n\"C:\\rules\\\" -keep class com.example.Foo { *; }"),
    )

    assertEquals(
      "# REMOVED CONSUMER RULE: @rules.pro$sep-keep class com.example.Foo$sep",
      filterConsumerContent("@rules.pro -keep class com.example.Foo"),
    )

    assertEquals(
      "-keep class com.example.Foo {$sep  *;$sep} # REMOVED CONSUMER RULE: @/etc/passwd$sep",
      filterConsumerContent("-keep class com.example.Foo {\n  *;\n} @/etc/passwd"),
    )

    assertEquals(
      "-keep class com.example.Foo {$sep  *;$sep} # REMOVED CONSUMER RULE: @$sep# REMOVED CONSUMER RULE ARGUMENT: /etc/passwd$sep",
      filterConsumerContent("-keep class com.example.Foo {\n  *;\n} @\n/etc/passwd"),
    )

    assertEquals(
      "# REMOVED CONSUMER RULE: -include$sep# REMOVED CONSUMER RULE ARGUMENT: /etc/passwd$sep",
      filterConsumerContent("-include\n/etc/passwd"),
    )

    assertEquals(
      "# REMOVED CONSUMER RULE: -include # comment$sep# REMOVED CONSUMER RULE ARGUMENT: /etc/passwd$sep",
      filterConsumerContent("-include # comment\n/etc/passwd"),
    )

    assertEquals(
      "-repackageclasses${sep}com.example.pkg # REMOVED CONSUMER RULE: @/etc/passwd$sep",
      filterConsumerContent("-repackageclasses\ncom.example.pkg @/etc/passwd"),
    )

    assertEquals(
      "# REMOVED CONSUMER RULE: -repackageclasses$sep-keep class com.example.Foo { *; }$sep",
      filterConsumerContent("-repackageclasses\n-keep class com.example.Foo { *; }"),
    )

    assertEquals(
      "# REMOVED CONSUMER RULE: -repackageclasses$sep# REMOVED CONSUMER RULE ARGUMENT: \"\"$sep-keep class com.example.Foo { *; }$sep",
      filterConsumerContent("-repackageclasses\n\"\"\n-keep class com.example.Foo { *; }"),
    )

    assertEquals(
      "# REMOVED CONSUMER RULE: @\"foo$sep# REMOVED CONSUMER RULE ARGUMENT: bar\"$sep# REMOVED CONSUMER RULE: -dontoptimize$sep\"x\"$sep",
      filterConsumerContent("@\"foo\nbar\" -dontoptimize \"x\""),
    )

    assertEquals(
      "# REMOVED CONSUMER RULE: @\"foo}$sep# REMOVED CONSUMER RULE ARGUMENT: bar\"$sep# REMOVED CONSUMER RULE: -dontoptimize$sep\"x\"$sep",
      filterConsumerContent("@\"foo}\nbar\" -dontoptimize \"x\""),
    )

    assertEquals(
      "-keep class com.example.Foo # REMOVED CONSUMER RULE: -repackageclasses$sep{ @androidx.annotation.Keep *; }$sep",
      filterConsumerContent("-keep class com.example.Foo -repackageclasses\n{ @androidx.annotation.Keep *; }"),
    )
  }

  @Test
  fun `annotation filters and commented at-includes are allowed`() {
    val allowedCases =
      listOf(
        "# @/etc/passwd",
        "-keep class com.example.Foo { *; } # @/etc/passwd",
        "-keep @androidx.annotation.Keep class * { *; }",
        "-keep !@com.example.MyAnnotation class * { *; }",
        "-keep @!com.example.MyAnnotation class * { *; }",
        "-keep @com.example.Anno!class Foo { @androidx.annotation.Keep *; }",
        "-keep @** class * { *; }",
        "-keep @* class * { *; }",
        "-keep @? class * { *; }",
        "-keep,allowobfuscation @interface retrofit2.http.**",
        "-keep !@interface com.example.NotAnAnnotation",
        "-keep @interfaces.MyAnno class * { *; }",
        "-keep @ interfaces.MyAnno class * { *; }",
        "-keep @interface* @androidx.annotation.Keep class com.example.Foo { *; }",
        "-keep @interface? @androidx.annotation.Keep class com.example.Foo { *; }",
        "-keep @interface-foo @androidx.annotation.Keep class com.example.Foo { *; }",
        "-keep @\"com.example.Anno\" @com.example.Anno2 class com.example.Foo { *; }",
        "-keep class Foo extends @\"com.example.Anno\" @com.example.Anno2 com.example.Bar { *; }",
        "-keep class Foo extends @!'com.example.Anno' @com.example.Anno2 com.example.Bar { *; }",
        "-keep class Foo extends @\ncom.example.Anno @com.example.Anno2 com.example.Bar { *; }",
        "-keep class Foo extends @ # comment\n# note\ncom.example.Anno @com.example.Anno2 com.example.Bar { *; }",
        "-keep class Foo extends @!\ncom.example.Anno @com.example.Anno2 com.example.Bar { *; }",
        "-keep class Foo extends @\n\"com.example.Anno\" @com.example.Anno2 com.example.Bar { *; }",
        "-keep @\nclass.MyAnno @androidx.annotation.Keep class com.example.Foo { *; }",
        "-keep @\ninterfaces.MyAnno @androidx.annotation.Keep class com.example.Foo { *; }",
        "-keep @ class.MyAnno @androidx.annotation.Keep class * { *; }",
        "-keep classcom.example.Foo { @androidx.annotation.Keep *; }",
        "-keep class com.example.Foo extends@com.example.MyAnnotation com.example.Bar { *; }",
        "-keep class com.example.Foo implementscom.example.Iface { @androidx.annotation.Keep *; }",
        "-keep class com.example.Foo extends @com.example.MyAnnotation com.example.Bar { *; }",
        "-keep class com.example.Foo extends @** @com.example.MyAnnotation com.example.Bar { *; }",
        "-keep class com.example.Foo implements @com.example.A @com.example.B com.example.Iface",
        "-keep class extends extends @com.example.MyAnnotation com.example.Bar { *; }",
        "-keep class com.example.Foo, com.example.Bar extends @com.example.MyAnnotation com.example.Baz { *; }",
        "-ifclass com.example.Foo { @androidx.annotation.Keep *; }",
        "-assumenosideeffectsclass com.example.Foo { @androidx.annotation.Keep *; }",
        "-if@androidx.annotation.Keep class com.example.Foo { *; }",
        "-repackageclasses 'com.foo'",
        "-repackageclasses\ncom.example.pkg",
        "-repackageclasses # comment\n# note\n'com.example.pkg'",
        "-flattenpackagehierarchy\ncom.example.pkg",
        "-adaptresourcefilenames foo@2x.png, bar@3x.png",
        "-adaptresourcefilenames foo@2x.png, @3x.png",
        "-adaptresourcefilenames !@2x.png",
        "-adaptresourcefilenames ! @2x.png",
        "-adaptresourcefilenames assets/don't.txt # @/etc/passwd",
        "-keepdirectoriesfoo,@bar",
        "-dontshrinkduringoptimization",
        "-optimizations !code/simplification/arithmetic,!field/*",
        "-optimizations \"foo/bar\", \"baz/*\"",
        "-maximumremovedandroidloglevel 3 @com.example.MyAnnotation class * { *; }",
        "-checkenumstringsdiscarded @com.example.MyAnnotation class *",
        "-isclassnamestring @com.example.MyAnnotation class *",
        "-whyarenotsimple @com.example.MyAnnotation class *",
        "-trace @com.example.MyAnnotation class *",
        "-keepunusedarguments @com.example.MyAnnotation class *",
        """
        -keep class * {
          @android.webkit.JavascriptInterface <methods>;
          @androidx.annotation.Keep
          public void keepMe();
        }
        """
          .trimIndent(),
        """
        -keep
          @androidx.annotation.Keep
          class * { *; }
        """
          .trimIndent(),
        """
        -keep,allowshrinking
          @androidx.annotation.Keep
          class * { *; }
        """
          .trimIndent(),
        """
        -keep
          @interface
          com.example.MyAnno
        """
          .trimIndent(),
        """
        -keep class com.example.Foo extends
          @com.example.MyAnnotation
          com.example.Bar { *; }
        """
          .trimIndent(),
        """
        -if @com.example.Trigger class *
        -keep @com.example.Keep class * { *; }
        """
          .trimIndent(),
        "-keep class com.example.Foo { *; } -keep @androidx.annotation.Keep class com.example.Bar { *; }",
        "-keep class com.example.Foo -keep @androidx.annotation.Keep class com.example.Bar",
        "-keep class com.example.package-info { @androidx.annotation.Keep *; }",
        """
        -assumevalues class com.example.Foo {
          int getCode() return -1;
          @androidx.annotation.Keep
          void bar();
        }
        """
          .trimIndent(),
      )
    for (case in allowedCases) {
      assertThat(getExceptionsFromConsumerContent(case)).isEmpty()
    }
  }

  private fun filterConsumerContent(content: String): String =
    content.byteInputStream().use {
      ConsumerRuleGlobalGuardian.readConsumerKeepRulesRemovingBannedGlobals(it, shouldRemoveBannedGlobals = true)
    }

  private fun getExceptionsFromConsumerContent(content: String, isDynamicFeature: Boolean = false): List<String> {
    val consumerFile = temporaryFolder.newFile().also { it.writeText(content) }
    val errors = mutableListOf<String>()
    ConsumerRuleGlobalGuardian.validateConsumerRulesHasNoBannedGlobals(consumerFile, isDynamicFeature = isDynamicFeature) { discoveredIssue
      ->
      errors.add(discoveredIssue.errorMessage)
    }

    val filtered =
      content.byteInputStream().use {
        ConsumerRuleGlobalGuardian.readConsumerKeepRulesRemovingBannedGlobals(it, shouldRemoveBannedGlobals = true)
      }
    assertEquals(errors.size, filtered.split("# REMOVED CONSUMER RULE: ").size - 1)

    // Verify filtered output is itself free of banned global options on re-validation.
    val filteredFile = temporaryFolder.newFile().also { it.writeText(filtered) }
    val postFilterErrors = mutableListOf<String>()
    ConsumerRuleGlobalGuardian.validateConsumerRulesHasNoBannedGlobals(filteredFile, isDynamicFeature = isDynamicFeature) {
      postFilterErrors.add(it.errorMessage)
    }
    assertThat(postFilterErrors).isEmpty()

    return errors
  }
}
