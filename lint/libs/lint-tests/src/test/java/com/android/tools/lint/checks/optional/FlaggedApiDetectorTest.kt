/*
 * Copyright (C) 2023 The Android Open Source Project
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

package com.android.tools.lint.checks.optional

import com.android.testutils.TestUtils
import com.android.tools.lint.LintCliFlags
import com.android.tools.lint.MainTest
import com.android.tools.lint.checks.AbstractCheckTest.SUPPORT_ANNOTATIONS_JAR
import com.android.tools.lint.checks.ApiDetector
import com.android.tools.lint.checks.ApiLookupTest
import com.android.tools.lint.checks.infrastructure.LintDetectorTest
import com.android.tools.lint.checks.infrastructure.TestFile
import com.android.tools.lint.checks.infrastructure.TestFiles
import com.android.tools.lint.checks.infrastructure.TestFiles.binaryStub
import com.android.tools.lint.checks.infrastructure.TestFiles.java
import com.android.tools.lint.checks.infrastructure.TestFiles.kotlin
import com.android.tools.lint.checks.infrastructure.TestFiles.xml
import com.android.tools.lint.checks.infrastructure.TestLintTask
import com.android.tools.lint.checks.infrastructure.TestMode
import com.android.tools.lint.detector.api.Detector
import com.android.tools.lint.detector.api.Issue
import java.io.File
import org.intellij.lang.annotations.Language

class FlaggedApiDetectorTest : LintDetectorTest() {
  override fun getIssues(): List<Issue> = listOf(FlaggedApiDetector.ISSUE, FlaggedApiDetector.FLAG_AS_RAW_STRING)

  override fun getDetector(): Detector {
    return FlaggedApiDetector()
  }

  override fun lint(): TestLintTask {
    return super.lint().allowMissingSdk()
  }

  fun testDocumentationExample() {
    lint()
      .files(
        java(
            """
            package test.api;
            import android.annotation.RequiresFlag;
            import com.example.foobar.Flags;

            @RequiresFlag(Flags.FLAG_FOOBAR)
            public class MyApi {
              public void apiMethod() { }
              public int apiField = 42;
            }
            """
          )
          .indented(),
        java(
            """
            package test.pkg;
            import test.api.MyApi;
            import com.example.foobar.Flags;

            public class Test {
              public void test(MyApi api) {
                if (Flags.foobar()) {
                  api.apiMethod(); // OK
                  int val = api.apiField; // OK
                }
                api.apiMethod(); // ERROR 1
                int val = api.apiField; // ERROR 2
                Object o = MyApi.class; // ERROR 3
              }
            }
            """
          )
          .indented(),
        java(
            """
            package test.pkg;
            import test.api.MyApi;
            import com.example.foobar.Flags;
            import android.annotation.RequiresFlag;

            public class Test2 {
              @RequiresFlag(Flags.FLAG_FOOBAR)
              public void test(MyApi api) {
                api.apiMethod(); // OK
              }
            }
            """
          )
          .indented(),
        java(
            """
            package test.pkg;
            import test.api.MyApi;
            import com.example.foobar.Flags;
            import androidx.annotation.RequiresFlag;

            public class Test3 {
              @RequiresFlag(Flags.FLAG_FOOBAR)
              public void test(MyApi api) {
                  api.apiMethod(); // OK: AndroidX version
              }
            }
            """
          )
          .indented(),
        // Generated
        java(
            """
            package com.example.foobar;

            public class Flags {
                public static final String FLAG_FOOBAR = "com.example.foobar.foobar";
                public static boolean foobar() { return true; }
            }
            """
          )
          .indented(),
        flaggedApiAnnotationStub,
        requiresFlagAnnotationStub,
        androidxRequiresFlagAnnotationStub,
      )
      .run()
      .expect(
        """
        src/test/pkg/Test.java:11: Error: Method apiMethod() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method test with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
            api.apiMethod(); // ERROR 1
            ~~~~~~~~~~~~~~~
        src/test/pkg/Test.java:12: Error: Field apiField is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method test with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
            int val = api.apiField; // ERROR 2
                          ~~~~~~~~
        src/test/pkg/Test.java:13: Error: Class MyApi is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method test with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
            Object o = MyApi.class; // ERROR 3
                       ~~~~~~~~~~~
        3 errors, 0 warnings
        """
      )
  }

  fun testNoFlagsClassPresent() {
    // Make sure the lint checks still flag API usages even if you don't
    // have the Flags class on the classpath
    lint()
      .files(
        bytecode(
          "libs/annotation.jar",
          requiresFlagAnnotationStub,
          0xcb0f312a,
          """
          android/annotation/RequiresFlag.class:
          H4sIAAAAAAAA/4WRwUrDQBCGZ2vTaKu21Sp4EMVD0Yt5AE+hJliISUlWQTzI
          th3Clu1Gk02hr+bBB/ChxImC7aHgYf/9mf3mn2X38+v9AwB8OLahxuBM6Gme
          yakjtM6MMDLTToxvpcyx8JVIbagz6MzEQjhK6NSJxjOcGBsa1LqqrjW7f5aB
          tRCqRAa9y6tgBScmlzq9YdBMsjKfoC8VMd31qdcVzeAkLrWRc3yUhRwrXEUX
          DE6DjeO5yFM0FH6x+dxTOEdt+PIVCarzp5HHoHHv8bvolkFrEIUJjx8GPIrp
          +v7QC6jadsMw4i4fRuHLb8P55vAYDWWTo+j+P8goU3KyJNAaBG6S9Bkw2KJl
          0ecwenMbtsnVYOdHm9Ci3SG3S4z9DBbCHuxX0q6kU0m3kgM4rAiEHhx9A55w
          XSDsAQAA
          """,
        ),
        bytecode(
          "libs/api.jar",
          // Generated
          java(
              """
              package com.android.aconfig.test;

              public class Flags {
                  public static final String FLAG_DISABLED_RO = "com.android.aconfig.test.ExportedFlags.disabledRo";
                  public static boolean disabledRo() {
                      return true; // not the real implementation
                  }
              }
              """
            )
            .indented(),
          0xa6233539,
          """
            com/android/aconfig/test/Flags.class:
            H4sIAAAAAAAA/11Qy0oDQRCsztuYmBi9KCh4Uw+7ePKgCDEPERYDieTgJUx2
            x2VkMyO7E/GjvHgSPPgBfpTYOwYCHqa6p6aqu5jvn88vAOfYraOIdhXbVXQI
            7WHQvZn1byfd62DQn41HhE7wJF6Enwgd+xObKh1fEJo9ozMrtJ2KZClr2CFU
            LpVW9opQPD6ZEko9E0lCK1Ba3i0Xc5nei3nCTD1SWd5FY+O0D0xNzDIN5VC5
            92Ei4szLlzZQwwbhMDQLX+goNSryRWj0o4p9KzPrOymnXicczZ9kaAln7PFW
            Hm/l8XKPN3h9NqmV0d+adRgcocBfARD2UEKZa4VvBVT5UJ6Esc7MAVfiWj79
            AL07wyZjxZFFljXQXEn3HcdDSm//dDluufGtX5zQZkOLAQAA
            """,
        ),
        bytecode(
          "libs/api.jar",
          java(
              """
              package test.api;
              import android.annotation.RequiresFlag;
              import com.android.aconfig.test.Flags;

              @RequiresFlag(Flags.FLAG_DISABLED_RO)
              public class MyApi {
                public void apiMethod() { }
                public int apiField = 42;
              }
              """
            )
            .indented(),
          0x941c0de,
          """
          test/api/MyApi.class:
          H4sIAAAAAAAA/0VQTUvDQBB924+kTWutnyCeelJ7SPCsCEUMFFqFKt63yVqn
          pLttsin6szyI4MEf4I8SJ0HqYYaZt++9nZnvn88vACEOPVRQdVFrow5HoDuX
          axkkUs+Cu+lcRVbAuSRN9kqgenr22EQDTRdeGy20BTpWZTaQSwrGr4MlCTS4
          DkklsYAYCtSuTawEtkek1W2+mKr0QU4TRprMGyv7bJjo3Zs8jVRIxYNXGvnF
          GALHk1xbWqihXlNGLBxobay0ZHQm0BtJHaeG4kBu4GCiVjmlKgsTObsQqK9l
          krPteWQW/h/dl5HRTzTzi+H9m5elSa2KC0Hmx5QVA8YTgx6vWuEj8SbFslxV
          uOIrcd7i7qTsgVb/A6Lf7b/DfSvpHc5eKXVQYxPefyM6Khkc/1SnBFwWdMs/
          drBbuDK6x7Gf4eAXwKd5o64BAAA=
          """,
        ),
        java(
            """
            package test.pkg;
            import test.api.MyApi;

            public class Test {
              public void test(MyApi api) {
                api.apiMethod(); // ERROR 1
                // Wrong flags class
                if (Flags.disabledRo()) {
                  int val = api.apiField; // ERROR 2
                }
              }
            }

            class Flags {
                static final String FLAG_DISABLED_RO = "test.pkg.Flags.disabled_ro";
                static boolean disabledRo() {
                    return true; // not the real implementation
                }
            }
            """
          )
          .indented(),
      )
      .run()
      .expect(
        """
        src/test/pkg/Test.java:6: Error: Method apiMethod() is a flagged API and should be inside an if (ExportedFlags.disabledro()) check (or annotate the surrounding method test with @RequiresFlag(ExportedFlags.disabledRo) to transfer requirement to caller) [FlaggedApi]
            api.apiMethod(); // ERROR 1
            ~~~~~~~~~~~~~~~
        src/test/pkg/Test.java:9: Error: Field apiField is a flagged API and should be inside an if (ExportedFlags.disabledro()) check (or annotate the surrounding method test with @RequiresFlag(ExportedFlags.disabledRo) to transfer requirement to caller) [FlaggedApi]
              int val = api.apiField; // ERROR 2
                            ~~~~~~~~
        2 errors
        """
      )
  }

  fun testCompiled() {
    lint()
      .files(
        compiled(
          "libs/annotation.jar",
          requiresFlagAnnotationStub,
          0xcb0f312a,
          """
          android/annotation/RequiresFlag.class:
          H4sIAAAAAAAA/4WRwUrDQBCGZ2vTaKu21Sp4EMVD0Yt5AE+hJliISUlWQTzI
          th3Clu1Gk02hr+bBB/ChxImC7aHgYf/9mf3mn2X38+v9AwB8OLahxuBM6Gme
          yakjtM6MMDLTToxvpcyx8JVIbagz6MzEQjhK6NSJxjOcGBsa1LqqrjW7f5aB
          tRCqRAa9y6tgBScmlzq9YdBMsjKfoC8VMd31qdcVzeAkLrWRc3yUhRwrXEUX
          DE6DjeO5yFM0FH6x+dxTOEdt+PIVCarzp5HHoHHv8bvolkFrEIUJjx8GPIrp
          +v7QC6jadsMw4i4fRuHLb8P55vAYDWWTo+j+P8goU3KyJNAaBG6S9Bkw2KJl
          0ecwenMbtsnVYOdHm9Ci3SG3S4z9DBbCHuxX0q6kU0m3kgM4rAiEHhx9A55w
          XSDsAQAA
          """,
        ),
        compiled(
          "libs/api_flags.jar",
          // Generated
          java(
              """
              package com.android.aconfig.test;

              public class Flags {
                  public static final String FLAG_DISABLED_RO = "com.android.aconfig.test.disabled_ro";
                  public static boolean disabledRo() {
                      return true; // not the real implementation
                  }
              }
              """
            )
            .indented(),
          0x3176006b,
          """
          com/android/aconfig/test/Flags.class:
          H4sIAAAAAAAA/12QzUrDQBSFz+2/tbW1ulFQEFyoi+QBFKG2RoRgoZUu3JRp
          MoYp6QwkE5/KjSvBhQ/gQ4k3Q0VwMfcw5577cWe+vj8+AQTYb6OCahO1Dupo
          EPor8SL8VOjEnyxXMrKExpXSyl4Tqmfn8yZahOPIrH2h48yo2BeR0c8q8a3M
          rR+kIsmZEoTDu8X4fja8CW/Hi+mEMAj/yDObKZ1cErojo3MrtJ2LtJAtdAmn
          zPY2bG/D9kq2F6tcLFMZLzJDqI1MLAm9UGn5UKyXMnssm4T2b2xq3MZPbM1M
          kUUyUK7vVvTKZXCCJr8eIBxgC23Wbb5V0OFD5X9w3WHniJVY6xfvoDc30OPa
          cGaVR/vY3UQPnceQ2uu/XFkHDr/3A6Uuv7t+AQAA
          """,
        ),
        compiled(
          "libs/api_compiled.jar",
          java(
              """
              package test.api;
              import android.annotation.RequiresFlag;
              import com.android.aconfig.test.Flags;

              @RequiresFlag(Flags.FLAG_DISABLED_RO)
              public class MyApi {
                public void apiMethod() { }
                public int apiField = 42;
              }
              """
            )
            .indented(),
          0x5cc465db,
          """
          test/api/MyApi.class:
          H4sIAAAAAAAA/0VQ20rDQBA920vSprXWK4hPBUHtQ/IBilCEQKFVqOKrbJO1
          Tkl3a7IJ+Fk+iOCDH+BHiZMg9WGGmdlzzp6Z75/PLwAhDj3UUHfR6KIJR6C/
          lIUMEqkXwe18qSIr4FySJnslUD87f2ijhbYLr4sOugI9qzIbyDUF09fRmgRa
          XIekklhAjAUa1yZWAtsT0uomX81Vei/nCU/ajJsq+2wY6N2ZPI1USOWDVwn5
          pQ2B41muLa3UWBeUERNHWhsrLRmdCQwmUsepoTiQm3EwUy85pSoLE7m4EGgW
          MslZ9iQyK/8P7svI6Cda+KV5P6astBQ/pgYD3q7Gd2Hz5X5c1bjiw3De4u60
          6oHO8ANi2B++w32r4D3OXkV10GARXnlDOqoQHP9Qpxq4TOhXf+xgt1Tl6R7H
          foaDX6pL8+GhAQAA
          """,
        ),
        java(
            """
            package test.pkg;
            import test.api.MyApi;
            import com.android.aconfig.test.Flags;

            public class Test {
              public void test(MyApi api) {
                if (Flags.disabledRo()) {
                  api.apiMethod(); // OK
                  int val = api.apiField; // OK
                }
                api.apiMethod(); // ERROR 1
                int val = api.apiField; // ERROR 2
                Object o = MyApi.class; // ERROR 3
              }
            }
            """
          )
          .indented(),
      )
      .skipTestModes(TestMode.SOURCE_ONLY)
      .run()
      .expect(
        """
        src/test/pkg/Test.java:11: Error: Method apiMethod() is a flagged API and should be inside an if (Flags.disabledRo()) check (or annotate the surrounding method test with @RequiresFlag(Flags.FLAG_DISABLED_RO) to transfer requirement to caller) [FlaggedApi]
            api.apiMethod(); // ERROR 1
            ~~~~~~~~~~~~~~~
        src/test/pkg/Test.java:12: Error: Field apiField is a flagged API and should be inside an if (Flags.disabledRo()) check (or annotate the surrounding method test with @RequiresFlag(Flags.FLAG_DISABLED_RO) to transfer requirement to caller) [FlaggedApi]
            int val = api.apiField; // ERROR 2
                          ~~~~~~~~
        src/test/pkg/Test.java:13: Error: Class MyApi is a flagged API and should be inside an if (Flags.disabledRo()) check (or annotate the surrounding method test with @RequiresFlag(Flags.FLAG_DISABLED_RO) to transfer requirement to caller) [FlaggedApi]
            Object o = MyApi.class; // ERROR 3
                       ~~~~~~~~~~~
        3 errors, 0 warnings
        """
      )
  }

  fun testCamelCaseFlagName() {
    lint()
      .files(
        java(
            """
            package test.pkg;
            import test.api.MyApi;
            import com.android.aconfig.test.Flags;

            public class Test {
              public void test(MyApi api) {
                if (Flags.enabledFixedRo()) {
                  api.apiMethod(); // OK
                }
                api.apiMethod(); // ERROR 1
              }
            }
            """
          )
          .indented(),
        java(
            """
            package test.api;
            import android.annotation.RequiresFlag;
            import com.android.aconfig.test.Flags;

            public class MyApi {
              @RequiresFlag(Flags.FLAG_ENABLED_FIXED_RO)
              public void apiMethod() { }
            }
            """
          )
          .indented(),
        // Generated code:
        java(
            """
            package com.android.aconfig.test;
            public final class Flags {
                public static final String FLAG_DISABLED_RO = "com.android.aconfig.test.disabled_ro";
                public static final String FLAG_DISABLED_RW = "com.android.aconfig.test.disabled_rw";
                public static final String FLAG_ENABLED_FIXED_RO = "com.android.aconfig.test.enabled_fixed_ro";
                public static final String FLAG_ENABLED_RO = "com.android.aconfig.test.enabled_ro";
                public static final String FLAG_ENABLED_RW = "com.android.aconfig.test.enabled_rw";

                public static boolean disabledRo() {
                    return FEATURE_FLAGS.disabledRo();
                }

                public static boolean disabledRw() {
                    return FEATURE_FLAGS.disabledRw();
                }

                public static boolean enabledFixedRo() {
                    return FEATURE_FLAGS.enabledFixedRo();
                }

                public static boolean enabledRo() {
                    return FEATURE_FLAGS.enabledRo();
                }
                public static boolean enabledRw() {
                    return FEATURE_FLAGS.enabledRw();
                }
            }
            """
          )
          .indented(),
        requiresFlagAnnotationStub,
      )
      .run()
      .expect(
        """
        src/test/pkg/Test.java:10: Error: Method apiMethod() is a flagged API and should be inside an if (Flags.enabledFixedRo()) check (or annotate the surrounding method test with @RequiresFlag(Flags.FLAG_ENABLED_FIXED_RO) to transfer requirement to caller) [FlaggedApi]
            api.apiMethod(); // ERROR 1
            ~~~~~~~~~~~~~~~
        1 errors, 0 warnings
        """
      )
  }

  fun testPartOfApi() {
    // Make sure we don't flag calls to APIs from within other parts of the
    // same API (e.g. also annotated with the same annotation)
    lint()
      .files(
        java(
            """
            package test.api;
            import android.annotation.RequiresFlag;
            import com.example.foobar.Flags;

            @RequiresFlag(Flags.FLAG_FOOBAR)
            public class MyApi {
              public void apiMethod() { }
            }
            """
          )
          .indented(),
        java(
            """
            package test.api;
            import android.annotation.RequiresFlag;
            import com.example.foobar.Flags;

            @RequiresFlag(Flags.FLAG_FOOBAR)
            public class MyApi2 {
              public void apiMethod(MyApi api) {
                  api.apiMethod(); // OK
              }
            }
            """
          )
          .indented(),
        java(
            """
            package test.api;
            import android.annotation.RequiresFlag;
            import com.example.foobar.Flags;

            @RequiresFlag(Flags.FLAG_UNRELATED)
            public class Test {
              public void apiMethod(MyApi api) {
                  api.apiMethod(); // ERROR: Flagged, but different API so still an error
              }
            }
            """
          )
          .indented(),
        // Generated
        java(
            """
            package com.example.foobar;

            public class Flags {
                public static final String FLAG_FOOBAR = "foobar";
                public static final String FLAG_UNRELATED = "unrelated";
                public static boolean foobar() { return true; }
                public static boolean unrelated() { return true; }
            }
            """
          )
          .indented(),
        requiresFlagAnnotationStub,
      )
      .run()
      .expect(
        """
        src/test/api/Test.java:8: Error: Method apiMethod() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method apiMethod with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
              api.apiMethod(); // ERROR: Flagged, but different API so still an error
              ~~~~~~~~~~~~~~~
        1 errors, 0 warnings
        """
      )
  }

  fun testBasic() {
    // Test case from b/303434307#comment2
    lint()
      .files(
        java(
          """
          package test.pkg;

          public final class Flags {
              public static final String FLAG_MY_FLAG = "myFlag";
              public static boolean myFlag() { return true; }
          }
          """
        ),
        java(
            """
            package test.pkg;

            import android.annotation.RequiresFlag;

            public class JavaTest {
                @RequiresFlag(Flags.FLAG_MY_FLAG)
                class Foo {
                    public void someMethod() { }
                }

                public void testValid1() {
                    if (Flags.myFlag()) {
                        Foo f = new Foo(); // OK 1
                        f.someMethod();    // OK 2
                    }
                }
            }
            """
          )
          .indented(),
        requiresFlagAnnotationStub,
      )
      .run()
      .expectClean()
  }

  fun testInterprocedural() {
    // Test case from b/303434307#comment2
    lint()
      .files(
        java(
          """
          package test.pkg;

          public final class Flags {
              public static final String FLAG_MY_FLAG = "myFlag";
              public static boolean myFlag() { return true; }
          }
          """
        ),
        java(
            """
            package test.pkg;

            import android.annotation.RequiresFlag;

            public class JavaTest {
                static class Foo {
                    @RequiresFlag(Flags.FLAG_MY_FLAG)
                    static void flaggedApi() {
                    }
                }

                void outer() {
                    if (Flags.myFlag()) {
                        inner();
                    }
                }

                void inner() {
                    // In theory valid because FLAG_MY_FLAG was checked earlier in the call-chain,
                    // but we don't do inter procedural analysis
                    Foo.flaggedApi(); // ERROR
                }
            }
            """
          )
          .indented(),
        requiresFlagAnnotationStub,
      )
      .run()
      .expect(
        """
        src/test/pkg/JavaTest.java:21: Error: Method flaggedApi() is a flagged API and should be inside an if (Flags.myFlag()) check (or annotate the surrounding method inner with @RequiresFlag(Flags.FLAG_MY_FLAG) to transfer requirement to caller) [FlaggedApi]
                Foo.flaggedApi(); // ERROR
                ~~~~~~~~~~~~~~~~
        1 errors, 0 warnings
        """
      )
  }

  fun testApiGating() {
    // Test case from b/303434307#comment2
    lint()
      .files(
        java(
          """
          package test.pkg;

          public final class Flags {
              public static final String FLAG_MY_FLAG = "myFlag";
              public static boolean myFlag() { return true; }
          }
          """
        ),
        java(
            """
            package test.pkg;

            import android.annotation.RequiresFlag;

            public class JavaTest {
                interface MyInterface {
                    void bar();
                }

                static class OldImpl implements MyInterface {
                    @Override
                    public void bar() {
                    }
                }

                @RequiresFlag(Flags.FLAG_MY_FLAG)
                static class NewImpl implements MyInterface {
                    @Override
                    public void bar() {
                    }
                 }

                 void test(MyInterface f) {
                     MyInterface obj = null;
                     if (Flags.myFlag()) {
                         obj = new NewImpl();
                     } else {
                         obj = new OldImpl();
                     }
                     f.bar();
                 }
            }
            """
          )
          .indented(),
        requiresFlagAnnotationStub,
      )
      .run()
      .expectClean()
  }

  fun testFinalFields() {
    // Test case from b/303434307#comment2
    lint()
      .files(
        java(
          """
          package test.pkg;

          public final class Flags {
              public static final String FLAG_MY_FLAG = "myFlag";
              public static boolean myFlag() { return true; }
          }
          """
        ),
        java(
            """
            package test.pkg;

            import android.annotation.RequiresFlag;

            public class JavaTest {
                static class Bar {
                    @RequiresFlag(Flags.FLAG_MY_FLAG)
                    public void bar() { }
                }
                static class Foo {
                    private static final boolean useNewStuff = Flags.myFlag();
                    private final Bar mBar = new Bar();

                    void someMethod() {
                        if (useNewStuff) {
                            // OK because flags can't change value without a reboot, though this might change in
                            // the future and in that case caching the flag value would be an error. We can restart
                            // apps due to a server push of new flag values but restarting the framework would be
                            // too disruptive
                            mBar.bar(); // OK
                        }
                    }
                }
            }
            """
          )
          .indented(),
        requiresFlagAnnotationStub,
      )
      .run()
      .expectClean()
  }

  fun testInverseLogic() {
    lint()
      .files(
        java(
          """
          package test.pkg;

          public final class Flags {
              public static final String FLAG_MY_FLAG = "myFlag";
              public static boolean myFlag() { return true; }
          }
          """
        ),
        java(
            """
            package test.pkg;

            import android.annotation.RequiresFlag;

            public class JavaTest {
                @RequiresFlag(Flags.FLAG_MY_FLAG)
                class Foo {
                    public void someMethod() { }
                }

                public void testInverse() {
                    if (!Flags.myFlag()) {
                        // ...
                    } else {
                        Foo f = new Foo(); // OK 1
                        f.someMethod();    // OK 2
                    }
                }
            }
            """
          )
          .indented(),
        requiresFlagAnnotationStub,
      )
      .run()
      .expectClean()
  }

  fun testAnded() {
    lint()
      .files(
        java(
          """
          package test.pkg;

          public final class Flags {
              public static final String FLAG_MY_FLAG = "myFlag";
              public static boolean myFlag() { return true; }
          }
          """
        ),
        java(
            """
            package test.pkg;

            import android.annotation.RequiresFlag;
            import static test.pkg.Flags.myFlag;

            /** @noinspection InstantiationOfUtilityClass, AccessStaticViaInstance , ResultOfMethodCallIgnored , StatementWithEmptyBody */
            public class JavaTest {
                @RequiresFlag(Flags.FLAG_MY_FLAG)
                public static class Foo {
                    public static boolean someMethod() { return true; }
                }

                public void testValid1(boolean something) {
                    if (true && something && Flags.myFlag()) {
                        Foo f = new Foo(); // OK 1
                        f.someMethod();    // OK 2
                    }
                }

                public void testValid2(boolean something) {
                    if (something || !Flags.myFlag()) {
                    } else {
                        Foo f = new Foo(); // OK 3
                        f.someMethod();    // OK 4
                    }
                }

                public void testValid3(Foo f, boolean something) {
                    // b/b/383061307
                    if (Flags.myFlag() && f.someMethod()) { // OK 5
                    }
                    if (myFlag() && f.someMethod()) { // OK 6
                    }
                    if (Flags.myFlag() && something && f.someMethod()) { // OK 7
                    }
                }
            }
            """
          )
          .indented(),
        requiresFlagAnnotationStub,
      )
      .run()
      .expectClean()
  }

  fun testEarlyReturns() {
    lint()
      .files(
        java(
          """
          package test.pkg;

          public final class Flags {
              public static final String FLAG_MY_FLAG = "myFlag";
              public static boolean myFlag() { return true; }
          }
          """
        ),
        java(
            """
            package test.pkg;

            import android.annotation.RequiresFlag;

            public class JavaTest {
                @RequiresFlag(Flags.FLAG_MY_FLAG)
                class Foo {
                    public void someMethod() { }
                }

                public void testSimpleEarlyReturn() {
                    if (!Flags.myFlag()) {
                        return;
                    }
                    Foo f = new Foo(); // OK 1
                    f.someMethod();    // OK 2
                }

                public void testEarlyReturn() {
                    int log;
                    {
                        if (!Flags.myFlag()) {
                            return;
                        }
                    }
                    // These are fine -- but we don't do more complex
                    // flow analysis here as in the SDK_INT version checker
                    // here, we only check very simple scenarios
                    Foo f = new Foo(); // ERROR 1
                    f.someMethod();    // ERROR 2
                }
            }
            """
          )
          .indented(),
        requiresFlagAnnotationStub,
      )
      .run()
      .expect(
        """
        src/test/pkg/JavaTest.java:29: Error: Method Foo() is a flagged API and should be inside an if (Flags.myFlag()) check (or annotate the surrounding method testEarlyReturn with @RequiresFlag(Flags.FLAG_MY_FLAG) to transfer requirement to caller) [FlaggedApi]
                Foo f = new Foo(); // ERROR 1
                        ~~~~~~~~~
        src/test/pkg/JavaTest.java:30: Error: Method someMethod() is a flagged API and should be inside an if (Flags.myFlag()) check (or annotate the surrounding method testEarlyReturn with @RequiresFlag(Flags.FLAG_MY_FLAG) to transfer requirement to caller) [FlaggedApi]
                f.someMethod();    // ERROR 2
                ~~~~~~~~~~~~~~
        2 errors, 0 warnings
        """
      )
  }

  fun testIgnoringStringFlags() {
    lint()
      .files(
        java(
            """
            package test.pkg;

            import android.annotation.FlaggedApi;

            public class JavaTest {
                @SuppressWarnings("FlagAsRawString") // Don't warn about deprecation of raw strings here
                @FlaggedApi("flag.package.flag.name")
                class Foo {
                    public void someMethod() { }
                }

                public void testValid1(boolean something) {
                    f.someMethod();    // OK: String flags are ignored for now
                }
            }
            """
          )
          .indented(),
        flaggedApiAnnotationStub,
      )
      .run()
      .expectClean()
  }

  fun testAnnotations() {
    lint()
      .files(
        java(
            """
            package test.pkg;

            import android.annotation.FlaggedApi;
            import android.annotation.RequiresFlag;

            @FlaggedApi("test.pkg.FLAG_MY_FLAG")
            public class JavaTest {
                @FlaggedApi("FLAG_MY_FLAG")
                class Foo {
                    public void someMethod() { }
                }

                @RequiresFlag("test.pkg.FLAG_MY_FLAG")
                class Bar {
                    @RequiresFlag("FLAG_MY_FLAG")
                    public void someMethod() { }
                }
            }
            """
          )
          .indented(),
        flaggedApiAnnotationStub,
        requiresFlagAnnotationStub,
      )
      .run()
      .expect(
        """
        src/test/pkg/JavaTest.java:6: Error: @FlaggedApi should specify an actual flag constant; raw strings are discouraged [FlagAsRawString]
        @FlaggedApi("test.pkg.FLAG_MY_FLAG")
                    ~~~~~~~~~~~~~~~~~~~~~~~
        src/test/pkg/JavaTest.java:13: Error: @RequiresFlag should specify an actual flag constant; raw strings are discouraged [FlagAsRawString]
            @RequiresFlag("test.pkg.FLAG_MY_FLAG")
                          ~~~~~~~~~~~~~~~~~~~~~~~
        src/test/pkg/JavaTest.java:8: Error: Invalid @FlaggedApi descriptor; should be package.name [FlaggedApi]
            @FlaggedApi("FLAG_MY_FLAG")
                        ~~~~~~~~~~~~~~
        src/test/pkg/JavaTest.java:15: Error: Invalid @RequiresFlag descriptor; should be package.name [FlaggedApi]
                @RequiresFlag("FLAG_MY_FLAG")
                              ~~~~~~~~~~~~~~
        4 errors
        """
          .trimIndent()
      )
  }

  fun testTypedefs() {
    // Test case for b/316198280 -- don't flag Typedef references
    lint()
      .files(
        java(
          """
          package test.pkg;

          public final class Flags {
              public static final String FLAG_MY_FLAG = "myFlag";
              public static boolean myFlag() { return true; }
          }
          """
        ),
        java(
            """
            package test.pkg;
            import android.annotation.RequiresFlag;
            @RequiresFlag(Flags.FLAG_MY_FLAG)
            public final class Constants {
              public static final int MY_INT_CONSTANT = 1;
              public static final int MY_LONG_CONSTANT = 1L;
              public static final int MY_STRING_CONSTANT = "1";
            }
            """
          )
          .indented(),
        kotlin(
          """
          package test.pkg
          import androidx.annotation.IntDef
          import androidx.annotation.LongDef
          import androidx.annotation.StringDef
          import test.pkg.Constants.MY_INT_CONSTANT
          import test.pkg.Constants.MY_LONG_CONSTANT
          import test.pkg.Constants.MY_STRING_CONSTANT

          @IntDef(MY_INT_CONSTANT)
          @Retention(AnnotationRetention.SOURCE)
          annotation class MyKotlinTypeDe1

          @StringDef(Constants.MY_STRING_CONSTANT)
          @Retention(AnnotationRetention.SOURCE)
          annotation class MyKotlinTypeDef2

          @LongDef(MY_LONG_CONSTANT)
          @Retention(AnnotationRetention.SOURCE)
          annotation class MyKotlinTypeDef3
          """
        ),
        java(
            """
            package test.pkg;
            import androidx.annotation.IntDef;
            import test.pkg.Constants.MY_INT_CONSTANT;

            public class JavaTest {
                @IntDef({
                    STATUS_AVAILABLE, MY_INT_CONSTANT, STATUS_UNAVAILABLE
                })
                @Retention(RetentionPolicy.SOURCE)
                public @interface Status {
                }
                public static final int STATUS_AVAILABLE = 1;
                public static final int STATUS_UNAVAILABLE = 3;
            }
            """
          )
          .indented(),
        requiresFlagAnnotationStub,
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expectClean()
  }

  fun testUsingCommandLineFlag() {
    // Ensure that the --include-aosp-issues flag pulls this check in
    // (and that without it, it's not included)
    val xmlFile = File.createTempFile("api-versions", "xml")
    xmlFile.writeText(
      """
      <api version="4">
        <class name="java/lang/Object" since="2">
          <method name="&lt;init>()V"/>
        </class>
        <class name="test/api/MyApi" since="10000">
          <extends name="java/lang/Object"/>
          <method name="&lt;init>()V"/>
          <method name="apiMethod()V"/>
          <field name="apiField"/>
        </class>
      </api>
      """
        .trimIndent()
    )

    ApiLookupTest.clearApiLookupCache()
    val oldDb = System.getProperty("LINT_API_DATABASE")
    try {
      System.setProperty("LINT_API_DATABASE", xmlFile.path)

      val project =
        getProjectDir(
          null,
          java(
              """
            package test.api;
            import android.annotation.RequiresFlag;
            import com.example.foobar.Flags;

            @RequiresFlag(Flags.FLAG_FOOBAR)
            public class MyApi {
              public void apiMethod() { }
              public int apiField = 42;
            }
            """
            )
            .indented(),
          java(
              """
            package test.pkg;
            import test.api.MyApi;
            import com.example.foobar.Flags;

            public class Test {
              public void test(MyApi api) {
                if (Flags.foobar()) {
                  api.apiMethod(); // OK
                  int val = api.apiField; // OK
                }
                api.apiMethod(); // ERROR 1
                int val = api.apiField; // ERROR 2
                Object o = MyApi.class; // ERROR 3
              }
            }
            """
            )
            .indented(),
          // Generated
          java(
              """
            package com.example.foobar;

            public class Flags {
                public static final String FLAG_FOOBAR = "foobar";
                public static boolean foobar() { return true; }
            }
            """
            )
            .indented(),
          requiresFlagAnnotationStub,
        )

      // No warnings by default
      MainTest.checkDriver(
        "No issues found.",
        "",
        // Expected exit code
        LintCliFlags.ERRNO_SUCCESS,
        arrayOf("-q", "--check", "FlaggedApi", "--disable", "LintError", project.path),
        null,
        null,
      )

      // No warnings by default
      MainTest.checkDriver(
        """
        src/test/pkg/Test.java:11: Error: Method apiMethod() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method test with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
            api.apiMethod(); // ERROR 1
            ~~~~~~~~~~~~~~~
        src/test/pkg/Test.java:12: Error: Field apiField is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method test with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
            int val = api.apiField; // ERROR 2
                          ~~~~~~~~
        src/test/pkg/Test.java:13: Error: Class MyApi is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method test with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
            Object o = MyApi.class; // ERROR 3
                       ~~~~~~~~~~~
        3 errors
        """
          .trimIndent(),
        "",
        // Expected exit code
        LintCliFlags.ERRNO_ERRORS,
        arrayOf("--include-aosp-issues", "--exit-code", "-q", "--check", "FlaggedApi", "--disable", "LintError", project.path),
        null,
        null,
      )

      // project.xml checks
      @Language("XML") val root = project
      val sdk = TestUtils.getSdk().toFile()
      val descriptor =
        """
        <project>
        <root dir="$root" />
        <sdk dir='$sdk'/>
        <module name="App:App" android="true" kotlinPlatforms="JVM [1.8]">
          <manifest file="AndroidManifest.xml" />
          <src file="src/test/api/MyApi.java" />
          <src file="src/test/pkg/Test.java" />
          <src file="src/android/annotation/RequiresFlag.java" />
          <src file="src/com/example/foobar/Flags.java" />
        </module>
        </project>
        """
          .trimIndent()

      val projectXml = File(project, "project.xml")
      projectXml.writeText(descriptor)

      MainTest.checkDriver(
        """
        src/test/pkg/Test.java:11: Error: Method apiMethod() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method test with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
            api.apiMethod(); // ERROR 1
            ~~~~~~~~~~~~~~~
        src/test/pkg/Test.java:12: Error: Field apiField is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method test with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
            int val = api.apiField; // ERROR 2
                          ~~~~~~~~
        src/test/pkg/Test.java:13: Error: Class MyApi is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method test with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
            Object o = MyApi.class; // ERROR 3
                       ~~~~~~~~~~~
        3 errors
        """
          .trimIndent(),
        "",
        // Expected exit code
        LintCliFlags.ERRNO_ERRORS,
        arrayOf("--exit-code", "-q", "--check", "FlaggedApi", "--disable", "LintError", "--project", projectXml.path),
        null,
        null,
      )

      // Redundantly also add the --include-aosp-issues to verify that we don't duplicate the warnings
      MainTest.checkDriver(
        """
        src/test/pkg/Test.java:11: Error: Method apiMethod() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method test with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
            api.apiMethod(); // ERROR 1
            ~~~~~~~~~~~~~~~
        src/test/pkg/Test.java:12: Error: Field apiField is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method test with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
            int val = api.apiField; // ERROR 2
                          ~~~~~~~~
        src/test/pkg/Test.java:13: Error: Class MyApi is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method test with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
            Object o = MyApi.class; // ERROR 3
                       ~~~~~~~~~~~
        3 errors
        """
          .trimIndent(),
        "",
        // Expected exit code
        LintCliFlags.ERRNO_ERRORS,
        arrayOf(
          "--exit-code",
          "--include-aosp-issues",
          "-q",
          "--check",
          "FlaggedApi",
          "--disable",
          "LintError",
          "--project",
          projectXml.path,
        ),
        null,
        null,
      )

      // Don't enable it if it's not an Android build
      projectXml.writeText(descriptor.replace("""android="true"""", """android="false""""))

      MainTest.checkDriver(
        """
        No issues found.
        """
          .trimIndent(),
        "",
        // Expected exit code
        LintCliFlags.ERRNO_SUCCESS,
        arrayOf("--exit-code", "-q", "--check", "FlaggedApi", "--disable", "LintError", "--project", projectXml.path),
        null,
        null,
      )
    } finally {
      if (oldDb != null) System.setProperty("LINT_API_DATABASE", oldDb) else System.clearProperty("LINT_API_DATABASE")
      ApiLookupTest.clearApiLookupCache()
      xmlFile.delete()
    }
  }

  fun testExportedFlags() {
    // Regression test for b/404565190
    lint()
      .files(
        java(
            """
            package test.api;
            import android.annotation.RequiresFlag;
            import com.example.foobar.Flags;

            @RequiresFlag(Flags.FLAG_FOOBAR)
            public class MyApi {
              public void apiMethod() { }
              public int apiField = 42;
            }
            """
          )
          .indented(),
        java(
            """
            package test.pkg;
            import test.api.MyApi;
            import com.example.foobar.ExportedFlags;

            public class Test {
              public void test(MyApi api) {
                if (ExportedFlags.foobar()) {
                  api.apiMethod(); // OK
                  int val = api.apiField; // OK
                }
                api.apiMethod(); // ERROR 1
                int val = api.apiField; // ERROR 2
                Object o = MyApi.class; // ERROR 3
              }
            }
            """
          )
          .indented(),
        // Generated
        java(
            """
            package com.example.foobar;

            public class Flags {
                public static final String FLAG_FOOBAR = "com.example.foobar.foobar";
                public static boolean foobar() { return true; }
            }
            """
          )
          .indented(),
        java(
            """
            package com.example.foobar;

            public class ExportedFlags {
                public static final String FLAG_FOOBAR = "com.example.foobar.foobar";
                public static boolean foobar() { return true; }
            }
            """
          )
          .indented(),
        requiresFlagAnnotationStub,
      )
      .run()
      .expect(
        """
        src/test/pkg/Test.java:11: Error: Method apiMethod() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method test with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
            api.apiMethod(); // ERROR 1
            ~~~~~~~~~~~~~~~
        src/test/pkg/Test.java:12: Error: Field apiField is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method test with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
            int val = api.apiField; // ERROR 2
                          ~~~~~~~~
        src/test/pkg/Test.java:13: Error: Class MyApi is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method test with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
            Object o = MyApi.class; // ERROR 3
                       ~~~~~~~~~~~
        3 errors
        """
      )
  }

  fun testFlaggedApiAppearsInApiVersionsXml() {
    // Regression test for b/437399045
    ApiLookupTest.runLintWithCustomLookup(
        """
        <api version="4">
          <class name="java/lang/Object" since="2">
            <method name="&lt;init>()V"/>
            <method name="equals(Ljava/lang/Object;)Z"/>
            <method name="hashCode()I"/>
            <method name="toString()Ljava/lang/String;"/>
          </class>
          <class name="test/api/FooManager" since="30">
            <extends name="java/lang/Object"/>
            <method name="&lt;init>()V"/>
            <method name="someMethod()V" since="35"/>
            <method name="newUnfinalizedMethod()V" since="10000"/>
            <method name="newUnflaggedUnfinalizedMethod()V" since="10000"/>
            <method name="newFinalizedMethod()V" since="37"/>
          </class>
        </api>
        """,
        false,
        {
          lint()
            .files(
              manifest().minSdk(30),
              // Use binary stub for the API file since lint's API check
              // ignores API elements found in source files
              binaryStub(
                "libs/api.jar",
                java(
                    """
                    package test.api;
                    import android.annotation.RequiresFlag;
                    import com.example.foobar.Flags;

                    class FooManager {
                       void someMethod();
                       @RequiresFlag(Flags.FLAG_FOOBAR)
                       void newUnfinalizedMethod();
                       @RequiresFlag(Flags.FLAG_FOOBAR)
                       void newFinalizedMethod();
                       void newUnflaggedUnfinalizedMethod();
                    }
                    """
                  )
                  .indented(),
                // Generated
                java(
                    """
                    package com.example.foobar;
                    import androidx.annotation.ChecksSdkIntAtLeast;

                    public class Flags {
                        public static final String FLAG_FOOBAR = "com.example.foobar.foobar";
                        @ChecksSdkIntAtLeast(api=37)
                        public static boolean foobar() { return true; }
                    }
                    """
                  )
                  .indented(),
                requiresFlagAnnotationStub,
                TestFiles.java(
                    """
                    package androidx.annotation;
                    import static java.lang.annotation.ElementType.FIELD;
                    import static java.lang.annotation.ElementType.METHOD;
                    import static java.lang.annotation.RetentionPolicy.CLASS;
                    import java.lang.annotation.Documented;
                    import java.lang.annotation.Retention;
                    import java.lang.annotation.Target;
                    @Documented
                    @Retention(CLASS)
                    @Target({METHOD, FIELD})
                    public @interface ChecksSdkIntAtLeast {
                        int api() default -1;
                        String codename() default "";
                        int parameter() default -1;
                        int lambda() default -1;
                        int extension() default 0;
                    }
                    """
                  )
                  .indented(),
              ),
              // Usage
              java(
                  """
                  package test.pkg;
                  import test.api.FooManager;
                  import com.example.foobar.Flags;
                  import android.os.Build;

                  public class Test {
                    public void test(FooManager fooManager) {
                      // Flagged API not yet finalized: should *only* be reported as FlaggedApi:
                      fooManager.newUnfinalizedMethod(); // ERROR 1 (FlaggedApi)

                      if (Flags.foobar()) {
                        fooManager.newUnfinalizedMethod(); // OK 1: properly checked by flag
                        fooManager.newFinalizedMethod(); // OK 2, thanks to @ChecksSdkIntAtLeast(37)
                      }

                      if (Build.VERSION.SDK_INT >= 37) {
                        fooManager.someMethod(); // OK 3
                        fooManager.newFinalizedMethod(); // OK 4
                        // Unfinalized API: should only be reported as FlaggedApi
                        fooManager.newUnfinalizedMethod(); // ERROR 2 (FlaggedAPi)
                      }

                      // Finalized API; should only be reported as NewApi
                      fooManager.newFinalizedMethod(); // ERROR 3 (NewApi)
                      // Not flagged API (just flagged by NewApi)
                      fooManager.someMethod(); // ERROR 4 (NewApi)

                      fooManager.newUnflaggedUnfinalizedMethod(); // ERROR 5
                      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.CUR_DEVELOPMENT) {
                        fooManager.newUnflaggedUnfinalizedMethod(); // OK 5
                      }
                    }
                  }
                  """
                )
                .indented(),
              requiresFlagAnnotationStub,
            )
        },
        FlaggedApiDetector.ISSUE,
        ApiDetector.UNSUPPORTED,
        ApiDetector.INLINED,
        ApiDetector.OBSOLETE_SDK,
      )
      .expect(
        """
        src/test/pkg/Test.java:9: Error: Method newUnfinalizedMethod() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method test with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
            fooManager.newUnfinalizedMethod(); // ERROR 1 (FlaggedApi)
            ~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~
        src/test/pkg/Test.java:20: Error: Method newUnfinalizedMethod() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method test with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
              fooManager.newUnfinalizedMethod(); // ERROR 2 (FlaggedAPi)
              ~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~
        src/test/pkg/Test.java:24: Error: Call requires API level 37 (current min is 30): test.api.FooManager#newFinalizedMethod [NewApi]
            fooManager.newFinalizedMethod(); // ERROR 3 (NewApi)
                       ~~~~~~~~~~~~~~~~~~
        src/test/pkg/Test.java:26: Error: Call requires API level 35 (current min is 30): test.api.FooManager#someMethod [NewApi]
            fooManager.someMethod(); // ERROR 4 (NewApi)
                       ~~~~~~~~~~
        src/test/pkg/Test.java:28: Error: Call requires API level CUR_DEVELOPMENT/10000 (current min is 30): test.api.FooManager#newUnflaggedUnfinalizedMethod [NewApi]
            fooManager.newUnflaggedUnfinalizedMethod(); // ERROR 5
                       ~~~~~~~~~~~~~~~~~~~~~~~~~~~~~
        5 errors
        """
      )
  }

  fun testBaseline() {
    // Verify that old baselines (with @FlaggedApi in message) are still accepted
    lint()
      .files(
        java(
            """
            package test.pkg;
            import test.api.MyApi;

            public class Test {
              public void test(MyApi api) {
                api.apiMethod();
              }
            }
            """
          )
          .indented(),
        java(
            """
            package test.api;
            import android.annotation.FlaggedApi;
            import com.example.foobar.Flags;

            @RequiresFlag(Flags.FLAG_FOOBAR)
            public class MyApi {
              public void apiMethod() { }
            }
            """
          )
          .indented(),
        java(
            """
            package com.example.foobar;
            public class Flags {
                public static final String FLAG_FOOBAR = "com.example.foobar.foobar";
                public static boolean foobar() { return true; }
            }
            """
          )
          .indented(),
        flaggedApiAnnotationStub,
        requiresFlagAnnotationStub,
      )
      .baseline(
        xml(
          "lint-baseline.xml",
          """
          <issues format="5">
              <issue
                  id="FlaggedApi"
                  message="Method apiMethod() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method test with @FlaggedApi(Flags.FLAG_FOOBAR) to transfer requirement to caller)"
                  errorLine1="    api.apiMethod();"
                  errorLine2="    ~~~~~~~~~~~~~~~">
                  <location
                      file="src/test/pkg/Test.java"
                      line="6"/>
              </issue>
          </issues>
          """,
        )
      )
      .run()
      .expectClean()
  }

  fun testBaselineNewFormat() {
    // Verify that new baselines (with @RequiresFlag in message) are also accepted
    lint()
      .files(
        java(
            """
            package test.pkg;
            import test.api.MyApi;

            public class Test {
              public void test(MyApi api) {
                api.apiMethod();
              }
            }
            """
          )
          .indented(),
        java(
            """
            package test.api;
            import android.annotation.RequiresFlag;
            import com.example.foobar.Flags;

            @RequiresFlag(Flags.FLAG_FOOBAR)
            public class MyApi {
              public void apiMethod() { }
            }
            """
          )
          .indented(),
        java(
            """
            package com.example.foobar;
            public class Flags {
                public static final String FLAG_FOOBAR = "com.example.foobar.foobar";
                public static boolean foobar() { return true; }
            }
            """
          )
          .indented(),
        flaggedApiAnnotationStub,
        requiresFlagAnnotationStub,
      )
      .baseline(
        xml(
          "lint-baseline.xml",
          """
          <issues format="5">
              <issue
                  id="FlaggedApi"
                  message="Method apiMethod() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method test with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller)"
                  errorLine1="    api.apiMethod();"
                  errorLine2="    ~~~~~~~~~~~~~~~">
                  <location
                      file="src/test/pkg/Test.java"
                      line="6"/>
              </issue>
          </issues>
          """,
        )
      )
      .run()
      .expectClean()
  }

  fun testBaselineLegacyPackageSegmentClassName() {
    // Verify that existing baselines recorded before falling back to "Flags" (which used the
    // lowercase package segment or empty prefix when Flags was absent from the classpath) still
    // match both @RequiresFlag and @FlaggedApi baseline messages.
    lint()
      .files(
        binaryStub(
          "libs/api.jar",
          stubSources =
            listOf(
              java(
                  """
                  package test.api;
                  import android.annotation.RequiresFlag;

                  public class LibApi {
                    @RequiresFlag("com.example.foobar.foobar")
                    public void libMethod1() {}

                    @RequiresFlag("com.example.foobar.foobar")
                    public void libMethod2() {}

                    @RequiresFlag("dotless_flag")
                    public void dotlessApi() {}

                    @RequiresFlag(".leading_dot")
                    public void leadingDotApi() {}
                  }
                  """
                )
                .indented()
            ),
          compileOnly = listOf(requiresFlagAnnotationStub),
        ),
        java(
            """
            package test.pkg;
            import test.api.LibApi;

            public class Test {
              public void test(LibApi api) {
                api.libMethod1();
                api.libMethod2();
                api.dotlessApi();
                api.leadingDotApi();
              }
            }
            """
          )
          .indented(),
      )
      .baseline(
        xml(
          "lint-baseline.xml",
          """
          <issues format="5">
              <issue
                  id="FlaggedApi"
                  message="Method libMethod1() is a flagged API and should be inside an if (foobar.foobar()) check (or annotate the surrounding method test with @RequiresFlag(foobar.foobar) to transfer requirement to caller)"
                  errorLine1="    api.libMethod1();"
                  errorLine2="    ~~~~~~~~~~~~~~~~">
                  <location
                      file="src/test/pkg/Test.java"
                      line="6"/>
              </issue>
              <issue
                  id="FlaggedApi"
                  message="Method libMethod2() is a flagged API and should be inside an if (foobar.foobar()) check (or annotate the surrounding method test with @FlaggedApi(foobar.foobar) to transfer requirement to caller)"
                  errorLine1="    api.libMethod2();"
                  errorLine2="    ~~~~~~~~~~~~~~~~">
                  <location
                      file="src/test/pkg/Test.java"
                      line="7"/>
              </issue>
              <issue
                  id="FlaggedApi"
                  message="Method dotlessApi() is a flagged API and should be inside an if (dotless_flag.dotlessFlag()) check (or annotate the surrounding method test with @RequiresFlag(dotless_flag.dotless_flag) to transfer requirement to caller)"
                  errorLine1="    api.dotlessApi();"
                  errorLine2="    ~~~~~~~~~~~~~~~~">
                  <location
                      file="src/test/pkg/Test.java"
                      line="8"/>
              </issue>
              <issue
                  id="FlaggedApi"
                  message="Method leadingDotApi() is a flagged API and should be inside an if (.leadingDot()) check (or annotate the surrounding method test with @RequiresFlag(.leading_dot) to transfer requirement to caller)"
                  errorLine1="    api.leadingDotApi();"
                  errorLine2="    ~~~~~~~~~~~~~~~~~~~">
                  <location
                      file="src/test/pkg/Test.java"
                      line="9"/>
              </issue>
          </issues>
          """,
        )
      )
      .run()
      .expectClean()
  }

  fun testSameMessageLegacyPackageSegment() {
    val detector = FlaggedApiDetector()
    val newMessage =
      "Method `libMethod()` is a flagged API and should be inside an `if (Flags.foobar())` check " +
        "(or annotate the surrounding method `test` with `@RequiresFlag(Flags.foobar) to transfer requirement to caller`)"

    assertTrue(
      detector.sameMessage(
        FlaggedApiDetector.ISSUE,
        new = newMessage,
        old =
          "Method libMethod() is a flagged API and should be inside an if (foobar.foobar()) check " +
            "(or annotate the surrounding method test with @RequiresFlag(foobar.foobar) to transfer requirement to caller)",
      )
    )
    assertTrue(
      detector.sameMessage(
        FlaggedApiDetector.ISSUE,
        new = newMessage,
        old =
          "Method libMethod() is a flagged API and should be inside an if (foobar.foobar()) check " +
            "(or annotate the surrounding method test with @FlaggedApi(foobar.foobar) to transfer requirement to caller)",
      )
    )
    assertTrue(
      detector.sameMessage(
        FlaggedApiDetector.ISSUE,
        new = newMessage,
        old =
          "Method `libMethod()` is a flagged API and should be inside an `if (.foobar())` check " +
            "(or annotate the surrounding method `test` with `@RequiresFlag(.foobar) to transfer requirement to caller`)",
      )
    )
    assertFalse(
      detector.sameMessage(
        FlaggedApiDetector.ISSUE,
        new = newMessage,
        old =
          "Method libMethod() is a flagged API and should be inside an if (foobar.otherFlag()) check " +
            "(or annotate the surrounding method test with @RequiresFlag(foobar.other_flag) to transfer requirement to caller)",
      )
    )
    assertFalse(
      detector.sameMessage(
        FlaggedApiDetector.ISSUE,
        new = newMessage,
        old =
          "Method libMethod() is a flagged API and should be inside an if (ExportedFlags.foobar()) check " +
            "(or annotate the surrounding method test with @RequiresFlag(ExportedFlags.foobar) to transfer requirement to caller)",
      )
    )
    assertFalse(
      detector.sameMessage(
        FlaggedApiDetector.ISSUE,
        new = newMessage,
        old =
          "Method otherMethod() is a flagged API and should be inside an if (foobar.foobar()) check " +
            "(or annotate the surrounding method test with @RequiresFlag(foobar.foobar) to transfer requirement to caller)",
      )
    )
  }

  fun testRequiresFlagAnnotatedSurroundingClass() {
    lint()
      .files(
        java(
            """
            package test.api;
            import android.annotation.RequiresFlag;
            import com.example.foobar.Flags;

            public class MyApi {
              @RequiresFlag(Flags.FLAG_FOOBAR)
              public void apiMethod() { }
            }
            """
          )
          .indented(),
        java(
            """
            package test.pkg;
            import test.api.MyApi;
            import com.example.foobar.Flags;
            import android.annotation.RequiresFlag;

            @RequiresFlag(Flags.FLAG_FOOBAR)
            public class Test {
              public void test(MyApi api) {
                  api.apiMethod(); // OK: class is annotated
              }
            }
            """
          )
          .indented(),
        // Generated
        java(
            """
            package com.example.foobar;

            public class Flags {
                public static final String FLAG_FOOBAR = "com.example.foobar.foobar";
                public static boolean foobar() { return true; }
            }
            """
          )
          .indented(),
        requiresFlagAnnotationStub,
      )
      .run()
      .expectClean()
  }

  fun testMultiSdkFlaggedApiBacksOff() {
    val apiXml =
      """
      <api version="4">
        <class name="java/lang/Object" since="2">
          <method name="&lt;init>()V"/>
        </class>
        <class name="test/api/FooManager" since="35" sdks="34:12,35:12,0:35">
          <extends name="java/lang/Object"/>
          <method name="&lt;init>()V"/>
          <method name="methodSameAsClass()V" />
          <method name="methodFinalizedInPlatformAndExtension()V" since="36" sdks="34:15,35:15,36:15,0:36" />
          <method name="methodFinalizedInExtension()V" since="10000" sdks="34:22,35:22,36:22,37:22,0:10000" />
          <method name="methodNotFinalized()V" since="10000" sdks="0:10000" />
        </class>
      </api>
      """
        .trimIndent()

    ApiLookupTest.runLintWithCustomLookup(
        apiXml,
        false,
        {
          super.lint()
            .files(
              com.android.tools.lint.checks.infrastructure.TestFiles.xml(
                  "AndroidManifest.xml",
                  """
                <manifest xmlns:android="http://schemas.android.com/apk/res/android"
                    package="test.pkg">
                        <uses-sdk android:minSdkVersion="34" android:targetSdkVersion="34">
                          <extension-sdk android:sdkVersion="34" android:minExtensionVersion="22" />
                        </uses-sdk>
                </manifest>
                """,
                )
                .indented(),
              binaryStub(
                "libs/api.jar",
                java(
                    """
                    package test.api;

                    public class FooManager {
                       @android.annotation.RequiresFlag("com.example.foobar.Flags.FLAG_SAME_AS_CLASS")
                       public void methodSameAsClass() { }
                       @android.annotation.RequiresFlag("com.example.foobar.Flags.FLAG_FINALIZED_IN_PLATFORM_AND_EXTENSION")
                       public void methodFinalizedInPlatformAndExtension() { }
                       @android.annotation.RequiresFlag("com.example.foobar.Flags.FLAG_FINALIZED_IN_EXTENSION")
                       public void methodFinalizedInExtension() { }
                       @android.annotation.RequiresFlag("com.example.foobar.Flags.FLAG_NOT_FINALIZED")
                       public void methodNotFinalized() { }
                    }
                    """
                  )
                  .indented(),
              ),
              java(
                  """
                  package test.pkg;
                  import test.api.FooManager;

                  public class Test {
                    public void test(FooManager fooManager) {
                      fooManager.methodSameAsClass(); // OK 1
                      fooManager.methodFinalizedInPlatformAndExtension(); // OK 2
                      fooManager.methodFinalizedInExtension(); // OK 3
                      fooManager.methodNotFinalized(); // ERROR 1 (FlaggedApi)
                    }
                  }
                  """
                )
                .indented(),
              requiresFlagAnnotationStub,
            )
        },
        FlaggedApiDetector.ISSUE,
        ApiDetector.UNSUPPORTED,
      )
      .expect(
        """
        src/test/pkg/Test.java:9: Error: Method methodNotFinalized() is a flagged API and should be inside an if (Flags.notFinalized()) check (or annotate the surrounding method test with @RequiresFlag(Flags.FLAG_NOT_FINALIZED) to transfer requirement to caller) [FlaggedApi]
            fooManager.methodNotFinalized(); // ERROR 1 (FlaggedApi)
            ~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~
        1 errors, 0 warnings
        """
          .trimIndent()
      )
  }

  fun testFlaggedApiIgnoredForUsage() {
    lint()
      .files(
        java(
            """
            package test.api;
            import android.annotation.FlaggedApi;
            import com.example.foobar.Flags;

            @FlaggedApi(Flags.FLAG_FOOBAR)
            public class MyApi {
              public void apiMethod() { }
            }
            """
          )
          .indented(),
        java(
            """
            package test.pkg;
            import test.api.MyApi;

            public class Test {
              public void test(MyApi api) {
                api.apiMethod(); // Would be an error for @RequiresFlag, but should be ignored for @FlaggedApi
              }
            }
            """
          )
          .indented(),
        java(
            """
            package com.example.foobar;

            public class Flags {
                public static final String FLAG_FOOBAR = "foobar";
                public static boolean foobar() { return true; }
            }
            """
          )
          .indented(),
        flaggedApiAnnotationStub,
      )
      .run()
      .expectClean()
  }

  fun testClassLiteralInFlagCheck() {
    val apiXml =
      """
      <api version="4">
        <class name="java/lang/Object" since="2">
          <method name="&lt;init>()V"/>
        </class>
        <class name="test/api/MyApi" since="10000">
          <extends name="java/lang/Object"/>
          <method name="&lt;init>()V"/>
        </class>
      </api>
      """
        .trimIndent()

    ApiLookupTest.runLintWithCustomLookup(
        apiXml,
        false,
        {
          super.lint()
            .files(
              java(
                  """
                package test.api;
                import android.annotation.RequiresFlag;
                import com.example.foobar.Flags;

                @RequiresFlag(Flags.FLAG_FOOBAR)
                public class MyApi {
                }
                """
                )
                .indented(),
              java(
                  """
                package test.pkg;
                import test.api.MyApi;
                import com.example.foobar.Flags;

                public class Test {
                  public void test() {
                    if (Flags.foobar()) {
                      Object o = MyApi.class; // OK
                    }
                  }
                }
                """
                )
                .indented(),
              java(
                  """
                package com.example.foobar;

                public class Flags {
                    public static final String FLAG_FOOBAR = "com.example.foobar.foobar";
                    public static boolean foobar() { return true; }
                }
                """
                )
                .indented(),
              requiresFlagAnnotationStub,
            )
        },
        FlaggedApiDetector.ISSUE,
        ApiDetector.UNSUPPORTED,
      )
      .expectClean()
  }

  fun testVariableTypeAndCastInFlagCheck() {
    val apiXml =
      """
      <api version="4">
        <class name="java/lang/Object" since="1">
          <method name="&lt;init>()V"/>
        </class>
        <class name="test/api/ContextHint" since="10000">
          <extends name="java/lang/Object"/>
          <method name="&lt;init>()V"/>
        </class>
        <class name="test/api/BundleHint" since="10000">
          <extends name="test/api/ContextHint"/>
          <method name="&lt;init>()V"/>
        </class>
      </api>
      """
        .trimIndent()

    ApiLookupTest.runLintWithCustomLookup(
        apiXml,
        false,
        {
          super.lint()
            .files(
              java(
                  """
                package test.pkg;
                import test.api.ContextHint;
                import test.api.BundleHint;
                import com.example.foobar.Flags;

                public class JavaTest {
                  public void test(ContextHint hint, ContextHint[] hints) {
                    // Unflagged usages: should be reported as FlaggedApi
                    BundleHint b1 = (BundleHint) hint; // ERROR 1 (Java cast)
                    if (hint instanceof BundleHint) { // ERROR 2 (Java instanceof)
                    }
                    ContextHint first1 = hints[0];
                    if (first1 instanceof BundleHint) { // ERROR 3 (Java array instanceof)
                    }

                    // Flagged usages: properly guarded by flag check
                    if (Flags.foobar()) {
                      BundleHint b2 = (BundleHint) hint; // OK 1 (cast)
                      if (hint instanceof BundleHint) { // OK 2 (instanceof)
                      }
                      ContextHint first2 = hints[0];
                      if (first2 instanceof BundleHint) { // OK 3 (array instanceof)
                      }
                    }
                  }
                }
                """
                )
                .indented(),
              kotlin(
                  """
                package test.pkg
                import test.api.ContextHint
                import test.api.BundleHint
                import com.example.foobar.Flags

                class Test {
                  fun test(hint: ContextHint, hints: Array<ContextHint>) {
                    // Unflagged usages: should be reported as FlaggedApi
                    val b1 = hint as BundleHint // ERROR 4 (Kotlin cast)
                    when (hint) {
                      is BundleHint -> { // ERROR 5 (Kotlin smart cast)
                      }
                    }
                    val first1 = hints[0]
                    if (first1 is BundleHint) { // ERROR 6 (Kotlin array type check)
                    }

                    // Flagged usages: properly guarded by flag check
                    if (Flags.foobar()) {
                      val b2 = hint as BundleHint // OK 4 (cast)
                      when (hint) {
                        is BundleHint -> { // OK 5 (type check)
                        }
                      }
                      val first2 = hints[0]
                      if (first2 is BundleHint) { // OK 6 (array type check)
                      }
                    }
                  }
                }
                """
                )
                .indented(),
              java(
                  """
                package test.api;
                import android.annotation.RequiresFlag;
                import com.example.foobar.Flags;

                @RequiresFlag(Flags.FLAG_FOOBAR)
                public abstract class ContextHint {
                }
                """
                )
                .indented(),
              java(
                  """
                package test.api;
                import android.annotation.RequiresFlag;
                import com.example.foobar.Flags;

                @RequiresFlag(Flags.FLAG_FOOBAR)
                public class BundleHint extends ContextHint {
                }
                """
                )
                .indented(),
              java(
                  """
                package com.example.foobar;

                public class Flags {
                    public static final String FLAG_FOOBAR = "com.example.foobar.foobar";
                    public static boolean foobar() { return true; }
                }
                """
                )
                .indented(),
              requiresFlagAnnotationStub,
            )
        },
        FlaggedApiDetector.ISSUE,
        ApiDetector.UNSUPPORTED,
      )
      .expect(
        """
        src/test/pkg/JavaTest.java:9: Error: This is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method test with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
            BundleHint b1 = (BundleHint) hint; // ERROR 1 (Java cast)
                             ~~~~~~~~~~
        src/test/pkg/JavaTest.java:10: Error: This is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method test with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
            if (hint instanceof BundleHint) { // ERROR 2 (Java instanceof)
                                ~~~~~~~~~~
        src/test/pkg/JavaTest.java:13: Error: This is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method test with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
            if (first1 instanceof BundleHint) { // ERROR 3 (Java array instanceof)
                                  ~~~~~~~~~~
        src/test/pkg/Test.kt:9: Error: This is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method test with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
            val b1 = hint as BundleHint // ERROR 4 (Kotlin cast)
                             ~~~~~~~~~~
        src/test/pkg/Test.kt:11: Error: This is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method test with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
              is BundleHint -> { // ERROR 5 (Kotlin smart cast)
                 ~~~~~~~~~~
        src/test/pkg/Test.kt:15: Error: This is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method test with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
            if (first1 is BundleHint) { // ERROR 6 (Kotlin array type check)
                          ~~~~~~~~~~
        6 errors
        """
      )
  }

  fun testLogicalAndOrder() {
    lint()
      .files(
        java(
            """
            package test.api;
            import android.annotation.RequiresFlag;
            import com.example.foobar.Flags;

            public class MyApi {
              @RequiresFlag(Flags.FLAG_FOOBAR)
              public boolean apiMethod() { return true; }
            }
            """
          )
          .indented(),
        java(
            """
            package test.pkg;
            import test.api.MyApi;
            import com.example.foobar.Flags;

            public class Test {
              public void test(MyApi api) {
                if (api.apiMethod() && Flags.foobar()) { // ERROR
                }
                if (Flags.foobar() && api.apiMethod()) { // OK
                }
              }
            }
            """
          )
          .indented(),
        requiresFlagAnnotationStub,
        java(
            """
            package com.example.foobar;
            public class Flags {
                public static boolean foobar() { return true; }
                public static final String FLAG_FOOBAR = "com.example.foobar.foobar";
            }
            """
          )
          .indented(),
      )
      .run()
      .expect(
        """
        src/test/pkg/Test.java:7: Error: Method apiMethod() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method test with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
            if (api.apiMethod() && Flags.foobar()) { // ERROR
                ~~~~~~~~~~~~~~~
        1 errors, 0 warnings
        """
      )
  }

  private fun lintWithMinimalApiDatabase(vararg files: TestFile) =
    ApiLookupTest.runLintWithCustomLookup(
      """
      <api version="4">
        <class name="java/lang/Object" since="1">
          <method name="&lt;init>()V"/>
        </class>
      </api>
      """
        .trimIndent(),
      false,
      { super.lint().files(*files) },
      FlaggedApiDetector.ISSUE,
    )

  private val helperFlagsStub: TestFile =
    java(
        """
        package com.example.foobar;

        public class Flags {
          public static final String FLAG_FOOBAR = "com.example.foobar.foobar";
          public static boolean foobar() { return true; }
        }
        """
      )
      .indented()

  private val compiledLibHelperSources: List<TestFile> =
    listOf(
      java(
          """
          package test.lib;
          import android.annotation.RequiresFlag;
          import com.example.foobar.Flags;

          public class LibHelper {
            @RequiresFlag(Flags.FLAG_FOOBAR)
            public void libMethod() {}
          }
          """
        )
        .indented(),
      java(
          """
          package test.lib;
          import android.annotation.RequiresFlag;
          import com.example.foobar.Flags;

          @RequiresFlag(Flags.FLAG_FOOBAR)
          public class LibFlaggedClass {
            public void work() {}
          }
          """
        )
        .indented(),
    )

  fun testRequiresFlagHelperNotInApiDatabase() {
    lintWithMinimalApiDatabase(
        java(
            """
            package test.pkg;
            import com.example.foobar.Flags;

            public class Helper {
              @android.annotation.RequiresFlag(Flags.FLAG_FOOBAR)
              public void helperMethod() {}

              @androidx.annotation.RequiresFlag(Flags.FLAG_FOOBAR)
              public int helperField = 1;
            }
            """
          )
          .indented(),
        java(
            """
            package test.pkg;
            import com.example.foobar.Flags;

            public class JavaCaller {
              public void test(Helper helper) {
                if (Flags.foobar()) {
                  helper.helperMethod(); // OK
                  int ok = helper.helperField; // OK
                }
                helper.helperMethod(); // ERROR 1
                int bad = helper.helperField; // ERROR 2
              }
            }
            """
          )
          .indented(),
        kotlin(
            """
            package test.pkg
            import com.example.foobar.Flags

            class KotlinCaller {
              fun test(helper: Helper) {
                if (Flags.foobar()) {
                  helper.helperMethod() // OK
                  val ok = helper.helperField // OK
                }
                helper.helperMethod() // ERROR 3
                val bad = helper.helperField // ERROR 4
              }
            }
            """
          )
          .indented(),
        helperFlagsStub,
        requiresFlagAnnotationStub,
        androidxRequiresFlagAnnotationStub,
      )
      .expect(
        """
        src/test/pkg/JavaCaller.java:10: Error: Method helperMethod() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method test with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
            helper.helperMethod(); // ERROR 1
            ~~~~~~~~~~~~~~~~~~~~~
        src/test/pkg/JavaCaller.java:11: Error: Field helperField is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method test with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
            int bad = helper.helperField; // ERROR 2
                             ~~~~~~~~~~~
        src/test/pkg/KotlinCaller.kt:10: Error: Method helperMethod() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method test with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
            helper.helperMethod() // ERROR 3
            ~~~~~~~~~~~~~~~~~~~~~
        src/test/pkg/KotlinCaller.kt:11: Error: Field helperField is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method test with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
            val bad = helper.helperField // ERROR 4
                             ~~~~~~~~~~~
        4 errors
        """
      )
  }

  fun testClassLevelRequiresFlagHelperNotInApiDatabase() {
    lintWithMinimalApiDatabase(
        java(
            """
            package test.pkg;
            import android.annotation.RequiresFlag;
            import com.example.foobar.Flags;

            @RequiresFlag(Flags.FLAG_FOOBAR)
            public class ImplicitCtorHelper {
              public void doWork() {}
              public int value = 1;
            }
            """
          )
          .indented(),
        java(
            """
            package test.pkg;
            import android.annotation.RequiresFlag;
            import com.example.foobar.Flags;

            @RequiresFlag(Flags.FLAG_FOOBAR)
            public class ExplicitCtorHelper {
              public ExplicitCtorHelper() {}
            }
            """
          )
          .indented(),
        java(
            """
            package test.pkg;
            import android.annotation.RequiresFlag;
            import com.example.foobar.Flags;

            public class Caller {
              public void test() {
                if (Flags.foobar()) {
                  ImplicitCtorHelper ok1 = new ImplicitCtorHelper(); // OK
                  ok1.doWork(); // OK
                  int ok2 = ok1.value; // OK
                  Object ok3 = ImplicitCtorHelper.class; // OK
                  ExplicitCtorHelper ok4 = new ExplicitCtorHelper(); // OK
                }
                ImplicitCtorHelper bad1 = new ImplicitCtorHelper(); // ERROR 1
                bad1.doWork(); // ERROR 2
                int bad2 = bad1.value; // ERROR 3
                Object bad3 = ImplicitCtorHelper.class; // ERROR 4
                ExplicitCtorHelper bad4 = new ExplicitCtorHelper(); // ERROR 5
              }

              public static class UnguardedSubHelper extends ImplicitCtorHelper {} // ERROR 6

              @RequiresFlag(Flags.FLAG_FOOBAR)
              public static class GuardedSubHelper extends ImplicitCtorHelper {} // OK
            }
            """
          )
          .indented(),
        helperFlagsStub,
        requiresFlagAnnotationStub,
      )
      .expect(
        """
        src/test/pkg/Caller.java:14: Error: Method ImplicitCtorHelper() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method test with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
            ImplicitCtorHelper bad1 = new ImplicitCtorHelper(); // ERROR 1
                                      ~~~~~~~~~~~~~~~~~~~~~~~~
        src/test/pkg/Caller.java:15: Error: Method doWork() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method test with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
            bad1.doWork(); // ERROR 2
            ~~~~~~~~~~~~~
        src/test/pkg/Caller.java:16: Error: Field value is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method test with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
            int bad2 = bad1.value; // ERROR 3
                            ~~~~~
        src/test/pkg/Caller.java:17: Error: Class ImplicitCtorHelper is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method test with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
            Object bad3 = ImplicitCtorHelper.class; // ERROR 4
                          ~~~~~~~~~~~~~~~~~~~~~~~~
        src/test/pkg/Caller.java:18: Error: Method ExplicitCtorHelper() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method test with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
            ExplicitCtorHelper bad4 = new ExplicitCtorHelper(); // ERROR 5
                                      ~~~~~~~~~~~~~~~~~~~~~~~~
        src/test/pkg/Caller.java:21: Error: This is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method ? with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
          public static class UnguardedSubHelper extends ImplicitCtorHelper {} // ERROR 6
                                                         ~~~~~~~~~~~~~~~~~~
        6 errors
        """
      )
  }

  fun testCompiledRequiresFlagHelperNotInApiDatabase() {
    lintWithMinimalApiDatabase(
        binaryStub(
          "libs/helper.jar",
          stubSources = compiledLibHelperSources + listOf(helperFlagsStub, requiresFlagAnnotationStub),
        ),
        java(
            """
            package test.pkg;
            import com.example.foobar.Flags;
            import test.lib.LibFlaggedClass;
            import test.lib.LibHelper;

            public class Caller {
              public void test(LibHelper helper) {
                if (Flags.foobar()) {
                  helper.libMethod(); // OK
                  LibFlaggedClass ok = new LibFlaggedClass(); // OK
                  ok.work(); // OK
                }
                helper.libMethod(); // ERROR 1
                LibFlaggedClass bad = new LibFlaggedClass(); // ERROR 2
                bad.work(); // ERROR 3
              }
            }
            """
          )
          .indented(),
      )
      .expect(
        """
        src/test/pkg/Caller.java:13: Error: Method libMethod() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method test with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
            helper.libMethod(); // ERROR 1
            ~~~~~~~~~~~~~~~~~~
        src/test/pkg/Caller.java:14: Error: Method LibFlaggedClass() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method test with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
            LibFlaggedClass bad = new LibFlaggedClass(); // ERROR 2
                                  ~~~~~~~~~~~~~~~~~~~~~
        src/test/pkg/Caller.java:15: Error: Method work() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method test with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
            bad.work(); // ERROR 3
            ~~~~~~~~~~
        3 errors
        """
      )
  }

  fun testCompiledRequiresFlagHelperWithoutFlagsOnClasspath() {
    lintWithMinimalApiDatabase(
        binaryStub(
          "libs/helper.jar",
          stubSources = compiledLibHelperSources,
          compileOnly = listOf(helperFlagsStub, requiresFlagAnnotationStub),
        ),
        java(
            """
            package test.pkg;
            import test.lib.LibFlaggedClass;
            import test.lib.LibHelper;

            public class Caller {
              public void test(LibHelper helper) {
                helper.libMethod(); // ERROR 1
                LibFlaggedClass bad = new LibFlaggedClass(); // ERROR 2
                bad.work(); // ERROR 3
              }
            }
            """
          )
          .indented(),
      )
      .expect(
        """
        src/test/pkg/Caller.java:7: Error: Method libMethod() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method test with @RequiresFlag(Flags.foobar) to transfer requirement to caller) [FlaggedApi]
            helper.libMethod(); // ERROR 1
            ~~~~~~~~~~~~~~~~~~
        src/test/pkg/Caller.java:8: Error: Method LibFlaggedClass() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method test with @RequiresFlag(Flags.foobar) to transfer requirement to caller) [FlaggedApi]
            LibFlaggedClass bad = new LibFlaggedClass(); // ERROR 2
                                  ~~~~~~~~~~~~~~~~~~~~~
        src/test/pkg/Caller.java:9: Error: Method work() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method test with @RequiresFlag(Flags.foobar) to transfer requirement to caller) [FlaggedApi]
            bad.work(); // ERROR 3
            ~~~~~~~~~~
        3 errors
        """
      )
  }

  fun testUnrelatedEnclosingAnnotation() {
    lint()
      .files(
        java(
            """
            package test.pkg;
            import java.lang.annotation.ElementType;
            import java.lang.annotation.Retention;
            import java.lang.annotation.RetentionPolicy;
            import java.lang.annotation.Target;

            @Target({ElementType.TYPE, ElementType.FIELD, ElementType.METHOD, ElementType.PACKAGE})
            @Retention(RetentionPolicy.CLASS)
            public @interface CustomAnnotation {
              String value() default "";
            }
            """
          )
          .indented(),
        java(
            """
            package test.pkg;
            import com.example.foobar.Flags;
            import test.api.MyApi;

            public class JavaTest {
              @CustomAnnotation(Flags.FLAG_FOOBAR)
              public static final boolean FOOBAR_FIELD = new MyApi().foobarApi(); // ERROR: does not guard the declaration

              @CustomAnnotation(Flags.FLAG_FOOBAR)
              public static boolean annotatedMethod(MyApi api) {
                return api.foobarApi(); // ERROR: does not guard the declaration
              }

              @CustomAnnotation(Flags.FLAG_FOOBAR)
              public static class AnnotatedClass {
                public static boolean useApi(MyApi api) {
                  return api.foobarApi(); // ERROR: does not guard the declaration
                }
              }

              @CustomAnnotation(Flags.FLAG_FOOBAR)
              public static boolean guardedInsideAnnotatedMethod(MyApi api) {
                return Flags.foobar() && api.foobarApi(); // OK
              }

              @CustomAnnotation(Flags.FLAG_UNRELATED)
              public static boolean unrelatedFlagAnnotation(MyApi api) {
                return api.foobarApi(); // ERROR: references a different flag
              }

              @CustomAnnotation
              public static boolean unspecifiedFlagAnnotation(MyApi api) {
                return api.foobarApi(); // ERROR: annotation does not specify the flag
              }
            }
            """
          )
          .indented(),
        java(
            "src/test/annotatedpkg/package-info.java",
            """
            @CustomAnnotation(Flags.FLAG_FOOBAR)
            package test.annotatedpkg;

            import com.example.foobar.Flags;
            import test.pkg.CustomAnnotation;
            """,
          )
          .indented(),
        java(
            """
            package test.annotatedpkg;
            import test.api.MyApi;

            public class PackageAnnotatedTest {
              public static boolean useApi(MyApi api) {
                return api.foobarApi(); // ERROR: does not guard the declaration
              }
            }
            """
          )
          .indented(),
        kotlin(
            """
            package test.pkg

            import com.example.foobar.Flags
            import test.api.MyApi

            class KotlinTest {
              @CustomAnnotation(Flags.FLAG_FOOBAR)
              fun annotatedMethod(api: MyApi): Boolean {
                return api.foobarApi() // ERROR: does not guard the declaration
              }

              @CustomAnnotation(Flags.FLAG_FOOBAR)
              class AnnotatedClass {
                fun useApi(api: MyApi): Boolean {
                  return api.foobarApi() // ERROR: does not guard the declaration
                }
              }
            }
            """
          )
          .indented(),
        java(
            """
            package test.api;
            import android.annotation.RequiresFlag;
            import com.example.foobar.Flags;

            public class MyApi {
              @RequiresFlag(Flags.FLAG_FOOBAR)
              public boolean foobarApi() { return true; }
            }
            """
          )
          .indented(),
        // Generated
        java(
            """
            package com.example.foobar;

            public class Flags {
                public static final String FLAG_FOOBAR = "com.example.foobar.foobar";
                public static final String FLAG_UNRELATED = "com.example.foobar.unrelated";
                public static boolean foobar() { return true; }
                public static boolean unrelated() { return true; }
            }
            """
          )
          .indented(),
        requiresFlagAnnotationStub,
      )
      .run()
      .expect(
        """
        src/test/pkg/JavaTest.java:7: Error: Method foobarApi() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method ? with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
          public static final boolean FOOBAR_FIELD = new MyApi().foobarApi(); // ERROR: does not guard the declaration
                                                     ~~~~~~~~~~~~~~~~~~~~~~~
        src/test/pkg/JavaTest.java:11: Error: Method foobarApi() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method annotatedMethod with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
            return api.foobarApi(); // ERROR: does not guard the declaration
                   ~~~~~~~~~~~~~~~
        src/test/pkg/JavaTest.java:17: Error: Method foobarApi() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method useApi with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
              return api.foobarApi(); // ERROR: does not guard the declaration
                     ~~~~~~~~~~~~~~~
        src/test/pkg/JavaTest.java:28: Error: Method foobarApi() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method unrelatedFlagAnnotation with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
            return api.foobarApi(); // ERROR: references a different flag
                   ~~~~~~~~~~~~~~~
        src/test/pkg/JavaTest.java:33: Error: Method foobarApi() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method unspecifiedFlagAnnotation with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
            return api.foobarApi(); // ERROR: annotation does not specify the flag
                   ~~~~~~~~~~~~~~~
        src/test/pkg/KotlinTest.kt:9: Error: Method foobarApi() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method annotatedMethod with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
            return api.foobarApi() // ERROR: does not guard the declaration
                   ~~~~~~~~~~~~~~~
        src/test/pkg/KotlinTest.kt:15: Error: Method foobarApi() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method useApi with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
              return api.foobarApi() // ERROR: does not guard the declaration
                     ~~~~~~~~~~~~~~~
        src/test/annotatedpkg/PackageAnnotatedTest.java:6: Error: Method foobarApi() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method useApi with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
            return api.foobarApi(); // ERROR: does not guard the declaration
                   ~~~~~~~~~~~~~~~
        8 errors
        """
      )
  }

  fun testTestFlagAnnotations() {
    lint()
      .files(
        java(
            """
            package test.pkg;
            import android.platform.test.annotations.DisableFlags;
            import android.platform.test.annotations.EnableFlags;
            import android.platform.test.annotations.RequiresFlagsDisabled;
            import android.platform.test.annotations.RequiresFlagsEnabled;
            import com.example.foobar.Flags;
            import test.api.MyApi;

            public class JavaFlagTest {
              @EnableFlags(Flags.FLAG_FOOBAR)
              public boolean enableFlagsSingle(MyApi api) {
                return api.foobarApi(); // OK
              }

              @EnableFlags({Flags.FLAG_OTHER, Flags.FLAG_FOOBAR})
              public boolean enableFlagsMultiple(MyApi api) {
                return api.foobarApi(); // OK
              }

              @EnableFlags(Flags.FLAG_OTHER)
              @EnableFlags(Flags.FLAG_FOOBAR)
              public boolean enableFlagsRepeated(MyApi api) {
                return api.foobarApi(); // OK
              }

              @RequiresFlagsEnabled(Flags.FLAG_FOOBAR)
              public boolean requiresFlagsEnabledSingle(MyApi api) {
                return api.foobarApi(); // OK
              }

              @RequiresFlagsEnabled({Flags.FLAG_OTHER, Flags.FLAG_FOOBAR})
              public boolean requiresFlagsEnabledMultiple(MyApi api) {
                return api.foobarApi(); // OK
              }

              @EnableFlags(Flags.FLAG_FOOBAR)
              public static class EnableFlagsClass {
                public boolean useApi(MyApi api) {
                  return api.foobarApi(); // OK
                }
              }

              @RequiresFlagsEnabled(Flags.FLAG_FOOBAR)
              public static class RequiresFlagsEnabledClass {
                public boolean useApi(MyApi api) {
                  return api.foobarApi(); // OK
                }
              }

              @DisableFlags(Flags.FLAG_FOOBAR)
              public boolean disableFlags(MyApi api) {
                return api.foobarApi(); // ERROR: flag is disabled
              }

              @RequiresFlagsDisabled(Flags.FLAG_FOOBAR)
              public boolean requiresFlagsDisabled(MyApi api) {
                return api.foobarApi(); // ERROR: flag is required to be disabled
              }

              @EnableFlags(Flags.FLAG_OTHER)
              public boolean enableOtherFlag(MyApi api) {
                return api.foobarApi(); // ERROR: enables a different flag
              }

              @RequiresFlagsEnabled(Flags.FLAG_OTHER)
              public boolean requiresOtherFlag(MyApi api) {
                return api.foobarApi(); // ERROR: requires a different flag
              }

              @EnableFlags({})
              public boolean enableEmptyFlags(MyApi api) {
                return api.foobarApi(); // ERROR: empty flag list
              }
            }
            """
          )
          .indented(),
        kotlin(
            """
            package test.pkg

            import android.platform.test.annotations.DisableFlags
            import android.platform.test.annotations.EnableFlags
            import android.platform.test.annotations.RequiresFlagsDisabled
            import android.platform.test.annotations.RequiresFlagsEnabled
            import com.example.foobar.Flags
            import test.api.MyApi

            class KotlinFlagTest {
              @EnableFlags(Flags.FLAG_FOOBAR)
              fun enableFlagsSingle(api: MyApi): Boolean {
                return api.foobarApi() // OK
              }

              @EnableFlags(Flags.FLAG_OTHER, Flags.FLAG_FOOBAR)
              fun enableFlagsVarargs(api: MyApi): Boolean {
                return api.foobarApi() // OK
              }

              @EnableFlags(value = [Flags.FLAG_OTHER, Flags.FLAG_FOOBAR])
              fun enableFlagsArrayLiteral(api: MyApi): Boolean {
                return api.foobarApi() // OK
              }

              @RequiresFlagsEnabled(Flags.FLAG_FOOBAR)
              fun requiresFlagsEnabledSingle(api: MyApi): Boolean {
                return api.foobarApi() // OK
              }

              @RequiresFlagsEnabled(Flags.FLAG_OTHER, Flags.FLAG_FOOBAR)
              fun requiresFlagsEnabledVarargs(api: MyApi): Boolean {
                return api.foobarApi() // OK
              }

              @EnableFlags(Flags.FLAG_FOOBAR)
              class EnableFlagsClass {
                fun useApi(api: MyApi): Boolean {
                  return api.foobarApi() // OK
                }
              }

              @RequiresFlagsEnabled(Flags.FLAG_FOOBAR)
              class RequiresFlagsEnabledClass {
                fun useApi(api: MyApi): Boolean {
                  return api.foobarApi() // OK
                }
              }

              @DisableFlags(Flags.FLAG_FOOBAR)
              fun disableFlags(api: MyApi): Boolean {
                return api.foobarApi() // ERROR: flag is disabled
              }

              @RequiresFlagsDisabled(Flags.FLAG_FOOBAR)
              fun requiresFlagsDisabled(api: MyApi): Boolean {
                return api.foobarApi() // ERROR: flag is required to be disabled
              }

              @EnableFlags(Flags.FLAG_OTHER)
              fun enableOtherFlag(api: MyApi): Boolean {
                return api.foobarApi() // ERROR: enables a different flag
              }
            }
            """
          )
          .indented(),
        java(
            """
            package test.api;
            import android.annotation.RequiresFlag;
            import com.example.foobar.Flags;

            public class MyApi {
              @RequiresFlag(Flags.FLAG_FOOBAR)
              public boolean foobarApi() { return true; }
            }
            """
          )
          .indented(),
        // Generated
        java(
            """
            package com.example.foobar;

            public class Flags {
              public static final String FLAG_FOOBAR = "com.example.foobar.foobar";
              public static final String FLAG_OTHER = "com.example.foobar.other";
              public static boolean foobar() { return true; }
              public static boolean other() { return true; }
            }
            """
          )
          .indented(),
        requiresFlagAnnotationStub,
        enableFlagsAnnotationStub,
        enableFlagSetAnnotationStub,
        disableFlagsAnnotationStub,
        requiresFlagsEnabledAnnotationStub,
        requiresFlagsDisabledAnnotationStub,
      )
      .run()
      .expect(
        """
        src/test/pkg/JavaFlagTest.java:52: Error: Method foobarApi() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method disableFlags with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
            return api.foobarApi(); // ERROR: flag is disabled
                   ~~~~~~~~~~~~~~~
        src/test/pkg/JavaFlagTest.java:57: Error: Method foobarApi() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method requiresFlagsDisabled with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
            return api.foobarApi(); // ERROR: flag is required to be disabled
                   ~~~~~~~~~~~~~~~
        src/test/pkg/JavaFlagTest.java:62: Error: Method foobarApi() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method enableOtherFlag with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
            return api.foobarApi(); // ERROR: enables a different flag
                   ~~~~~~~~~~~~~~~
        src/test/pkg/JavaFlagTest.java:67: Error: Method foobarApi() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method requiresOtherFlag with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
            return api.foobarApi(); // ERROR: requires a different flag
                   ~~~~~~~~~~~~~~~
        src/test/pkg/JavaFlagTest.java:72: Error: Method foobarApi() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method enableEmptyFlags with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
            return api.foobarApi(); // ERROR: empty flag list
                   ~~~~~~~~~~~~~~~
        src/test/pkg/KotlinFlagTest.kt:52: Error: Method foobarApi() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method disableFlags with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
            return api.foobarApi() // ERROR: flag is disabled
                   ~~~~~~~~~~~~~~~
        src/test/pkg/KotlinFlagTest.kt:57: Error: Method foobarApi() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method requiresFlagsDisabled with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
            return api.foobarApi() // ERROR: flag is required to be disabled
                   ~~~~~~~~~~~~~~~
        src/test/pkg/KotlinFlagTest.kt:62: Error: Method foobarApi() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method enableOtherFlag with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
            return api.foobarApi() // ERROR: enables a different flag
                   ~~~~~~~~~~~~~~~
        8 errors
        """
      )
  }

  fun testTestFlagAnnotationsExportedFlagsAndInheritance() {
    val flags =
      java(
          """
          package com.example.foobar;
          public class Flags {
            public static final String FLAG_FOOBAR = "com.example.foobar.foobar";
            public static final String FLAG_OTHER = "com.example.foobar.other";
            public static boolean foobar() { return true; }
            public static boolean other() { return true; }
          }
          """
        )
        .indented()
    val exportedFlags =
      java(
          """
          package com.example.foobar;
          public class ExportedFlags {
            public static final String FLAG_FOOBAR = "com.example.foobar.foobar";
            public static boolean foobar() { return true; }
          }
          """
        )
        .indented()

    lint()
      .files(
        flags,
        exportedFlags,
        java(
            """
            package test.api;
            import android.annotation.RequiresFlag;
            import com.example.foobar.ExportedFlags;
            import com.example.foobar.Flags;

            public class MyApi {
              @RequiresFlag(Flags.FLAG_FOOBAR)
              public boolean foobarApi() { return true; }

              @RequiresFlag(ExportedFlags.FLAG_FOOBAR)
              public boolean exportedFoobarApi() { return true; }
            }
            """
          )
          .indented(),
        binaryStub(
          "libs/basetest.jar",
          stubSources =
            listOf(
              java(
                  """
                  package test.base;
                  import android.platform.test.annotations.RequiresFlagsEnabled;
                  import com.example.foobar.Flags;

                  @RequiresFlagsEnabled(Flags.FLAG_FOOBAR)
                  public class CompiledBaseTest {}
                  """
                )
                .indented()
            ),
          compileOnly = listOf(flags, requiresFlagsEnabledAnnotationStub),
        ),
        java(
            """
            package test.pkg;
            import android.platform.test.annotations.EnableFlags;
            import android.platform.test.annotations.RequiresFlagsEnabled;
            import com.example.foobar.ExportedFlags;
            import com.example.foobar.Flags;
            import test.api.MyApi;
            import test.base.CompiledBaseTest;

            public class JavaInheritanceAndExportedTest {
              @EnableFlags(ExportedFlags.FLAG_FOOBAR)
              public boolean enableExportedFlags(MyApi api) {
                return api.foobarApi(); // OK
              }

              @RequiresFlagsEnabled(ExportedFlags.FLAG_FOOBAR)
              public boolean requiresExportedFlags(MyApi api) {
                return api.foobarApi(); // OK
              }

              @EnableFlags(Flags.FLAG_FOOBAR)
              public boolean enableFlagsForExportedApi(MyApi api) {
                return api.exportedFoobarApi(); // OK
              }

              @RequiresFlagsEnabled(Flags.FLAG_FOOBAR)
              public static class BaseTest {}

              public static class SubTest extends BaseTest {
                public boolean useApi(MyApi api) {
                  return api.foobarApi(); // OK: inherited @RequiresFlagsEnabled
                }
              }

              public static class GrandChildTest extends SubTest {
                public boolean useApi(MyApi api) {
                  return api.foobarApi(); // OK: transitively inherited @RequiresFlagsEnabled
                }
              }

              @RequiresFlagsEnabled(Flags.FLAG_OTHER)
              public static class ShadowingSubTest extends BaseTest {
                public boolean useApi(MyApi api) {
                  return api.foobarApi(); // ERROR: direct @RequiresFlagsEnabled shadows superclass
                }
              }

              @EnableFlags(Flags.FLAG_FOOBAR)
              public static class EnableFlagsBaseTest {}

              public static class EnableFlagsSubTest extends EnableFlagsBaseTest {
                public boolean useApi(MyApi api) {
                  return api.foobarApi(); // ERROR: @EnableFlags is not @Inherited
                }
              }

              @RequiresFlagsEnabled(Flags.FLAG_FOOBAR)
              public interface RequiresFlagsInterface {}

              public static class InterfaceImpl implements RequiresFlagsInterface {
                public boolean useApi(MyApi api) {
                  return api.foobarApi(); // ERROR: @Inherited does not apply to interfaces
                }
              }

              public static class CompiledSubTest extends CompiledBaseTest {
                public boolean useApi(MyApi api) {
                  return api.foobarApi(); // OK: inherited from compiled base class
                }
              }
            }
            """
          )
          .indented(),
        kotlin(
            """
            package test.pkg
            import android.platform.test.annotations.RequiresFlagsEnabled
            import com.example.foobar.Flags
            import test.api.MyApi

            @RequiresFlagsEnabled(Flags.FLAG_FOOBAR)
            open class KotlinBaseTest

            class KotlinSubTest : KotlinBaseTest() {
              fun useApi(api: MyApi): Boolean {
                return api.foobarApi() // OK: inherited @RequiresFlagsEnabled
              }
            }

            @RequiresFlagsEnabled(Flags.FLAG_OTHER)
            class KotlinShadowingSubTest : KotlinBaseTest() {
              fun useApi(api: MyApi): Boolean {
                return api.foobarApi() // ERROR: direct @RequiresFlagsEnabled shadows superclass
              }
            }
            """
          )
          .indented(),
        requiresFlagAnnotationStub,
        enableFlagsAnnotationStub,
        enableFlagSetAnnotationStub,
        requiresFlagsEnabledAnnotationStub,
      )
      .run()
      .expect(
        """
        src/test/pkg/JavaInheritanceAndExportedTest.java:43: Error: Method foobarApi() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method useApi with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
              return api.foobarApi(); // ERROR: direct @RequiresFlagsEnabled shadows superclass
                     ~~~~~~~~~~~~~~~
        src/test/pkg/JavaInheritanceAndExportedTest.java:52: Error: Method foobarApi() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method useApi with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
              return api.foobarApi(); // ERROR: @EnableFlags is not @Inherited
                     ~~~~~~~~~~~~~~~
        src/test/pkg/JavaInheritanceAndExportedTest.java:61: Error: Method foobarApi() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method useApi with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
              return api.foobarApi(); // ERROR: @Inherited does not apply to interfaces
                     ~~~~~~~~~~~~~~~
        src/test/pkg/KotlinBaseTest.kt:18: Error: Method foobarApi() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method useApi with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
            return api.foobarApi() // ERROR: direct @RequiresFlagsEnabled shadows superclass
                   ~~~~~~~~~~~~~~~
        4 errors
        """
      )
  }

  fun testChecksFlagMethod() {
    lint()
      .files(
        java(
            """
            package test.pkg;
            import test.api.MyApi;

            public class JavaTest {
              public void testGuarded(MyApi api, FlagUtils utils, CustomFeatureFlags customFlags, boolean something) {
                if (FlagUtils.isFoobarEnabled()) {
                  api.foobarApi(); // TODO(b/512841854): Should be OK
                }
                if (!FlagUtils.isFoobarEnabled()) {
                } else {
                  api.foobarApi(); // TODO(b/512841854): Should be OK
                }
                if (something && FlagUtils.isFoobarEnabled() && api.foobarApi()) { // TODO(b/512841854): Should be OK
                }
                if (FlagUtils.isFoobarEnabledAndroidX()) {
                  api.foobarApi(); // TODO(b/512841854): Should be OK
                }
                if (utils.isFoobarEnabledInstance()) {
                  api.foobarApi(); // TODO(b/512841854): Should be OK
                }
                if (FlagUtils.isFoobarEnabledFor("feature")) {
                  api.foobarApi(); // TODO(b/512841854): Should be OK
                }
                if (FlagUtils.isFoobarEnabledViaAlias()) {
                  api.foobarApi(); // TODO(b/512841854): Should be OK
                }
                if (FlagUtils.isFoobarEnabledViaExportedFlags()) {
                  api.foobarApi(); // TODO(b/512841854): Should be OK
                }
                if (customFlags.foobar()) {
                  api.foobarApi(); // TODO(b/512841854): Should be OK
                }
              }

              public void testEarlyReturn(MyApi api) {
                if (!FlagUtils.isFoobarEnabled()) {
                  return;
                }
                api.foobarApi(); // TODO(b/512841854): Should be OK
              }

              public void testDifferentFlags(MyApi api) {
                if (FlagUtils.isFoobarEnabled()) {
                  api.unrelatedApi(); // ERROR: checks a different flag
                  if (FlagUtils.isUnrelatedEnabled()) {
                    api.unrelatedApi(); // TODO(b/512841854): Should be OK
                  }
                }
              }

              public void testNotGuarded(MyApi api) {
                api.foobarApi(); // ERROR: not guarded
                if (FlagUtils.checksUnspecifiedFlag()) {
                  api.foobarApi(); // ERROR: @ChecksFlag does not specify the flag
                }
                if (FlagUtils.isFoobarEnabledNotAnnotated()) {
                  api.foobarApi(); // ERROR: not annotated with @ChecksFlag
                }
              }
            }
            """
          )
          .indented(),
        java(
            """
            package test.pkg;
            import android.annotation.ChecksFlag;
            import com.example.foobar.ExportedFlags;
            import com.example.foobar.Flags;
            import test.api.MyApi;

            public class FlagUtils {
              private static final String MY_FOOBAR_ALIAS = Flags.FLAG_FOOBAR;

              @ChecksFlag(Flags.FLAG_FOOBAR)
              public static boolean isFoobarEnabled() {
                return Flags.foobar();
              }

              @ChecksFlag(Flags.FLAG_UNRELATED)
              public static boolean isUnrelatedEnabled() {
                return Flags.unrelated();
              }

              @androidx.annotation.ChecksFlag(Flags.FLAG_FOOBAR)
              public static boolean isFoobarEnabledAndroidX() {
                return Flags.foobar();
              }

              @ChecksFlag(Flags.FLAG_FOOBAR)
              public boolean isFoobarEnabledInstance() {
                return Flags.foobar();
              }

              @ChecksFlag(Flags.FLAG_FOOBAR)
              public static boolean isFoobarEnabledFor(String tag) {
                return Flags.foobar();
              }

              @ChecksFlag(MY_FOOBAR_ALIAS)
              public static boolean isFoobarEnabledViaAlias() {
                return Flags.foobar();
              }

              @ChecksFlag(ExportedFlags.FLAG_FOOBAR)
              public static boolean isFoobarEnabledViaExportedFlags() {
                return ExportedFlags.foobar();
              }

              @ChecksFlag
              public static boolean checksUnspecifiedFlag() {
                return Flags.foobar();
              }

              public static boolean isFoobarEnabledNotAnnotated() {
                return Flags.foobar();
              }

              @ChecksFlag(Flags.FLAG_FOOBAR)
              public static boolean isFoobarSupportedUnguarded(MyApi api) {
                return api.foobarApi(); // ERROR: @ChecksFlag does not guard its own body
              }

              @androidx.annotation.ChecksFlag(Flags.FLAG_FOOBAR)
              public static boolean isFoobarSupportedAndroidXUnguarded(MyApi api) {
                return api.foobarApi(); // ERROR: @ChecksFlag does not guard its own body
              }

              @ChecksFlag(Flags.FLAG_FOOBAR)
              public static boolean isFoobarEnabledAndSupported(MyApi api) {
                return Flags.foobar() && api.foobarApi(); // OK
              }
            }
            """
          )
          .indented(),
        java(
            """
            package test.pkg;
            import android.annotation.ChecksFlag;
            import com.example.foobar.Flags;

            public interface FeatureFlags {
              @ChecksFlag(Flags.FLAG_FOOBAR)
              boolean foobar();
            }
            """
          )
          .indented(),
        java(
            """
            package test.pkg;

            public class CustomFeatureFlags implements FeatureFlags {
              @Override
              public boolean foobar() {
                return true;
              }
            }
            """
          )
          .indented(),
        java(
            """
            package test.api;
            import android.annotation.RequiresFlag;
            import com.example.foobar.Flags;

            public class MyApi {
              @RequiresFlag(Flags.FLAG_FOOBAR)
              public boolean foobarApi() { return true; }

              @RequiresFlag(Flags.FLAG_UNRELATED)
              public boolean unrelatedApi() { return true; }
            }
            """
          )
          .indented(),
        // Generated
        java(
            """
            package com.example.foobar;

            public class Flags {
                public static final String FLAG_FOOBAR = "com.example.foobar.foobar";
                public static final String FLAG_UNRELATED = "com.example.foobar.unrelated";
                public static boolean foobar() { return true; }
                public static boolean unrelated() { return true; }
            }
            """
          )
          .indented(),
        java(
            """
            package com.example.foobar;

            public class ExportedFlags {
                public static final String FLAG_FOOBAR = "com.example.foobar.foobar";
                public static boolean foobar() { return true; }
            }
            """
          )
          .indented(),
        requiresFlagAnnotationStub,
        checksFlagAnnotationStub,
        androidxChecksFlagAnnotationStub,
      )
      .run()
      .expect(
        """
        src/test/pkg/FlagUtils.java:56: Error: Method foobarApi() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method isFoobarSupportedUnguarded with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
            return api.foobarApi(); // ERROR: @ChecksFlag does not guard its own body
                   ~~~~~~~~~~~~~~~
        src/test/pkg/FlagUtils.java:61: Error: Method foobarApi() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method isFoobarSupportedAndroidXUnguarded with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
            return api.foobarApi(); // ERROR: @ChecksFlag does not guard its own body
                   ~~~~~~~~~~~~~~~
        src/test/pkg/JavaTest.java:7: Error: Method foobarApi() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method testGuarded with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
              api.foobarApi(); // TODO(b/512841854): Should be OK
              ~~~~~~~~~~~~~~~
        src/test/pkg/JavaTest.java:11: Error: Method foobarApi() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method testGuarded with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
              api.foobarApi(); // TODO(b/512841854): Should be OK
              ~~~~~~~~~~~~~~~
        src/test/pkg/JavaTest.java:13: Error: Method foobarApi() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method testGuarded with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
            if (something && FlagUtils.isFoobarEnabled() && api.foobarApi()) { // TODO(b/512841854): Should be OK
                                                            ~~~~~~~~~~~~~~~
        src/test/pkg/JavaTest.java:16: Error: Method foobarApi() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method testGuarded with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
              api.foobarApi(); // TODO(b/512841854): Should be OK
              ~~~~~~~~~~~~~~~
        src/test/pkg/JavaTest.java:19: Error: Method foobarApi() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method testGuarded with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
              api.foobarApi(); // TODO(b/512841854): Should be OK
              ~~~~~~~~~~~~~~~
        src/test/pkg/JavaTest.java:22: Error: Method foobarApi() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method testGuarded with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
              api.foobarApi(); // TODO(b/512841854): Should be OK
              ~~~~~~~~~~~~~~~
        src/test/pkg/JavaTest.java:25: Error: Method foobarApi() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method testGuarded with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
              api.foobarApi(); // TODO(b/512841854): Should be OK
              ~~~~~~~~~~~~~~~
        src/test/pkg/JavaTest.java:28: Error: Method foobarApi() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method testGuarded with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
              api.foobarApi(); // TODO(b/512841854): Should be OK
              ~~~~~~~~~~~~~~~
        src/test/pkg/JavaTest.java:31: Error: Method foobarApi() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method testGuarded with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
              api.foobarApi(); // TODO(b/512841854): Should be OK
              ~~~~~~~~~~~~~~~
        src/test/pkg/JavaTest.java:39: Error: Method foobarApi() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method testEarlyReturn with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
            api.foobarApi(); // TODO(b/512841854): Should be OK
            ~~~~~~~~~~~~~~~
        src/test/pkg/JavaTest.java:44: Error: Method unrelatedApi() is a flagged API and should be inside an if (Flags.unrelated()) check (or annotate the surrounding method testDifferentFlags with @RequiresFlag(Flags.FLAG_UNRELATED) to transfer requirement to caller) [FlaggedApi]
              api.unrelatedApi(); // ERROR: checks a different flag
              ~~~~~~~~~~~~~~~~~~
        src/test/pkg/JavaTest.java:46: Error: Method unrelatedApi() is a flagged API and should be inside an if (Flags.unrelated()) check (or annotate the surrounding method testDifferentFlags with @RequiresFlag(Flags.FLAG_UNRELATED) to transfer requirement to caller) [FlaggedApi]
                api.unrelatedApi(); // TODO(b/512841854): Should be OK
                ~~~~~~~~~~~~~~~~~~
        src/test/pkg/JavaTest.java:52: Error: Method foobarApi() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method testNotGuarded with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
            api.foobarApi(); // ERROR: not guarded
            ~~~~~~~~~~~~~~~
        src/test/pkg/JavaTest.java:54: Error: Method foobarApi() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method testNotGuarded with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
              api.foobarApi(); // ERROR: @ChecksFlag does not specify the flag
              ~~~~~~~~~~~~~~~
        src/test/pkg/JavaTest.java:57: Error: Method foobarApi() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method testNotGuarded with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
              api.foobarApi(); // ERROR: not annotated with @ChecksFlag
              ~~~~~~~~~~~~~~~
        17 errors
        """
      )
  }

  fun testChecksFlagMethodInKotlin() {
    lint()
      .files(
        kotlin(
            """
            package test.pkg

            import android.annotation.ChecksFlag
            import com.example.foobar.Flags
            import test.api.MyApi

            @ChecksFlag(Flags.FLAG_FOOBAR)
            fun isFoobarEnabled(): Boolean = Flags.foobar()

            class KotlinTest {
              companion object {
                @JvmStatic
                @ChecksFlag(Flags.FLAG_FOOBAR)
                fun isCompanionEnabled(): Boolean = Flags.foobar()
              }

              fun test(api: MyApi) {
                if (isFoobarEnabled()) {
                  api.foobarApi() // TODO(b/512841854): Should be OK
                }
                if (isCompanionEnabled()) {
                  api.foobarApi() // TODO(b/512841854): Should be OK
                }
                if (FlagObject.isObjectEnabled()) {
                  api.foobarApi() // TODO(b/512841854): Should be OK
                }
                api.foobarApi() // ERROR: not guarded
              }

              @ChecksFlag(Flags.FLAG_FOOBAR)
              fun isFoobarSupportedUnguarded(api: MyApi): Boolean {
                return api.foobarApi() // ERROR: @ChecksFlag does not guard its own body
              }
            }

            object FlagObject {
              @JvmStatic
              @ChecksFlag(Flags.FLAG_FOOBAR)
              fun isObjectEnabled(): Boolean = Flags.foobar()
            }
            """
          )
          .indented(),
        java(
            """
            package test.pkg;
            import test.api.MyApi;

            public class JavaTest {
              public void test(MyApi api) {
                if (KotlinTestKt.isFoobarEnabled()) {
                  api.foobarApi(); // TODO(b/512841854): Should be OK
                }
                if (KotlinTest.isCompanionEnabled()) {
                  api.foobarApi(); // TODO(b/512841854): Should be OK
                }
                if (FlagObject.isObjectEnabled()) {
                  api.foobarApi(); // TODO(b/512841854): Should be OK
                }
              }
            }
            """
          )
          .indented(),
        java(
            """
            package test.api;
            import android.annotation.RequiresFlag;
            import com.example.foobar.Flags;

            public class MyApi {
              @RequiresFlag(Flags.FLAG_FOOBAR)
              public boolean foobarApi() { return true; }
            }
            """
          )
          .indented(),
        // Generated
        java(
            """
            package com.example.foobar;

            public class Flags {
                public static final String FLAG_FOOBAR = "com.example.foobar.foobar";
                public static boolean foobar() { return true; }
            }
            """
          )
          .indented(),
        requiresFlagAnnotationStub,
        checksFlagAnnotationStub,
      )
      // The detector only looks for flag checks in if statements, not in the when statements which this mode turns them into.
      .skipTestModes(TestMode.IF_TO_WHEN)
      .run()
      .expect(
        """
        src/test/pkg/JavaTest.java:7: Error: Method foobarApi() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method test with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
              api.foobarApi(); // TODO(b/512841854): Should be OK
              ~~~~~~~~~~~~~~~
        src/test/pkg/JavaTest.java:10: Error: Method foobarApi() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method test with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
              api.foobarApi(); // TODO(b/512841854): Should be OK
              ~~~~~~~~~~~~~~~
        src/test/pkg/JavaTest.java:13: Error: Method foobarApi() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method test with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
              api.foobarApi(); // TODO(b/512841854): Should be OK
              ~~~~~~~~~~~~~~~
        src/test/pkg/KotlinTest.kt:19: Error: Method foobarApi() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method test with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
              api.foobarApi() // TODO(b/512841854): Should be OK
              ~~~~~~~~~~~~~~~
        src/test/pkg/KotlinTest.kt:22: Error: Method foobarApi() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method test with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
              api.foobarApi() // TODO(b/512841854): Should be OK
              ~~~~~~~~~~~~~~~
        src/test/pkg/KotlinTest.kt:25: Error: Method foobarApi() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method test with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
              api.foobarApi() // TODO(b/512841854): Should be OK
              ~~~~~~~~~~~~~~~
        src/test/pkg/KotlinTest.kt:27: Error: Method foobarApi() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method test with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
            api.foobarApi() // ERROR: not guarded
            ~~~~~~~~~~~~~~~
        src/test/pkg/KotlinTest.kt:32: Error: Method foobarApi() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method isFoobarSupportedUnguarded with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
            return api.foobarApi() // ERROR: @ChecksFlag does not guard its own body
                   ~~~~~~~~~~~~~~~
        8 errors
        """
      )
  }

  fun testChecksFlagMethodInLibrary() {
    // In a class file the annotation holds the name of the flag rather than a reference to the flag constant.
    val flags =
      java(
          """
          package com.example.foobar;

          public class Flags {
              public static final String FLAG_FOOBAR = "com.example.foobar.foobar";
              public static final String FLAG_UNRELATED = "com.example.foobar.unrelated";
              public static boolean foobar() { return true; }
              public static boolean unrelated() { return true; }
          }
          """
        )
        .indented()
    lint()
      .files(
        binaryStub(
          "libs/flagutils.jar",
          stubSources =
            listOf(
              java(
                  """
                  package test.lib;
                  import android.annotation.ChecksFlag;
                  import com.example.foobar.Flags;

                  public class FlagUtils {
                    @ChecksFlag(Flags.FLAG_FOOBAR)
                    public static boolean isFoobarEnabled() { return true; }

                    @ChecksFlag(Flags.FLAG_UNRELATED)
                    public static boolean isUnrelatedEnabled() { return true; }
                  }
                  """
                )
                .indented()
            ),
          compileOnly = listOf(flags, checksFlagAnnotationStub),
        ),
        java(
            """
            package test.pkg;
            import test.api.MyApi;
            import test.lib.FlagUtils;

            public class JavaTest {
              public void test(MyApi api) {
                if (FlagUtils.isFoobarEnabled()) {
                  api.foobarApi(); // TODO(b/512841854): Should be OK
                }
                if (FlagUtils.isUnrelatedEnabled()) {
                  api.foobarApi(); // ERROR: checks a different flag
                }
              }
            }
            """
          )
          .indented(),
        java(
            """
            package test.api;
            import android.annotation.RequiresFlag;
            import com.example.foobar.Flags;

            public class MyApi {
              @RequiresFlag(Flags.FLAG_FOOBAR)
              public boolean foobarApi() { return true; }
            }
            """
          )
          .indented(),
        // Generated
        flags,
        requiresFlagAnnotationStub,
      )
      .run()
      .expect(
        """
        src/test/pkg/JavaTest.java:8: Error: Method foobarApi() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method test with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
              api.foobarApi(); // TODO(b/512841854): Should be OK
              ~~~~~~~~~~~~~~~
        src/test/pkg/JavaTest.java:11: Error: Method foobarApi() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method test with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
              api.foobarApi(); // ERROR: checks a different flag
              ~~~~~~~~~~~~~~~
        2 errors
        """
      )
  }

  fun testChecksFlagMethodWithoutFlagsOnClasspath() {
    // Neither com.example.foobar.Flags nor any generated Flags class for AndroidX is on the consumer classpath (for example,
    // jarjar-repackaged java_aconfig_library targets, compiled helper libraries, or AndroidX raw-string flags).
    val flags =
      java(
          """
          package com.example.foobar;

          public class Flags {
              public static final String FLAG_FOOBAR = "com.example.foobar.foobar";
              public static final String FLAG_UNRELATED = "com.example.foobar.unrelated";
              public static boolean foobar() { return true; }
              public static boolean unrelated() { return true; }
          }
          """
        )
        .indented()
    lint()
      .files(
        binaryStub(
          "libs/api.jar",
          stubSources =
            listOf(
              java(
                  """
                  package test.api;
                  import android.annotation.RequiresFlag;
                  import com.example.foobar.Flags;

                  public class MyApi {
                    @RequiresFlag(Flags.FLAG_FOOBAR)
                    public boolean foobarApi() { return true; }
                  }
                  """
                )
                .indented()
            ),
          compileOnly = listOf(flags, requiresFlagAnnotationStub),
        ),
        binaryStub(
          "libs/flagutils.jar",
          stubSources =
            listOf(
              java(
                  """
                  package test.lib;
                  import android.annotation.ChecksFlag;
                  import com.example.foobar.Flags;

                  public class FlagUtils {
                    @ChecksFlag(Flags.FLAG_FOOBAR)
                    public static boolean isFoobarEnabled() { return true; }

                    @ChecksFlag(Flags.FLAG_UNRELATED)
                    public static boolean isUnrelatedEnabled() { return true; }
                  }
                  """
                )
                .indented()
            ),
          compileOnly = listOf(flags, checksFlagAnnotationStub),
        ),
        java(
            """
            package com.repackaged.foobar;
            import android.annotation.ChecksFlag;

            public class Flags {
              public static final String FLAG_FOOBAR = "com.example.foobar.foobar";

              @ChecksFlag(FLAG_FOOBAR)
              public static boolean foobar() { return true; }
            }
            """
          )
          .indented(),
        java(
            """
            package test.androidx;
            import androidx.annotation.ChecksFlag;
            import androidx.annotation.RequiresFlag;

            public class AndroidXApi {
              @SuppressWarnings("FlagAsRawString")
              @RequiresFlag("com.example.androidx.my_flag")
              public boolean myFlagApi() { return true; }

              @ChecksFlag("com.example.androidx.my_flag")
              public static boolean isMyFlagEnabled() { return true; }

              @ChecksFlag("com.example.androidx.other_flag")
              public static boolean isOtherFlagEnabled() { return true; }
            }
            """
          )
          .indented(),
        java(
            """
            package test.pkg;
            import android.annotation.RequiresFlag;
            import test.androidx.AndroidXApi;
            import test.api.MyApi;
            import test.lib.FlagUtils;

            public class JavaTest {
              public void testCompiledApi(MyApi api) {
                if (FlagUtils.isFoobarEnabled()) {
                  api.foobarApi(); // TODO(b/512841854): Should be OK
                }
                if (FlagUtils.isUnrelatedEnabled()) {
                  api.foobarApi(); // ERROR: checks a different flag
                }
                if (com.repackaged.foobar.Flags.foobar()) {
                  api.foobarApi(); // TODO(b/512841854): Should be OK
                }
              }

              @RequiresFlag(com.repackaged.foobar.Flags.FLAG_FOOBAR)
              public void testAnnotatedWithRepackagedFlag(MyApi api) {
                api.foobarApi(); // OK
              }

              public void testAndroidXRawString(AndroidXApi api) {
                if (AndroidXApi.isMyFlagEnabled()) {
                  api.myFlagApi(); // TODO(b/512841854): Should be OK
                }
                if (AndroidXApi.isOtherFlagEnabled()) {
                  api.myFlagApi(); // ERROR: checks a different flag
                }
                api.myFlagApi(); // ERROR: not guarded
              }
            }
            """
          )
          .indented(),
        requiresFlagAnnotationStub,
        androidxRequiresFlagAnnotationStub,
        checksFlagAnnotationStub,
        androidxChecksFlagAnnotationStub,
      )
      .run()
      .expect(
        """
        src/test/pkg/JavaTest.java:10: Error: Method foobarApi() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method testCompiledApi with @RequiresFlag(Flags.foobar) to transfer requirement to caller) [FlaggedApi]
              api.foobarApi(); // TODO(b/512841854): Should be OK
              ~~~~~~~~~~~~~~~
        src/test/pkg/JavaTest.java:13: Error: Method foobarApi() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method testCompiledApi with @RequiresFlag(Flags.foobar) to transfer requirement to caller) [FlaggedApi]
              api.foobarApi(); // ERROR: checks a different flag
              ~~~~~~~~~~~~~~~
        src/test/pkg/JavaTest.java:16: Error: Method foobarApi() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method testCompiledApi with @RequiresFlag(Flags.foobar) to transfer requirement to caller) [FlaggedApi]
              api.foobarApi(); // TODO(b/512841854): Should be OK
              ~~~~~~~~~~~~~~~
        src/test/pkg/JavaTest.java:27: Error: Method myFlagApi() is a flagged API and should be inside an if (Flags.myFlag()) check (or annotate the surrounding method testAndroidXRawString with @RequiresFlag(Flags.my_flag) to transfer requirement to caller) [FlaggedApi]
              api.myFlagApi(); // TODO(b/512841854): Should be OK
              ~~~~~~~~~~~~~~~
        src/test/pkg/JavaTest.java:30: Error: Method myFlagApi() is a flagged API and should be inside an if (Flags.myFlag()) check (or annotate the surrounding method testAndroidXRawString with @RequiresFlag(Flags.my_flag) to transfer requirement to caller) [FlaggedApi]
              api.myFlagApi(); // ERROR: checks a different flag
              ~~~~~~~~~~~~~~~
        src/test/pkg/JavaTest.java:32: Error: Method myFlagApi() is a flagged API and should be inside an if (Flags.myFlag()) check (or annotate the surrounding method testAndroidXRawString with @RequiresFlag(Flags.my_flag) to transfer requirement to caller) [FlaggedApi]
            api.myFlagApi(); // ERROR: not guarded
            ~~~~~~~~~~~~~~~
        6 errors
        """
      )
  }

  fun testSourceConstantAliasAndExportedFlags() {
    lint()
      .files(
        java(
            """
            package com.example.foobar;
            public class Flags {
              public static final String FLAG_FOOBAR = "com.example.foobar.foobar";
              public static boolean foobar() { return true; }
            }
            """
          )
          .indented(),
        java(
            """
            package com.example.foobar;
            public class ExportedFlags {
              public static final String FLAG_FOOBAR = "com.example.foobar.foobar";
              public static boolean foobar() { return true; }
            }
            """
          )
          .indented(),
        java(
            """
            package test.pkg;
            import android.annotation.RequiresFlag;
            import com.example.foobar.ExportedFlags;
            import com.example.foobar.Flags;

            public class AliasOwner {
              public static final String MY_ALIAS = Flags.FLAG_FOOBAR;

              @RequiresFlag(MY_ALIAS)
              public void aliasedApi() {}

              @RequiresFlag(ExportedFlags.FLAG_FOOBAR)
              public void exportedApi() {}
            }
            """
          )
          .indented(),
        java(
            """
            package test.pkg;
            import android.annotation.RequiresFlag;
            import com.example.foobar.ExportedFlags;
            import com.example.foobar.Flags;

            public class JavaTest {
              public void test(AliasOwner api) {
                if (Flags.foobar()) {
                  api.aliasedApi(); // OK
                  api.exportedApi(); // OK
                }
                if (ExportedFlags.foobar()) {
                  api.aliasedApi(); // OK
                  api.exportedApi(); // OK
                }
                api.aliasedApi(); // ERROR 1: suggests Flags.foobar(), not AliasOwner.myAlias()
                api.exportedApi(); // ERROR 2: suggests ExportedFlags.foobar()
              }

              @RequiresFlag(Flags.FLAG_FOOBAR)
              public void testEnclosingFlags(AliasOwner api) {
                api.aliasedApi(); // OK
                api.exportedApi(); // OK
              }

              @RequiresFlag(AliasOwner.MY_ALIAS)
              public void testEnclosingAlias(AliasOwner api) {
                api.aliasedApi(); // OK
                api.exportedApi(); // OK
              }
            }
            """
          )
          .indented(),
        requiresFlagAnnotationStub,
      )
      .run()
      .expect(
        """
        src/test/pkg/JavaTest.java:16: Error: Method aliasedApi() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method test with @RequiresFlag(Flags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
            api.aliasedApi(); // ERROR 1: suggests Flags.foobar(), not AliasOwner.myAlias()
            ~~~~~~~~~~~~~~~~
        src/test/pkg/JavaTest.java:17: Error: Method exportedApi() is a flagged API and should be inside an if (ExportedFlags.foobar()) check (or annotate the surrounding method test with @RequiresFlag(ExportedFlags.FLAG_FOOBAR) to transfer requirement to caller) [FlaggedApi]
            api.exportedApi(); // ERROR 2: suggests ExportedFlags.foobar()
            ~~~~~~~~~~~~~~~~~
        2 errors
        """
      )
  }

  fun testMissingFlagsEdgeCases() {
    lint()
      .files(
        binaryStub(
          "libs/api.jar",
          stubSources =
            listOf(
              java(
                  """
                  package test.api;
                  import android.annotation.RequiresFlag;

                  public class EdgeApi {
                    @RequiresFlag("dotless_flag")
                    public void dotlessApi() {}

                    @RequiresFlag(".leading_dot")
                    public void leadingDotApi() {}

                    @RequiresFlag("trailing_dot.")
                    public void trailingDotApi() {}
                  }
                  """
                )
                .indented()
            ),
          compileOnly = listOf(requiresFlagAnnotationStub),
        ),
        java(
            """
            package test.pkg;
            import test.api.EdgeApi;

            public class JavaTest {
              public void test(EdgeApi api) {
                api.dotlessApi(); // ERROR: dotless flag string still reported
                api.leadingDotApi(); // ERROR: leading dot falls back to Flags class name
                api.trailingDotApi(); // OK: malformed empty flag name ignored
              }
            }
            """
          )
          .indented(),
      )
      .run()
      .expect(
        """
        src/test/pkg/JavaTest.java:6: Error: Method dotlessApi() is a flagged API and should be inside an if (Flags.dotlessFlag()) check (or annotate the surrounding method test with @RequiresFlag(Flags.dotless_flag) to transfer requirement to caller) [FlaggedApi]
            api.dotlessApi(); // ERROR: dotless flag string still reported
            ~~~~~~~~~~~~~~~~
        src/test/pkg/JavaTest.java:7: Error: Method leadingDotApi() is a flagged API and should be inside an if (Flags.leadingDot()) check (or annotate the surrounding method test with @RequiresFlag(Flags.leading_dot) to transfer requirement to caller) [FlaggedApi]
            api.leadingDotApi(); // ERROR: leading dot falls back to Flags class name
            ~~~~~~~~~~~~~~~~~~~
        2 errors
        """
      )
  }

  fun testFlagStringMatchingPaths() {
    val compiledFlags =
      java(
          """
          package com.example.foobar;

          public class Flags {
            public static final String FLAG_FOOBAR = "com.example.foobar.foobar";
          }
          """
        )
        .indented()
    lint()
      .files(
        binaryStub(
          "libs/api.jar",
          stubSources =
            listOf(
              java(
                  """
                  package test.api;
                  import android.annotation.RequiresFlag;
                  import com.example.foobar.Flags;

                  public class MyApi {
                    @RequiresFlag(Flags.FLAG_FOOBAR)
                    public void foobarApi() {}
                  }
                  """
                )
                .indented()
            ),
          compileOnly = listOf(compiledFlags, requiresFlagAnnotationStub),
        ),
        java(
            """
            package com.other.foobar;

            public class Flags {
              public static final String FLAG_FOOBAR = "com.other.foobar.foobar";
            }
            """
          )
          .indented(),
        java(
            """
            package test.pkg;
            import android.annotation.RequiresFlag;
            import android.platform.test.annotations.EnableFlags;
            import android.platform.test.annotations.RequiresFlagsEnabled;
            import test.api.MyApi;

            @SuppressWarnings("FlagAsRawString")
            public class JavaTest {
              private static final String PREFIX = "com.example.foobar.";
              private static final String EMPTY = "";

              @RequiresFlag(com.other.foobar.Flags.FLAG_FOOBAR)
              public void sameFieldNameDifferentValue(MyApi api) {
                api.foobarApi(); // ERROR: different string value
              }

              @RequiresFlag("com.example.foobar.foobar")
              public void matchingRawString(MyApi api) {
                api.foobarApi(); // OK
              }

              @RequiresFlag("com.example.foobar.other")
              public void nonMatchingRawString(MyApi api) {
                api.foobarApi(); // ERROR: different raw string
              }

              @EnableFlags("com.example.foobar.foobar")
              public void matchingEnableFlagsWithoutFlagsClass(MyApi api) {
                api.foobarApi(); // OK
              }

              @EnableFlags("com.example.foobar.other")
              public void nonMatchingEnableFlagsWithoutFlagsClass(MyApi api) {
                api.foobarApi(); // ERROR: different flag in @EnableFlags
              }

              @RequiresFlagsEnabled("com.example.foobar.foobar")
              public void matchingRequiresFlagsEnabledWithoutFlagsClass(MyApi api) {
                api.foobarApi(); // OK
              }

              @RequiresFlagsEnabled("com.example.foobar.other")
              public void nonMatchingRequiresFlagsEnabledWithoutFlagsClass(MyApi api) {
                api.foobarApi(); // ERROR: different flag in @RequiresFlagsEnabled
              }

              @RequiresFlag(PREFIX + "foobar")
              public void matchingConcatenation(MyApi api) {
                api.foobarApi(); // OK
              }

              @RequiresFlag("")
              public void emptyLiteralGuard(MyApi api) {
                api.foobarApi(); // ERROR: empty literal
              }

              @RequiresFlag(EMPTY)
              public void emptyConstantGuard(MyApi api) {
                api.foobarApi(); // ERROR: empty constant
              }

              @RequiresFlag("")
              public void emptyApi() {}

              public void callEmptyApi() {
                emptyApi(); // OK: malformed empty flag string ignored
              }
            }
            """
          )
          .indented(),
        kotlin(
            """
            package test.pkg
            import android.annotation.RequiresFlag
            import test.api.MyApi

            const val MATCHING_FLAG = "com.example.foobar.foobar"
            const val OTHER_FLAG = "com.example.foobar.other"

            class KotlinTest {
              @RequiresFlag(MATCHING_FLAG)
              fun matchingConstVal(api: MyApi) {
                api.foobarApi() // OK
              }

              @RequiresFlag(OTHER_FLAG)
              fun nonMatchingConstVal(api: MyApi) {
                api.foobarApi() // ERROR: different Kotlin const val
              }
            }
            """
          )
          .indented(),
        requiresFlagAnnotationStub,
        enableFlagsAnnotationStub,
        requiresFlagsEnabledAnnotationStub,
      )
      .run()
      .expect(
        """
        src/test/pkg/JavaTest.java:14: Error: Method foobarApi() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method sameFieldNameDifferentValue with @RequiresFlag(Flags.foobar) to transfer requirement to caller) [FlaggedApi]
            api.foobarApi(); // ERROR: different string value
            ~~~~~~~~~~~~~~~
        src/test/pkg/JavaTest.java:24: Error: Method foobarApi() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method nonMatchingRawString with @RequiresFlag(Flags.foobar) to transfer requirement to caller) [FlaggedApi]
            api.foobarApi(); // ERROR: different raw string
            ~~~~~~~~~~~~~~~
        src/test/pkg/JavaTest.java:34: Error: Method foobarApi() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method nonMatchingEnableFlagsWithoutFlagsClass with @RequiresFlag(Flags.foobar) to transfer requirement to caller) [FlaggedApi]
            api.foobarApi(); // ERROR: different flag in @EnableFlags
            ~~~~~~~~~~~~~~~
        src/test/pkg/JavaTest.java:44: Error: Method foobarApi() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method nonMatchingRequiresFlagsEnabledWithoutFlagsClass with @RequiresFlag(Flags.foobar) to transfer requirement to caller) [FlaggedApi]
            api.foobarApi(); // ERROR: different flag in @RequiresFlagsEnabled
            ~~~~~~~~~~~~~~~
        src/test/pkg/JavaTest.java:52: Error: Invalid @RequiresFlag descriptor; should be package.name [FlaggedApi]
          @RequiresFlag("")
                        ~~
        src/test/pkg/JavaTest.java:54: Error: Method foobarApi() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method emptyLiteralGuard with @RequiresFlag(Flags.foobar) to transfer requirement to caller) [FlaggedApi]
            api.foobarApi(); // ERROR: empty literal
            ~~~~~~~~~~~~~~~
        src/test/pkg/JavaTest.java:59: Error: Method foobarApi() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method emptyConstantGuard with @RequiresFlag(Flags.foobar) to transfer requirement to caller) [FlaggedApi]
            api.foobarApi(); // ERROR: empty constant
            ~~~~~~~~~~~~~~~
        src/test/pkg/JavaTest.java:62: Error: Invalid @RequiresFlag descriptor; should be package.name [FlaggedApi]
          @RequiresFlag("")
                        ~~
        src/test/pkg/KotlinTest.kt:16: Error: Method foobarApi() is a flagged API and should be inside an if (Flags.foobar()) check (or annotate the surrounding method nonMatchingConstVal with @RequiresFlag(Flags.foobar) to transfer requirement to caller) [FlaggedApi]
            api.foobarApi() // ERROR: different Kotlin const val
            ~~~~~~~~~~~~~~~
        9 errors
        """
      )
  }

  fun testFlagFieldFallbackWithoutInitializer() {
    val compiledFlags =
      java(
          """
          package com.example.foobar;

          public class Flags {
            public static final String FLAG_UNINIT = "com.example.foobar.uninit";
          }
          """
        )
        .indented()
    lint()
      .files(
        binaryStub(
          "libs/basetest.jar",
          stubSources =
            listOf(
              java(
                  """
                  package test.base;
                  import android.platform.test.annotations.RequiresFlagsEnabled;
                  import com.example.foobar.Flags;

                  @RequiresFlagsEnabled(Flags.FLAG_UNINIT)
                  public class CompiledBaseTest {}
                  """
                )
                .indented(),
              java(
                  """
                  package test.api;
                  import android.annotation.RequiresFlag;
                  import com.example.foobar.Flags;

                  public class CompiledMyApi {
                    @RequiresFlag(Flags.FLAG_UNINIT)
                    public void compiledUninitApi() {}
                  }
                  """
                )
                .indented(),
            ),
          compileOnly = listOf(compiledFlags, requiresFlagAnnotationStub, requiresFlagsEnabledAnnotationStub),
        ),
        java(
            """
            package com.example.foobar;

            public class Flags {
              public static final String FLAG_CONST = "com.example.foobar.const_flag";
              public static final String FLAG_UNINIT = init();
              public static final String FLAG_OTHER_UNINIT = init();
              public static final String FLAG_EMPTY = "";
              private static String init() { return ""; }
              public static boolean uninit() { return true; }
              public static boolean empty() { return true; }
            }
            """
          )
          .indented(),
        java(
            """
            package test.api;
            import android.annotation.RequiresFlag;
            import com.example.foobar.Flags;

            public class MyApi {
              @RequiresFlag(Flags.FLAG_UNINIT)
              public void uninitApi() {}

              @RequiresFlag(Flags.FLAG_EMPTY)
              public void emptyConstApi() {}
            }
            """
          )
          .indented(),
        java(
            """
            package test.pkg;
            import android.annotation.RequiresFlag;
            import android.platform.test.annotations.EnableFlags;
            import com.example.foobar.Flags;
            import test.api.CompiledMyApi;
            import test.api.MyApi;
            import test.base.CompiledBaseTest;

            public class JavaTest {
              @RequiresFlag(Flags.FLAG_UNINIT)
              public void singleFieldFallback(MyApi api) {
                api.uninitApi(); // OK
              }

              @EnableFlags({Flags.FLAG_CONST, Flags.FLAG_UNINIT})
              public void mixedArrayFieldFallback(MyApi api, CompiledMyApi compiledApi) {
                api.uninitApi(); // OK: falls back per element when FLAG_UNINIT has no constant initializer
                compiledApi.compiledUninitApi(); // OK: flagString != null still falls back per element for FLAG_UNINIT
              }

              @RequiresFlag(Flags.FLAG_OTHER_UNINIT)
              public void differentUninitField(MyApi api) {
                api.uninitApi(); // ERROR: different field
              }

              @RequiresFlag(Flags.FLAG_EMPTY)
              public void emptyConstDoesNotFallbackToField(MyApi api) {
                api.emptyConstApi(); // ERROR: empty string constant does not match
              }

              public static class CompiledSubTest extends CompiledBaseTest {
                public void inheritedCompiledGuard(MyApi api) {
                  api.uninitApi(); // OK: compiled annotation resolves string to Flags.FLAG_UNINIT
                }
              }
            }
            """
          )
          .indented(),
        requiresFlagAnnotationStub,
        enableFlagsAnnotationStub,
        requiresFlagsEnabledAnnotationStub,
      )
      .run()
      .expect(
        """
        src/test/pkg/JavaTest.java:23: Error: Method uninitApi() is a flagged API and should be inside an if (Flags.uninit()) check (or annotate the surrounding method differentUninitField with @RequiresFlag(Flags.FLAG_UNINIT) to transfer requirement to caller) [FlaggedApi]
            api.uninitApi(); // ERROR: different field
            ~~~~~~~~~~~~~~~
        src/test/pkg/JavaTest.java:28: Error: Method emptyConstApi() is a flagged API and should be inside an if (Flags.empty()) check (or annotate the surrounding method emptyConstDoesNotFallbackToField with @RequiresFlag(Flags.FLAG_EMPTY) to transfer requirement to caller) [FlaggedApi]
            api.emptyConstApi(); // ERROR: empty string constant does not match
            ~~~~~~~~~~~~~~~~~~~
        2 errors
        """
      )
  }
}

private val flaggedApiAnnotationStub: TestFile =
  java(
      """
      package android.annotation; // HIDE-FROM-DOCUMENTATION

      import static java.lang.annotation.ElementType.ANNOTATION_TYPE;
      import static java.lang.annotation.ElementType.CONSTRUCTOR;
      import static java.lang.annotation.ElementType.FIELD;
      import static java.lang.annotation.ElementType.METHOD;
      import static java.lang.annotation.ElementType.TYPE;

      import java.lang.annotation.Retention;
      import java.lang.annotation.RetentionPolicy;
      import java.lang.annotation.Target;

      @Target({TYPE, METHOD, CONSTRUCTOR, FIELD, ANNOTATION_TYPE})
      @Retention(RetentionPolicy.CLASS)
      public @interface FlaggedApi {
          String value();
      }
      """
    )
    .indented()

private val requiresFlagAnnotationStub: TestFile =
  java(
      """
      package android.annotation; // HIDE-FROM-DOCUMENTATION

      import static java.lang.annotation.ElementType.ANNOTATION_TYPE;
      import static java.lang.annotation.ElementType.CONSTRUCTOR;
      import static java.lang.annotation.ElementType.FIELD;
      import static java.lang.annotation.ElementType.METHOD;
      import static java.lang.annotation.ElementType.TYPE;

      import java.lang.annotation.Retention;
      import java.lang.annotation.RetentionPolicy;
      import java.lang.annotation.Target;

      @Target({TYPE, METHOD, CONSTRUCTOR, FIELD, ANNOTATION_TYPE})
      @Retention(RetentionPolicy.CLASS)
      public @interface RequiresFlag {
          String value();
      }
      """
    )
    .indented()

private val androidxRequiresFlagAnnotationStub: TestFile =
  java(
      """
      package androidx.annotation; // HIDE-FROM-DOCUMENTATION

      import static java.lang.annotation.ElementType.ANNOTATION_TYPE;
      import static java.lang.annotation.ElementType.CONSTRUCTOR;
      import static java.lang.annotation.ElementType.FIELD;
      import static java.lang.annotation.ElementType.METHOD;
      import static java.lang.annotation.ElementType.TYPE;

      import java.lang.annotation.Retention;
      import java.lang.annotation.RetentionPolicy;
      import java.lang.annotation.Target;

      @Target({TYPE, METHOD, CONSTRUCTOR, FIELD, ANNOTATION_TYPE})
      @Retention(RetentionPolicy.CLASS)
      public @interface RequiresFlag {
          String value();
      }
      """
    )
    .indented()

private val enableFlagsAnnotationStub: TestFile =
  java(
      """
      package android.platform.test.annotations;

      import java.lang.annotation.ElementType;
      import java.lang.annotation.Repeatable;
      import java.lang.annotation.Retention;
      import java.lang.annotation.RetentionPolicy;
      import java.lang.annotation.Target;

      @Retention(RetentionPolicy.RUNTIME)
      @Target({ElementType.METHOD, ElementType.TYPE})
      @Repeatable(value = EnableFlagSet.class)
      public @interface EnableFlags {
          String[] value();
      }
      """
    )
    .indented()

private val enableFlagSetAnnotationStub: TestFile =
  java(
      """
      package android.platform.test.annotations;

      import java.lang.annotation.ElementType;
      import java.lang.annotation.Retention;
      import java.lang.annotation.RetentionPolicy;
      import java.lang.annotation.Target;

      @Retention(RetentionPolicy.RUNTIME)
      @Target({ElementType.METHOD, ElementType.TYPE})
      public @interface EnableFlagSet {
          EnableFlags[] value();
      }
      """
    )
    .indented()

private val disableFlagsAnnotationStub: TestFile =
  java(
      """
      package android.platform.test.annotations;

      import java.lang.annotation.ElementType;
      import java.lang.annotation.Retention;
      import java.lang.annotation.RetentionPolicy;
      import java.lang.annotation.Target;

      @Retention(RetentionPolicy.RUNTIME)
      @Target({ElementType.METHOD, ElementType.TYPE})
      public @interface DisableFlags {
          String[] value();
      }
      """
    )
    .indented()

private val requiresFlagsEnabledAnnotationStub: TestFile =
  java(
      """
      package android.platform.test.annotations;

      import java.lang.annotation.ElementType;
      import java.lang.annotation.Inherited;
      import java.lang.annotation.Retention;
      import java.lang.annotation.RetentionPolicy;
      import java.lang.annotation.Target;

      @Retention(RetentionPolicy.RUNTIME)
      @Target({ElementType.METHOD, ElementType.TYPE})
      @Inherited
      public @interface RequiresFlagsEnabled {
          String[] value();
      }
      """
    )
    .indented()

private val requiresFlagsDisabledAnnotationStub: TestFile =
  java(
      """
      package android.platform.test.annotations;

      import java.lang.annotation.ElementType;
      import java.lang.annotation.Inherited;
      import java.lang.annotation.Retention;
      import java.lang.annotation.RetentionPolicy;
      import java.lang.annotation.Target;

      @Retention(RetentionPolicy.RUNTIME)
      @Target({ElementType.METHOD, ElementType.TYPE})
      @Inherited
      public @interface RequiresFlagsDisabled {
          String[] value();
      }
      """
    )
    .indented()

private val checksFlagAnnotationStub: TestFile =
  java(
      """
      package android.annotation; // HIDE-FROM-DOCUMENTATION

      import static java.lang.annotation.ElementType.FIELD;
      import static java.lang.annotation.ElementType.METHOD;

      import java.lang.annotation.Retention;
      import java.lang.annotation.RetentionPolicy;
      import java.lang.annotation.Target;

      @Target({METHOD, FIELD})
      @Retention(RetentionPolicy.CLASS)
      public @interface ChecksFlag {
          String value() default "";
      }
      """
    )
    .indented()

private val androidxChecksFlagAnnotationStub: TestFile =
  kotlin(
      """
      package androidx.annotation // HIDE-FROM-DOCUMENTATION

      @Retention(AnnotationRetention.BINARY)
      @Target(
        AnnotationTarget.FUNCTION,
        AnnotationTarget.PROPERTY_GETTER,
        AnnotationTarget.FIELD,
      )
      public annotation class ChecksFlag(public val value: String)
      """
    )
    .indented()
