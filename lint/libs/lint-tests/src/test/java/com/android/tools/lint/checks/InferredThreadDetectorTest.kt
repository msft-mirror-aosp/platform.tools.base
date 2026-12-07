/*
 * Copyright (C) 2024 The Android Open Source Project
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
package com.android.tools.lint.checks

import com.android.tools.lint.LintCliFlags.ERRNO_SUCCESS
import com.android.tools.lint.MainTest
import com.android.tools.lint.checks.InferredThreadDetector.Thread
import com.android.tools.lint.checks.infrastructure.LintDetectorTest
import com.android.tools.lint.checks.infrastructure.TestLintTask
import com.android.tools.lint.checks.infrastructure.TestMode
import com.android.tools.lint.client.api.LintBaseline
import com.google.common.truth.Truth
import java.io.File

@Suppress("LintDocExample")
class InferredThreadDetectorTest : AbstractCheckTest() {
  override fun getDetector() = InferredThreadDetector()

  override fun lint(): TestLintTask {
    val task = super.lint()
    task.skipTestModes(TestMode.PARENTHESIZED, TestMode.FULLY_QUALIFIED, TestMode.REORDER_ARGUMENTS)

    task.skipTestModes(TestMode.JVM_OVERLOADS) // TODO

    // `TYPE_ALIAS` generates nonsense code, declaring top-level alias to local type
    task.skipTestModes(TestMode.TYPE_ALIAS)
    return task
  }

  fun testUnsignedLiteral() {
    lint()
      .files(
        kotlin(
            """
            package test.pkg
            import androidx.annotation.AnyThread
            import androidx.annotation.UiThread

            @UiThread fun f(): UInt = 42

            @UiThread fun g() = 45UL

            @AnyThread fun h() {
                f()
                g()
            }
            """
              .trimIndent()
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/test.kt:10: Error: Call must be from @{Main,Ui}Thread, but context is allowing @AnyThread [ThreadConstraint]
            f()
            ~~~
        src/test/pkg/test.kt:11: Error: Call must be from @{Main,Ui}Thread, but context is allowing @AnyThread [ThreadConstraint]
            g()
            ~~~
        2 errors
        """
          .trimIndent()
      )
  }

  fun testDefaultParameters() {
    lint()
      .files(
        kotlin(
            """
            package test.pkg
            import androidx.annotation.UiThread
            import androidx.annotation.WorkerThread

            @WorkerThread fun loadId(): Int = 0

            @UiThread fun render(id: Int = loadId()) {}

            @UiThread fun a() = render()

            @UiThread fun b() = render()

            @UiThread fun uncalledRender(id: Int = loadId()) {}
            """
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/test.kt:7: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
        @UiThread fun render(id: Int = loadId()) {}
                                       ~~~~~~~~
        src/test/pkg/test.kt:13: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
        @UiThread fun uncalledRender(id: Int = loadId()) {}
                                               ~~~~~~~~
        2 errors
        """
          .trimIndent()
      )
  }

  fun testInferenceFromDefaultParameters() {
    lint()
      .files(
        kotlin(
            """
            package test.pkg
            import androidx.annotation.UiThread
            import androidx.annotation.WorkerThread

            @WorkerThread fun loadId(): Int = 0

            fun middle(id: Int = loadId()): Int = id // `loadId`'s effects are incurred only by the calls omitting `id`

            @UiThread fun ui() = middle()

            @UiThread fun uiExplicit() = middle(5)
            """
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/test.kt:9: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
        @UiThread fun ui() = middle()
                             ~~~~~~~~
        1 error
        """
          .trimIndent()
      )
  }

  fun testDefaultArgumentsInstantiatedWithCall() {
    lint()
      .files(
        kotlin(
            """
            package test.pkg
            import androidx.annotation.UiThread
            import androidx.annotation.WorkerThread

            @WorkerThread fun worker() { }

            @UiThread fun updateUi() { }

            class Loader {
                fun load(): Int { worker(); return 0 }
                fun render(id: Int = load()) { }
            }

            fun finish(action: () -> Unit): Boolean { action(); return true }

            fun runThen(action: () -> Unit, done: Boolean = finish(action)) { }

            fun runOrDefault(action: () -> Unit = { worker() }) = action()

            @UiThread fun ui() {
                Loader().render() // error: the default argument calls `worker` through `load` on the receiver
                Loader().render(0)
                runThen({ worker() }) // error: the default argument runs the supplied `action`
                runThen({ worker() }, false)
                runThen({ updateUi() })
                runOrDefault() // error: the default `action` calls `worker`
                runOrDefault { updateUi() }
            }
            """
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/Loader.kt:21: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
            Loader().render() // error: the default argument calls `worker` through `load` on the receiver
                     ~~~~~~~~
        src/test/pkg/Loader.kt:23: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
            runThen({ worker() }) // error: the default argument runs the supplied `action`
            ~~~~~~~~~~~~~~~~~~~~~
        src/test/pkg/Loader.kt:26: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
            runOrDefault() // error: the default `action` calls `worker`
            ~~~~~~~~~~~~~~
        3 errors
        """
          .trimIndent()
      )
  }

  fun testDefaultArgumentsOfConstructorsAndAbstractMethods() {
    lint()
      .files(
        kotlin(
            """
            package test.pkg
            import androidx.annotation.UiThread
            import androidx.annotation.WorkerThread

            @WorkerThread fun loadId(): Int = 0

            // A bodyless constructor with a default argument isn't trivial (`@AnyThread`): its effects are inferred
            class Holder(val id: Int = loadId())

            interface Repo {
                fun fetch(id: Int = loadId())
            }

            @UiThread fun ui(repo: Repo) {
                Holder() // error: the constructor's default argument
                Holder(1)
                repo.fetch() // error: the abstract method's default argument
                repo.fetch(1)
            }
            """
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/Holder.kt:15: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
            Holder() // error: the constructor's default argument
            ~~~~~~~~
        src/test/pkg/Holder.kt:17: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
            repo.fetch() // error: the abstract method's default argument
                 ~~~~~~~
        2 errors
        """
          .trimIndent()
      )
  }

  fun `test generated no-arg constructor running primary constructor's defaults`() {
    lint()
      .files(
        kotlin(
            """
            package test.pkg
            import androidx.annotation.WorkerThread

            @WorkerThread fun loadId(): Int = 0

            // Kotlin emits a no-arg `Simple()` for Java, which has no body but runs the default `loadId()`
            class Simple(val id: Int = loadId())

            open class Base

            // UAST gives the no-arg `Impl()` a copy of the primary constructor's body (the superclass call and `init` block), without the default
            class Impl(val id: Int = loadId()) : Base() {
              init {
                require(id >= 0)
              }
            }
            """
          )
          .indented(),
        java(
            """
            package test.pkg;

            import androidx.annotation.UiThread;

            public class Client {
                @UiThread
                void ui() {
                    new Simple(); // error
                    new Simple(1);
                    new Impl(); // error
                    new Impl(1);
                }
            }
            """
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/Client.java:8: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
                new Simple(); // error
                ~~~~~~~~~~~~
        src/test/pkg/Client.java:10: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
                new Impl(); // error
                ~~~~~~~~~~
        2 errors
        """
          .trimIndent()
      )
  }

  fun `test JvmOverloads-generated overloads running defaults`() {
    lint()
      .files(
        kotlin(
            """
            package test.pkg
            import androidx.annotation.UiThread
            import androidx.annotation.WorkerThread

            @WorkerThread fun loadId(): Int = 0

            // `@JvmOverloads` overloads supply their own parameters (and receiver) and default the rest
            class Config @JvmOverloads constructor(val a: Int = 0, val b: Int = loadId())
            @JvmOverloads fun load(a: Int = 0, b: Int = loadId()) {}
            @JvmOverloads fun String.tag(n: Int = loadId()) = this

            // Default reported once, not once per overload
            class Widget @UiThread @JvmOverloads constructor(val x: Int = loadId()) // error
            @UiThread @JvmOverloads fun show(x: Int = loadId()) {} // error
            """
          )
          .indented(),
        java(
            """
            package test.pkg;

            import androidx.annotation.UiThread;
            import androidx.annotation.WorkerThread;

            public class Client {
                @UiThread
                void ui() {
                    new Config(); // error
                    new Config(1); // error
                    new Config(1, 2);
                    ConfigKt.load(); // error
                    ConfigKt.load(1); // error
                    ConfigKt.load(1, 2);
                    ConfigKt.tag("s"); // error
                    ConfigKt.tag("s", 1);
                    new Widget();
                    ConfigKt.show();
                }

                @WorkerThread
                void worker() {
                    new Widget(); // error
                    ConfigKt.show(); // error
                }
            }
            """
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/Client.java:9: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
                new Config(); // error
                ~~~~~~~~~~~~
        src/test/pkg/Client.java:10: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
                new Config(1); // error
                ~~~~~~~~~~~~~
        src/test/pkg/Client.java:12: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
                ConfigKt.load(); // error
                         ~~~~~~
        src/test/pkg/Client.java:13: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
                ConfigKt.load(1); // error
                         ~~~~~~~
        src/test/pkg/Client.java:15: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
                ConfigKt.tag("s"); // error
                         ~~~~~~~~
        src/test/pkg/Client.java:23: Error: Call must be from @{Main,Ui}Thread, but context is allowing @WorkerThread [ThreadConstraint]
                new Widget(); // error
                ~~~~~~~~~~~~
        src/test/pkg/Client.java:24: Error: Call must be from @{Main,Ui}Thread, but context is allowing @WorkerThread [ThreadConstraint]
                ConfigKt.show(); // error
                         ~~~~~~
        src/test/pkg/Config.kt:13: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
        class Widget @UiThread @JvmOverloads constructor(val x: Int = loadId()) // error
                                                                      ~~~~~~~~
        src/test/pkg/Config.kt:14: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
        @UiThread @JvmOverloads fun show(x: Int = loadId()) {} // error
                                                  ~~~~~~~~
        9 errors
        """
          .trimIndent()
      )
  }

  fun `test property init as part of constructor inference`() {
    lint()
      .files(
        kotlin(
            """
            package test.pkg
            import androidx.annotation.UiThread
            import androidx.annotation.WorkerThread

            @WorkerThread fun loadId(): Int = 0

            // The "bodyless" constructor still runs the property initializer
            class Holder {
                val id = loadId()
            }

            class Pure {
                val id = 5
            }

            @UiThread fun show() {
                Holder() // error
                Pure() // ok
            }

            @WorkerThread fun load() {
                Holder() // ok
                Pure() // ok
            }
            """
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/Holder.kt:17: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
            Holder() // error
            ~~~~~~~~
        1 error
        """
          .trimIndent()
      )
  }

  fun `test property init checked against constructor's annotation`() {
    lint()
      .files(
        kotlin(
            """
            package test.pkg
            import androidx.annotation.UiThread
            import androidx.annotation.WorkerThread

            @WorkerThread fun loadId(): Int = 0

            // Neither the default argument's own method nor the synthetic no-arg constructor (delegating to this one) reports it again
            class Widget @UiThread constructor(x: Int = 0) {
                val id = loadId() // error
            }

            // A delegating constructor doesn't run the initializers itself: its delegation call is reported instead
            class Delegating @WorkerThread constructor(x: Int) {
                val id = loadId()
                @UiThread constructor(s: String) : this(s.length) // error
            }
            """
          )
          .indented(),
        java(
            """
            package test.pkg;

            import androidx.annotation.UiThread;
            import androidx.annotation.WorkerThread;

            public class JavaWidget {
                private final int id = loadId(); // error

                @UiThread
                public JavaWidget() {}

                @WorkerThread
                private static int loadId() {
                    return 0;
                }
            }
            """
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/JavaWidget.java:7: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
            private final int id = loadId(); // error
                                   ~~~~~~~~
        src/test/pkg/Widget.kt:9: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
            val id = loadId() // error
                     ~~~~~~~~
        src/test/pkg/Widget.kt:15: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
            @UiThread constructor(s: String) : this(s.length) // error
                                               ~~~~~~~~~~~~~~
        3 errors
        """
          .trimIndent()
      )
  }

  fun `test conflicting property inits`() {
    lint()
      .files(
        kotlin(
            """
            package test.pkg
            import androidx.annotation.UiThread
            import androidx.annotation.WorkerThread

            @WorkerThread fun loadId(): Int = 0
            @UiThread fun makeView(): Any = Any()

            class Mixed {
                val id = loadId()
                val view = makeView() // error
            }

            class MixedBody {
                val id = loadId()
                constructor() { makeView() } // error
            }

            fun main() {
                Mixed() // no redundant warning
                MixedBody() // no redundant warning
            }
            """
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/Mixed.kt:10: Error: Initializer must run from @{Main,Ui}Thread, incompatible with an earlier initializer that must run from @WorkerThread [ThreadConstraint]
            val view = makeView() // error
                       ~~~~~~~~~~
        src/test/pkg/Mixed.kt:15: Error: Constructor body must run from @{Main,Ui}Thread, incompatible with initializers that must run from @WorkerThread [ThreadConstraint]
            constructor() { makeView() } // error
                          ~~~~~~~~~~~~~~
        2 errors
        """
          .trimIndent()
      )
  }

  fun `test lambdas in Java instance initializers`() {
    lint()
      .files(
        java(
            """
            package test.pkg;

            import androidx.annotation.UiThread;
            import androidx.annotation.WorkerThread;

            class Init {
              interface Callback {
                @UiThread void run();
              }

              @WorkerThread static void work() { }

              // The declared constructor runs the initializer block
              static class WithConstructor {
                Callback fromBlock;
                { fromBlock = () -> work(); } // ERROR
                WithConstructor() { }
              }

              // The implicit constructor runs the field initializer and the initializer block
              static class WithoutConstructor {
                Callback field = () -> work(); // ERROR
                Callback fromBlock;
                { fromBlock = () -> work(); } // ERROR
              }
            }
            """
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/Init.java:16: Error: Call must be from @WorkerThread, but super method Callback.run(…) is allowing @{Main,Ui}Thread [ThreadConstraint]
            { fromBlock = () -> work(); } // ERROR
                                ~~~~~~
        src/test/pkg/Init.java:22: Error: Call must be from @WorkerThread, but super method Callback.run(…) is allowing @{Main,Ui}Thread [ThreadConstraint]
            Callback field = () -> work(); // ERROR
                                   ~~~~~~
        src/test/pkg/Init.java:24: Error: Call must be from @WorkerThread, but super method Callback.run(…) is allowing @{Main,Ui}Thread [ThreadConstraint]
            { fromBlock = () -> work(); } // ERROR
                                ~~~~~~
        3 errors
        """
          .trimIndent()
      )
  }

  fun `test Java instance initializers run by constructors`() {
    lint()
      .files(
        java(
            """
            package test.pkg;

            import androidx.annotation.UiThread;
            import androidx.annotation.WorkerThread;

            class Worker {
              @WorkerThread static int work() { return 0; }
            }

            // The implicit constructor runs the field initializer
            class Implicit {
              final int id = Worker.work();
            }

            // The implicit constructor runs the initializer block
            class ImplicitWithBlock {
              int id;
              { id = Worker.work(); }
            }

            // The explicit constructor runs the initializer block
            class ExplicitWithBlock {
              int id;
              { id = Worker.work(); }
              ExplicitWithBlock() { }
            }

            class Caller {
              @UiThread void show() {
                new Implicit(); // ERROR
                new ImplicitWithBlock(); // ERROR
                new ExplicitWithBlock(); // ERROR
              }

              @WorkerThread void load() {
                new Implicit(); // OK
                new ImplicitWithBlock(); // OK
                new ExplicitWithBlock(); // OK
              }
            }
            """
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/Worker.java:30: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
            new Implicit(); // ERROR
            ~~~~~~~~~~~~~~
        src/test/pkg/Worker.java:31: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
            new ImplicitWithBlock(); // ERROR
            ~~~~~~~~~~~~~~~~~~~~~~~
        src/test/pkg/Worker.java:32: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
            new ExplicitWithBlock(); // ERROR
            ~~~~~~~~~~~~~~~~~~~~~~~
        3 errors
        """
          .trimIndent()
      )
  }

  fun `test conflicting Java initializer block`() {
    lint()
      .files(
        java(
            """
            package test.pkg;

            import androidx.annotation.UiThread;
            import androidx.annotation.WorkerThread;

            class Mixed {
              @WorkerThread static int work() { return 0; }
              @UiThread static int ui() { return 0; }

              int id = work();
              int view;
              { view = ui(); } // ERROR
            }
            """
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/Mixed.java:12: Error: Initializer must run from @{Main,Ui}Thread, incompatible with an earlier initializer that must run from @WorkerThread [ThreadConstraint]
          { view = ui(); } // ERROR
          ~~~~~~~~~~~~~~~~
        1 error
        """
          .trimIndent()
      )
  }

  fun `test implicit constructor from different module`() {
    val project1 =
      project()
        .files(
          java(
              """
              package module1;

              import androidx.annotation.WorkerThread;

              public class Implicit {
                final int id = work();

                @WorkerThread static int work() { return 0; }
              }
              """
            )
            .indented(),
          SUPPORT_ANNOTATIONS_JAR,
        )

    val project2 =
      project()
        .files(
          java(
              """
              package module2;

              import androidx.annotation.UiThread;
              import module1.Implicit;

              class Caller {
                @UiThread void show() {
                  new Implicit(); // ERROR
                }
              }
              """
            )
            .indented(),
          SUPPORT_ANNOTATIONS_JAR,
        )
        .dependsOn(project1)

    lint()
      // Windows CI runs only the default mode; force the partial one, which is checked separately
      .testModes(TestMode.DEFAULT, TestMode.PARTIAL)
      .projects(project1, project2)
      .run()
      .expect(
        """
        src/module2/Caller.java:8: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
            new Implicit(); // ERROR
            ~~~~~~~~~~~~~~
        1 error
        """
          .trimIndent()
      )
  }

  fun `test static initializers`() {
    lint()
      .files(
        java(
            """
            package test.pkg;

            import androidx.annotation.UiThread;
            import androidx.annotation.WorkerThread;

            class Statics {
              interface Callback {
                @UiThread void run();
              }

              @WorkerThread static int work() { return 0; }
              static int viaWork() { return work(); }
              static int pure() { return 0; }

              static final int FIELD = work(); // WARNING
              static final int INDIRECT = viaWork(); // WARNING
              static final int PURE = pure(); // OK
              static {
                work(); // WARNING
              }
              static final Runnable LAMBDA = () -> work(); // OK: the lambda doesn't run during initialization
              static final Callback CALLBACK = () -> work(); // ERROR: the lambda is still checked against Callback.run()
              final int instance = work(); // OK: runs in constructors, in their callers' context

              interface Constants {
                int CONSTANT = work(); // WARNING
              }
            }
            """
          )
          .indented(),
        kotlin(
            """
            package test.pkg

            val topLevel = Statics.work() // WARNING

            object Obj {
              val prop = Statics.work() // WARNING
            }

            class WithCompanion {
              companion object {
                val prop = Statics.work() // WARNING
              }
            }
            """
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/Statics.java:22: Error: Call must be from @WorkerThread, but super method Callback.run(…) is allowing @{Main,Ui}Thread [ThreadConstraint]
          static final Callback CALLBACK = () -> work(); // ERROR: the lambda is still checked against Callback.run()
                                                 ~~~~~~
        src/test/pkg/Obj.kt:3: Warning: Top-level initialization has a call that must be from @WorkerThread [StaticInitializerThreadConstraint]
        val topLevel = Statics.work() // WARNING
                               ~~~~~~
        src/test/pkg/Obj.kt:6: Warning: object initialization has a call that must be from @WorkerThread [StaticInitializerThreadConstraint]
          val prop = Statics.work() // WARNING
                             ~~~~~~
        src/test/pkg/Obj.kt:11: Warning: companion object initialization has a call that must be from @WorkerThread [StaticInitializerThreadConstraint]
            val prop = Statics.work() // WARNING
                               ~~~~~~
        src/test/pkg/Statics.java:15: Warning: Class initialization has a call that must be from @WorkerThread [StaticInitializerThreadConstraint]
          static final int FIELD = work(); // WARNING
                                   ~~~~~~
        src/test/pkg/Statics.java:16: Warning: Class initialization has a call that must be from @WorkerThread [StaticInitializerThreadConstraint]
          static final int INDIRECT = viaWork(); // WARNING
                                      ~~~~~~~~~
        src/test/pkg/Statics.java:19: Warning: Class initialization has a call that must be from @WorkerThread [StaticInitializerThreadConstraint]
            work(); // WARNING
            ~~~~~~
        src/test/pkg/Statics.java:26: Warning: Class initialization has a call that must be from @WorkerThread [StaticInitializerThreadConstraint]
            int CONSTANT = work(); // WARNING
                           ~~~~~~
        1 error, 7 warnings
        """
          .trimIndent()
      )
  }

  fun `test static initializers of interface and implementation`() {
    lint()
      .files(
        java(
            """
            package test.pkg;

            import androidx.annotation.UiThread;

            class Test {
              interface Callback {
                int ID = compute(); // the interface has a static initializer
                @UiThread void run();
              }

              static int compute() { return 0; }

              void f() {
                Callback callback = new Callback() {
                  static int counter = compute(); // so does the implementation (static members in inner classes since Java 16)
                  public void run() { }
                };
              }
            }
            """
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expectClean()
  }

  fun testBaseAssumption_forEach() {
    lint()
      .files(
        kotlin(
            """
            package test.pkg
            import androidx.annotation.WorkerThread
            import androidx.annotation.UiThread

            @WorkerThread fun worker() { }

            @UiThread fun updateUi() { }

            @WorkerThread fun consumeEntry(e: Map.Entry<String, Int>) { }

            @UiThread fun ui(l : List<*>, m: Map<String, Int>) {
                l.forEach { worker() }
                l.onEachIndexed { _, _ -> worker() } // error
                l.onEachIndexed { _, _ -> updateUi() }.forEach { worker() } // error on chained call
                l.onEachIndexed { _, _ -> updateUi() }.forEach { updateUi() } // ok
                m.forEach { (k, v) -> worker() } // error
                m.forEach(::consumeEntry) // error
                m.forEach { (k, v) -> updateUi() } // ok
            }
            """
              .trimIndent()
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/test.kt:12: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
            l.forEach { worker() }
              ~~~~~~~~~~~~~~~~~~~~
        src/test/pkg/test.kt:13: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
            l.onEachIndexed { _, _ -> worker() } // error
              ~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~
        src/test/pkg/test.kt:14: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
            l.onEachIndexed { _, _ -> updateUi() }.forEach { worker() } // error on chained call
                                                   ~~~~~~~~~~~~~~~~~~~~
        src/test/pkg/test.kt:16: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
            m.forEach { (k, v) -> worker() } // error
              ~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~
        src/test/pkg/test.kt:17: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
            m.forEach(::consumeEntry) // error
              ~~~~~~~~~~~~~~~~~~~~~~~
        5 errors
        """
          .trimIndent()
      )
  }

  fun testBaseAssumption_commonScopingFunctions() {
    lint()
      .files(
        kotlin(
            """
            package test.pkg
            import androidx.annotation.WorkerThread
            import androidx.annotation.UiThread

            @WorkerThread fun worker() { }

            @WorkerThread fun Any.slow() { }

            @UiThread fun ui(l : List<*>) {
                Any().apply { worker() }
                42.also(Any::slow)
                with("foo") { slow() }
                "foo".let(Any::slow)
            }
            """
              .trimIndent()
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/test.kt:10: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
            Any().apply { worker() }
                  ~~~~~~~~~~~~~~~~~~
        src/test/pkg/test.kt:11: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
            42.also(Any::slow)
               ~~~~~~~~~~~~~~~
        src/test/pkg/test.kt:12: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
            with("foo") { slow() }
            ~~~~~~~~~~~~~~~~~~~~~~
        src/test/pkg/test.kt:13: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
            "foo".let(Any::slow)
                  ~~~~~~~~~~~~~~
        4 errors
        """
          .trimIndent()
      )
  }

  fun testBaseAssumption_moreCommonKotlinFunctions() {
    lint()
      .files(
        kotlin(
            """
            import androidx.annotation.WorkerThread
            import androidx.annotation.UiThread

            @WorkerThread fun work() { }
            @UiThread fun updateUi() { }

            class Container @UiThread constructor() {
                val field: String by lazy { work(); "foo" } // error TODO(b/508005741)
            }

            @UiThread fun main() {
                // Creating lazy thunks all ok
                val m: Int by lazy { work(); 42 }
                val n: Int by lazy { updateUi(); 42 }
                val p = lazy { work(); 42 }
                val q = lazy { updateUi(); 42 }

                m // error
                n // ok
                p.value // error
                q.value // ok

                repeat(10, ::work) // error
                repeat(10, ::updateUi) // ok

                run { work() } // error
                0.run { work() } // error
                run { updateUi() } // ok
                0.run { updateUi() } // ok
            }
            """
              .trimIndent()
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/Container.kt:18: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
            m // error
            ~
        src/Container.kt:20: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
            p.value // error
            ~~~~~~~
        src/Container.kt:23: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
            repeat(10, ::work) // error
            ~~~~~~~~~~~~~~~~~~
        src/Container.kt:26: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
            run { work() } // error
            ~~~~~~~~~~~~~~
        src/Container.kt:27: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
            0.run { work() } // error
              ~~~~~~~~~~~~~~
        5 errors
        """
          .trimIndent()
      )
  }

  fun testBaseAssumption_arrayMap() {
    lint()
      .files(
        kotlin(
            """
            package test.pkg
            import androidx.annotation.WorkerThread
            import androidx.annotation.UiThread

            @WorkerThread fun worker() { }

            @UiThread fun ui(arr: Array<Int>, l: List<Int>) {
                arr.map { worker() }
                l.map { worker() }
                arr.forEach { worker() }
                arr.map { { worker() } }.forEach { it() } // TODO(522930766)
            }
            """
              .trimIndent()
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/test.kt:8: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
            arr.map { worker() }
                ~~~~~~~~~~~~~~~~
        src/test/pkg/test.kt:9: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
            l.map { worker() }
              ~~~~~~~~~~~~~~~~
        src/test/pkg/test.kt:10: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
            arr.forEach { worker() }
                ~~~~~~~~~~~~~~~~~~~~
        3 errors
        """
          .trimIndent()
      )
  }

  fun testCustomDelegate() {
    lint()
      .files(
        kotlin(
            """
            import kotlin.reflect.KProperty
            import androidx.annotation.WorkerThread
            import androidx.annotation.UiThread

            class MyHeavyDelegate {
                @WorkerThread
                operator fun getValue(thisRef: Any?, property: KProperty<*>): Int = 42

                companion object {
                    @UiThread fun create() = MyHeavyDelegate()
                }
            }

            @UiThread fun main() {
                val n: Int by MyHeavyDelegate()
                n // error
            }

            @WorkerThread fun background() {
                val m: Int by MyHeavyDelegate.create() // error, because the creation requests `UiThread`
                m // ok
            }
            """
              .trimIndent()
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/MyHeavyDelegate.kt:16: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
            n // error
            ~
        src/MyHeavyDelegate.kt:20: Error: Call must be from @{Main,Ui}Thread, but context is allowing @WorkerThread [ThreadConstraint]
            val m: Int by MyHeavyDelegate.create() // error, because the creation requests `UiThread`
                                          ~~~~~~~~
        2 errors
        """
          .trimIndent()
      )
  }

  fun testInferredAny_376518592() {
    lint()
      .files(
        kotlin(
            """
            package test.pkg
            import androidx.annotation.AnyThread
            import androidx.annotation.UiThread

            @UiThread fun ui() { }

            fun ignoreIt(f: () -> Unit) { }

            @AnyThread fun g() = ignoreIt(::ui)
            """
              .trimIndent()
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expectClean()
  }

  fun testInferredPolymorphic_376518592() {
    lint()
      .files(
        kotlin(
            """
            package test.pkg
            import androidx.annotation.AnyThread
            import androidx.annotation.UiThread
            import androidx.annotation.WorkerThread

            @UiThread fun ui() { }
            @WorkerThread fun worker() { }
            @AnyThread fun any() { }

            fun runIt(f: () -> Unit) = f()
            @UiThread fun runItOnUi(f: () -> Unit) = runIt(f)

            fun runUiOnUi() = runItOnUi(::ui) // OK
            fun runAnyOnUi() = runItOnUi(::any) // OK
            fun runWorkerOnUi() = runItOnUi(::worker) // ERROR

            """
              .trimIndent()
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/test.kt:15: Error: Argument must run from @{Main,Ui}Thread, but is requiring @WorkerThread [ThreadConstraint]
        fun runWorkerOnUi() = runItOnUi(::worker) // ERROR
                                        ~~~~~~~~
        1 errors, 0 warnings
        """
          .trimIndent()
      )
  }

  fun testNoInferenceIfAnnotated_496344769() {
    lint()
      .files(
        kotlin(
            """
            package test.pkg
            import androidx.annotation.AnyThread
            import androidx.annotation.UiThread

            @AnyThread
            fun invokeUi(@UiThread ui: () -> Unit) =
                // wrong here, but not the point. We don't want callers to be concerned with this
                ui()

            @UiThread fun doUi() { }

            fun main() = invokeUi(::doUi)
            """
              .trimIndent()
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/test.kt:8: Error: Call must be from @{Main,Ui}Thread, but context is allowing @AnyThread [ThreadConstraint]
            ui()
            ~~~~
        1 error
        """
          .trimIndent()
      )
  }

  fun testUnsatisfiableStatementSequence() {
    lint()
      .files(
        kotlin(
            """
            package test.pkg
            import androidx.annotation.AnyThread
            import androidx.annotation.UiThread
            import androidx.annotation.WorkerThread

            @UiThread fun ui() { }
            @WorkerThread fun worker() { }
            @AnyThread fun any() { }

            fun sat() {
                ui()
                any()
            }

            fun unsat() {
                ui()
                worker() // ERROR
            }
            """
              .trimIndent()
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/test.kt:17: Error: Statement must run from @WorkerThread, incompatible with earlier code that must run from @{Main,Ui}Thread [ThreadConstraint]
            worker() // ERROR
            ~~~~~~~~
        1 error
        """
          .trimIndent()
      )
  }

  fun testUnsatisfiableInstantiation() {
    lint()
      .files(
        kotlin(
            """
            package test.pkg
            import androidx.annotation.AnyThread
            import androidx.annotation.UiThread
            import androidx.annotation.WorkerThread

            @UiThread fun ui() { }
            @WorkerThread fun worker() { }
            @AnyThread fun any() { }

            fun doBoth(fst: () -> Unit, snd: () -> Unit) { fst(); snd() }

            fun sat() = doBoth(::ui, ::any)

            fun unsat() = doBoth(::ui, ::worker) // ERROR
            """
              .trimIndent()
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      // We report it here, because it's the only kind of problems discovered
      .expect(
        """
        src/test/pkg/test.kt:14: Error: Call results in an unsatisfiable thread requirement [ThreadConstraint]
        fun unsat() = doBoth(::ui, ::worker) // ERROR
                      ~~~~~~~~~~~~~~~~~~~~~~
        1 error
        """
          .trimIndent()
      )
  }

  fun `test skipping warning to unsatisfiable call`() {
    lint()
      .files(
        kotlin(
            """
            package test.pkg
            import androidx.annotation.AnyThread
            import androidx.annotation.UiThread
            import androidx.annotation.WorkerThread

            @UiThread fun ui() { }
            @WorkerThread fun worker() { }
            @AnyThread fun any() { }

            fun doBoth(fst: () -> Unit, snd: () -> Unit) { fst(); snd() }

            fun sat() = doBoth(::ui, ::any)

            fun unsat() {
                ui()
                worker() // ERROR
            }

            fun main() = unsat() // Warning on this would be redundant
            """
              .trimIndent()
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/test.kt:16: Error: Statement must run from @WorkerThread, incompatible with earlier code that must run from @{Main,Ui}Thread [ThreadConstraint]
            worker() // ERROR
            ~~~~~~~~
        1 error
        """
          .trimIndent()
      )
  }

  fun testSimpleEta() {
    lint()
      .files(
        kotlin(
            """
            package test.pkg
            import androidx.annotation.AnyThread
            import androidx.annotation.UiThread
            import androidx.annotation.WorkerThread

            @UiThread fun ui() { }
            @WorkerThread fun worker() { }

            fun wrap(f: () -> Unit): () -> Unit = { f() }

            @WorkerThread fun wrapUi() = wrap(::ui) // OK
            @UiThread fun wrapWorker() = wrap(::worker) // OK

            @WorkerThread fun runWrappedUi0() = wrapUi()() // ERROR
            @WorkerThread fun runWrappedUi1() = wrapUi().invoke() // ERROR
            @WorkerThread fun runWrappedUi2() = wrap(::ui)() // ERROR
            @WorkerThread fun runWrappedUi3() = wrap(::ui).invoke() // ERROR
            @WorkerThread fun runWrappedWorker0() = wrap(::worker)()
            @WorkerThread fun runWrappedWorker1() = wrap(::worker).invoke()
            """
              .trimIndent()
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/test.kt:14: Error: Call must be from @{Main,Ui}Thread, but context is allowing @WorkerThread [ThreadConstraint]
        @WorkerThread fun runWrappedUi0() = wrapUi()() // ERROR
                                            ~~~~~~~~~~
        src/test/pkg/test.kt:15: Error: Call must be from @{Main,Ui}Thread, but context is allowing @WorkerThread [ThreadConstraint]
        @WorkerThread fun runWrappedUi1() = wrapUi().invoke() // ERROR
                                                     ~~~~~~~~
        src/test/pkg/test.kt:16: Error: Call must be from @{Main,Ui}Thread, but context is allowing @WorkerThread [ThreadConstraint]
        @WorkerThread fun runWrappedUi2() = wrap(::ui)() // ERROR
                                            ~~~~~~~~~~~~
        src/test/pkg/test.kt:17: Error: Call must be from @{Main,Ui}Thread, but context is allowing @WorkerThread [ThreadConstraint]
        @WorkerThread fun runWrappedUi3() = wrap(::ui).invoke() // ERROR
                                                       ~~~~~~~~
        4 errors
        """
          .trimIndent()
      )
  }

  fun testInheritedBasicPathSensitivity() {
    lint()
      .files(
        kotlin(
            """
            package test.pkg
            import androidx.annotation.AnyThread
            import androidx.annotation.UiThread
            import androidx.annotation.WorkerThread

            abstract class Cat { abstract fun meow() }
            interface Dog { fun woof() }

            fun Any.speak() = when (this) {
                is Cat -> this.meow()
                is Dog -> this.woof()
                else -> { }
            }

            object Doggo: Dog { @UiThread override fun woof() { } }
            object Catto: Cat { @WorkerThread override fun meow() { } }

            @UiThread fun doggoSpeak() = Doggo.speak() // OK
            @UiThread fun cattoSpeak() = Catto.speak() // ERROR
            """
              .trimIndent()
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/Cat.kt:19: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
        @UiThread fun cattoSpeak() = Catto.speak() // ERROR
                                           ~~~~~~~
        1 errors, 0 warnings
        """
          .trimIndent()
      )
  }

  fun testIncompatibleInheritance_361870417() {
    lint()
      .files(
        kotlin(
            """
            package test.pkg
            import androidx.annotation.AnyThread
            import androidx.annotation.UiThread
            import androidx.annotation.MainThread
            import androidx.annotation.WorkerThread

            interface Intf {
                @AnyThread fun f()
            }

            class Impl: Intf {
                @WorkerThread override fun f() { } // ERROR
            }

            @UiThread
            fun updateUi(impl: Impl) {
                impl.f()           // correctly fails
                (impl as Intf).f() // would-be problematic at run time, not caught here, trusting upcasting, assuming problem caught at overriding
            }
            """
              .trimIndent()
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/Intf.kt:12: Error: @WorkerThread restricts @AnyThread (from super method Intf.f(…)) [ThreadConstraint]
            @WorkerThread override fun f() { } // ERROR
            ~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~
        src/test/pkg/Intf.kt:17: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
            impl.f()           // correctly fails
                 ~~~
        2 errors
        """
          .trimIndent()
      )
  }

  fun testCompatibleMultipleInheritance_361870417() {
    lint()
      .files(
        kotlin(
            """
            package test.pkg
            import androidx.annotation.AnyThread
            import androidx.annotation.UiThread
            import androidx.annotation.MainThread
            import androidx.annotation.WorkerThread
            import androidx.annotation.BinderThread

            interface Intf1 {
                @WorkerThread fun f()
            }

            interface Intf2 {
                @UiThread fun f()
            }

            interface Intf3 {
                @UiThread fun f()
            }

            class GoodImpl: Intf1, Intf2 {
                @UiThread @WorkerThread override fun f() { }
            }

            class AlsoGoodImpl: Intf1, Intf2 {
                @AnyThread override fun() { }
            }

            class BadImpl: Inttf1, Intf2 {
                @WorkerThread override fun f() { }
            }

            @UiThread fun ui() { }
            class AlsoBadImpl: Intf1, Intf2 {
                override fun f() { ui() }
            }

            class RealBadImpl: Intf1, Intf2, Intf3 {
                @BinderThread override fun f() { }
            }
            """
              .trimIndent()
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/Intf1.kt:29: Error: @WorkerThread restricts @{Main,Ui}Thread (from super method Intf2.f(…)) [ThreadConstraint]
            @WorkerThread override fun f() { }
            ~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~
        src/test/pkg/Intf1.kt:34: Error: Call must be from @{Main,Ui}Thread, but super method Intf1.f(…) is allowing @WorkerThread [ThreadConstraint]
            override fun f() { ui() }
                               ~~~~
        src/test/pkg/Intf1.kt:38: Error: @BinderThread restricts @WorkerThread (from super method Intf1.f(…)), and @{Main,Ui}Thread (from super method Intf2.f(…), and super method Intf3.f(…)) [ThreadConstraint]
            @BinderThread override fun f() { }
            ~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~
        3 errors
        """
          .trimIndent()
      )
  }

  fun testRespectingParameterAnnotation_384511995() {
    lint()
      .files(
        kotlin(
            """
            package test.pkg
            import androidx.annotation.AnyThread
            import androidx.annotation.UiThread
            import androidx.annotation.MainThread
            import androidx.annotation.WorkerThread

            @UiThread fun runWorkerFromUi(@WorkerThread f: () -> Unit) = f() // ERROR

            @WorkerThread fun runWorkerFromWorker(@WorkerThread f: () -> Unit) = f() // OK

            @AnyThread fun runWorkerFromAny(@WorkerThread f: () -> Unit) = f() // ERROR

            @UiThread fun runAnyFromUi(@AnyThread f: () -> Unit) = f() // OK

            """
              .trimIndent()
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/test.kt:7: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
        @UiThread fun runWorkerFromUi(@WorkerThread f: () -> Unit) = f() // ERROR
                                                                     ~~~
        src/test/pkg/test.kt:11: Error: Call must be from @WorkerThread, but context is allowing @AnyThread [ThreadConstraint]
        @AnyThread fun runWorkerFromAny(@WorkerThread f: () -> Unit) = f() // ERROR
                                                                       ~~~
        2 errors, 0 warnings
        """
          .trimIndent()
      )
  }

  fun testInferredFromCallingAnnotatedParameter_384511995() {
    lint()
      .files(
        kotlin(
            """
            package test.pkg
            import androidx.annotation.AnyThread
            import androidx.annotation.UiThread
            import androidx.annotation.MainThread
            import androidx.annotation.WorkerThread

            fun runUiWork(@UiThread f: () -> Unit) = f()

            fun runEasyWork(@AnyThread f: Runnable) = f.run()

            @UiThread fun runUiFromUi() = runUiWork { } // OK

            @AnyThread fun runUiFromAny() = runUiWork { } // ERROR

            @WorkerThread fun runAnyFromWorker() = runEasyWork { } // OK

            @AnyThread fun runAnyFromAny() = runEasyWork { } // OK
            """
              .trimIndent()
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/test.kt:13: Error: Call must be from @{Main,Ui}Thread, but context is allowing @AnyThread [ThreadConstraint]
        @AnyThread fun runUiFromAny() = runUiWork { } // ERROR
                                        ~~~~~~~~~~~~~
        1 errors, 0 warnings
        """
          .trimIndent()
      )
  }

  fun testMultipleAnnotations_361843462() {
    lint()
      .files(
        kotlin(
            """
            package test.pkg
            import androidx.annotation.AnyThread
            import androidx.annotation.UiThread
            import androidx.annotation.MainThread
            import androidx.annotation.WorkerThread

            interface Intf {
                @AnyThread
                fun f() {}
            }

            @WorkerThread
            object Impl: Intf {
                override fun f() {} // ERROR not subsuming `Intf`'s annotation
            }

            @UiThread
            fun main(impl: Impl) = impl.f() // ERROR inconsistency with `Impl`'s annotation
            """
              .trimIndent()
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/Intf.kt:14: Error: @WorkerThread restricts @AnyThread (from super method Intf.f(…)) [ThreadConstraint]
            override fun f() {} // ERROR not subsuming `Intf`'s annotation
            ~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~
        src/test/pkg/Intf.kt:18: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
        fun main(impl: Impl) = impl.f() // ERROR inconsistency with `Impl`'s annotation
                                    ~~~
        2 errors
        """
          .trimIndent()
      )
  }

  fun testMultipleAnnotationsFixed_361843462() {
    lint()
      .files(
        kotlin(
            """
            package test.pkg
            import androidx.annotation.AnyThread
            import androidx.annotation.UiThread
            import androidx.annotation.MainThread
            import androidx.annotation.WorkerThread

            interface Intf {
                @AnyThread
                fun f() {}
            }

            @WorkerThread
            object Impl: Intf {
                @AnyThread override fun f() {} // OK
            }

            @UiThread
            fun main(impl: Impl) = impl.f() // OK
            """
              .trimIndent()
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expectClean()
  }

  fun testEarlyReturn() {
    lint()
      .files(
        kotlin(
            """
            package test.pkg
            import androidx.annotation.AnyThread
            import androidx.annotation.UiThread
            import androidx.annotation.MainThread
            import androidx.annotation.WorkerThread
            import androidx.annotation.BinderThread

            fun earlyReturnId(value: () -> Unit): () -> Unit {
                return value
                42
            }

            @UiThread fun ui() { }

            @WorkerThread fun worker() { earlyReturnId(::ui).invoke() }
            """
              .trimIndent()
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/test.kt:15: Error: Call must be from @{Main,Ui}Thread, but context is allowing @WorkerThread [ThreadConstraint]
        @WorkerThread fun worker() { earlyReturnId(::ui).invoke() }
                                                         ~~~~~~~~
        1 errors, 0 warnings
        """
          .trimIndent()
      )
  }

  fun testDoWhile() {
    lint()
      .files(
        kotlin(
            """
          import androidx.annotation.UiThread
          import androidx.annotation.WorkerThread

          @WorkerThread fun work() { }

          @UiThread fun updateUi() {
              do {
                  work()
              } while (true)
          }
          """
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test.kt:8: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
                work()
                ~~~~~~
        1 error
        """
      )
  }

  fun testLabeledLoop() {
    lint()
      .files(
        kotlin(
            """
          import androidx.annotation.UiThread
          import androidx.annotation.WorkerThread

          @WorkerThread fun work() { }

          @UiThread fun updateUi(xs: List<Int>) {
              loop@ for (x in xs) {
                  work()
              }
          }
          """
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test.kt:8: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
                work()
                ~~~~~~
        1 error
        """
      )
  }

  fun testAnonymousObjectLocalVariable() {
    lint()
      .files(
        java(
            """
          package test.pkg;

          import androidx.annotation.UiThread;
          import androidx.annotation.WorkerThread;

          class Test {
              abstract static class Base { abstract void run(); }

              @UiThread static void ui() { }

              @WorkerThread static void worker() {
                  var b = new Base() { @Override void run() { ui(); } };
                  b.run();
              }
          }
          """
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .javaLanguageLevel("17")
      .run()
      .expect(
        """
        src/test/pkg/Test.java:13: Error: Call must be from @{Main,Ui}Thread, but context is allowing @WorkerThread [ThreadConstraint]
                b.run();
                  ~~~~~
        1 error
        """
      )
  }

  fun testDelegatedLocalVariable() {
    lint()
      .files(
        kotlin(
            """
          import androidx.annotation.UiThread
          import androidx.annotation.WorkerThread

          interface Multi {
              fun a()
              fun b()
          }

          class Holder { var entry: Multi? = null }

          @WorkerThread fun work() { }

          @UiThread fun ui(holder: Holder) {
              val entry: Multi? by holder::entry
              work()
          }
          """
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/Multi.kt:15: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
            work()
            ~~~~~~
        1 error
        """
      )
  }

  fun testLabeledLambdaReturn() {
    lint()
      .files(
        kotlin(
            """
          import androidx.annotation.UiThread
          import androidx.annotation.WorkerThread

          fun runIt(f: () -> Unit) { f() }
          fun cond(): Boolean = true

          @WorkerThread fun work() { }

          @UiThread fun updateUi() {
              runIt update@{
                  if (cond()) return@update
                  work()
              }
          }
          """
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test.kt:10: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
            runIt update@{
            ^
        1 error
        """
      )
  }

  fun testLabeledLambdaReturnValue() {
    lint()
      .files(
        kotlin(
            """
          import androidx.annotation.UiThread
          import androidx.annotation.WorkerThread

          fun pick(value: () -> Unit): () -> Unit {
              val f = pick@{ return@pick value }
              return f()
          }

          @UiThread fun ui() { }

          @WorkerThread fun worker() { pick(::ui).invoke() }
          """
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test.kt:11: Error: Call must be from @{Main,Ui}Thread, but context is allowing @WorkerThread [ThreadConstraint]
        @WorkerThread fun worker() { pick(::ui).invoke() }
                                                ~~~~~~~~
        1 error
        """
      )
  }

  fun testWhenCondition() {
    lint()
      .files(
        kotlin(
            """
          import androidx.annotation.UiThread
          import androidx.annotation.WorkerThread

          @WorkerThread fun work() : Boolean = false

          @UiThread fun updateUi() {
              when {
                  work() -> println("Worked")
                  else -> prinltn("Not worked")
              }
          }
          """
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test.kt:8: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
                work() -> println("Worked")
                ~~~~~~
        1 error
        """
      )
  }

  fun testGenericId() {
    lint()
      .files(
        kotlin(
            """
            package test.pkg
            import androidx.annotation.AnyThread
            import androidx.annotation.UiThread
            import androidx.annotation.MainThread
            import androidx.annotation.WorkerThread
            import androidx.annotation.BinderThread

            fun<X> id(value: X) = value

            @UiThread fun ui() { }

            @WorkerThread fun worker() {
               id(::ui).invoke()
               id(::ui)()
            }
            """
              .trimIndent()
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/test.kt:13: Error: Call must be from @{Main,Ui}Thread, but context is allowing @WorkerThread [ThreadConstraint]
           id(::ui).invoke()
                    ~~~~~~~~
        src/test/pkg/test.kt:14: Error: Call must be from @{Main,Ui}Thread, but context is allowing @WorkerThread [ThreadConstraint]
           id(::ui)()
           ~~~~~~~~~~
        2 errors
        """
          .trimIndent()
      )
  }

  // TODO it doesn't know what `x(x)` is
  fun ignore_testOmega() {
    lint()
      .files(
        kotlin(
            """
            package test.pkg
            import androidx.annotation.AnyThread
            import androidx.annotation.UiThread
            import androidx.annotation.MainThread
            import androidx.annotation.WorkerThread
            import androidx.annotation.BinderThread

            object SelfApp: (SelfApp) -> SelfApp {
                override fun invoke(x: SelfApp) = x(x)
            }
            """
              .trimIndent()
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expectClean()
  }

  // TODO (b/390023468)
  fun ignore_testOmega_open() {
    lint()
      .files(
        kotlin(
            """
            package test.pkg
            import androidx.annotation.AnyThread
            import androidx.annotation.UiThread
            import androidx.annotation.MainThread
            import androidx.annotation.WorkerThread
            import androidx.annotation.BinderThread

            interface SelfApp: (SelfApp) -> SelfApp

            object UiOmega: SelfApp {
                @UiThread override fun invoke(x: SelfApp) = x(x)
            }

            object WorkerOmega: SelfApp {
                @WorkerThread override fun invoke(x: SelfApp) = x(x)
            }
            """
              .trimIndent()
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expectWarningCount(2)
  }

  fun testRecursion_Precise() {
    lint()
      .files(
        kotlin(
            """
            package test.pkg
            import androidx.annotation.AnyThread
            import androidx.annotation.UiThread
            import androidx.annotation.MainThread
            import androidx.annotation.WorkerThread
            import androidx.annotation.BinderThread

            interface Tick { fun tick(): Tock }
            interface Tock { fun tock(): Tick }

            fun onTick(b: Boolean, i: Tick): Tick = if (b) i else onTock(b, i.tick()).tock()
            fun onTock(b: Boolean, o: Tock): Tock = if (b) o else onTick(b, o.tock()).tick()

            object TickImpl1: Tick { @UiThread @WorkerThread override fun tick() = TockImpl1 }
            object TockImpl1: Tock { @UiThread @BinderThread override fun tock() = TickImpl2 }
            object TickImpl2: Tick {                         override fun tick() = TockImpl2 }
            object TockImpl2: Tock {                         override fun tock() = TickImpl1 }

            @UiThread
            fun main(b: Boolean) = onTick(b, TickImpl1)
            """
              .trimIndent()
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expectClean()
  }

  fun testRecursion_Sound_1() {
    lint()
      .files(
        kotlin(
            """
            package test.pkg
            import androidx.annotation.AnyThread
            import androidx.annotation.UiThread
            import androidx.annotation.MainThread
            import androidx.annotation.WorkerThread
            import androidx.annotation.BinderThread

            interface Tick { fun tick(): Tock }
            interface Tock { fun tock(): Tick }

            fun onTick(b: Boolean, i: Tick): Tick = if (b) i else onTock(b, i.tick()).tock()
            fun onTock(b: Boolean, o: Tock): Tock = if (b) o else onTick(b, o.tock()).tick()

            object TickImpl1: Tick { @UiThread @WorkerThread override fun tick() = TockImpl1 }
            object TockImpl1: Tock { @UiThread @BinderThread override fun tock() = TickImpl2 }
            object TickImpl2: Tick {                         override fun tick() = TockImpl2 }
            object TockImpl2: Tock {                         override fun tock() = TickImpl1 }

            @WorkerThread
            fun main(b: Boolean) = onTick(b, TickImpl1)
            """
              .trimIndent()
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/Tick.kt:20: Error: Call must be from @{Main,Ui}Thread, but context is allowing @WorkerThread [ThreadConstraint]
        fun main(b: Boolean) = onTick(b, TickImpl1)
                               ~~~~~~~~~~~~~~~~~~~~
        1 errors, 0 warnings
        """
          .trimIndent()
      )
  }

  fun testRecursion_Sound_2() {
    lint()
      .files(
        kotlin(
            """
            package test.pkg
            import androidx.annotation.AnyThread
            import androidx.annotation.UiThread
            import androidx.annotation.MainThread
            import androidx.annotation.WorkerThread
            import androidx.annotation.BinderThread

            interface Tick { fun tick(): Tock }
            interface Tock { fun tock(): Tick }

            fun onTick(b: Boolean, i: Tick): Tick = if (b) i else onTock(b, i.tick()).tock()
            fun onTock(b: Boolean, o: Tock): Tock = if (b) o else onTick(b, o.tock()).tick()

            object TickImpl1: Tick { @UiThread @WorkerThread override fun tick() = TockImpl1 }
            object TockImpl1: Tock { @UiThread @BinderThread override fun tock() = TickImpl2 }
            object TickImpl2: Tick {                         override fun tick() = TockImpl2 }
            object TockImpl2: Tock {                         override fun tock() = TickImpl1 }

            @BinderThread
            fun main(b: Boolean) = onTick(b, TickImpl1)
            """
              .trimIndent()
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/Tick.kt:20: Error: Call must be from @{Main,Ui}Thread, but context is allowing @BinderThread [ThreadConstraint]
        fun main(b: Boolean) = onTick(b, TickImpl1)
                               ~~~~~~~~~~~~~~~~~~~~
        1 errors, 0 warnings
        """
          .trimIndent()
      )
  }

  fun testRecursion_accum() {
    lint()
      .files(
        java(
            """
            package test.pkg;

            public class Test {
                interface Thing {
                    Thing nextThing();
                }

                private boolean helper(Thing thing) {
                    if (new Random().nextBoolean()) {
                        return helper(thing.nextThing());
                    } else {
                        return false;
                    }
                }
            }
            """
              .trimIndent()
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expectClean()
  }

  fun testRecursion_accum_virtual() {
    lint()
      .files(
        java(
            """
            package test.pkg;

            public class Test {
                interface Thing {
                    Thing nextThing();
                }

                boolean helper(Thing thing) {
                    if (new Random().nextBoolean()) {
                        return helper(thing.nextThing());
                    } else {
                        return false;
                    }
                }
            }
            """
              .trimIndent()
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expectClean()
  }

  fun testPolymorphicRecursion() {
    lint()
      .files(
        kotlin(
            """
            package test.pkg
            import androidx.annotation.AnyThread
            import androidx.annotation.UiThread

            sealed interface LList<out T> {
              object Empty: LList<Nothing>
              class Cons<out T>(val first: T, val rest: LList<T>): LList<T>
            }

            fun<S, T> LList<S>.map(f: (S) -> T): LList<T> =
              when (this) {
                is LList.Empty -> LList.Empty
                is LList.Cons -> LList.Cons(f(first), rest.map(f))
              }

            sealed interface Nested<out T> {
              object Empty: Nested<Nothing>
              class Cons<out T>(val first: T, val rest: Nested<LList<T>>): Nested<T>
            }

            fun<S, T> Nested<S>.map(f: (S) -> T): Nested<T> =
              when (this) {
                is Nested.Empty -> Nested.Empty
                is Nested.Cons -> Nested.Cons(f(first), rest.map { it.map(f) })
              }

            @UiThread fun ui(n: Int): String = n.toString()

            @AnyThread fun f(c: LList<Int>) = c.map(::ui)
            """
              .trimIndent()
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/LList.kt:29: Error: Call must be from @{Main,Ui}Thread, but context is allowing @AnyThread [ThreadConstraint]
        @AnyThread fun f(c: LList<Int>) = c.map(::ui)
                                            ~~~~~~~~~
        1 error
        """
          .trimIndent()
      )
  }

  fun testOpenRecursiveCallback() {
    lint()
      .files(
        kotlin(
            """
            // Example from minimizing
            // androidx.compose.foundation.lazy.layout.CacheWindowLogic.scheduleNextItemIfNeeded

            interface Scope {
              fun schedule(work: (Int) -> Unit)
            }

            fun Scope.g(n: Int) {
              f()
            }

            fun Scope.f() {
              schedule { n -> g(n) }
            }

            // Self-contained example of same recursive pattern, reusing standard interface
            fun f(handle: (() -> Unit) -> Unit) {
              handle { f(handle) }
            }
            """
              .trimIndent()
          )
          .indented()
      )
      .run()
      .expectClean()
  }

  // Reduced test from com.google.intelligence.trieste.query.parser.Parserkt
  fun testHoRecursion() {
    lint()
      .files(
        kotlin(
            """
            sealed class Result<out T> {
              class Ok<out T>(val value: T) : Result<T>()
              object Err : Result<Nothing>()
            }

            fun<S, T> Result<S>.bind(f: (S) -> Result<T>): Result<T> =
              when (this) {
                is Result.Ok -> f(value)
                is Result.Err -> this
              }

            interface Parser<T> {
              fun parse(): Result<T>
            }

            class ManyOf<T>(val base: Parser<T>): Parser<Nothing> {
              override fun parse(): Result<Nothing> = base.parse().bind { parse() }
            }
            """
              .trimIndent()
          )
          .indented()
      )
      .run()
      .expectClean()
  }

  // Reduced test from com.google.intelligence.trieste.query.parser.Parserkt
  fun testHoRecursion_localFn() {
    lint()
      .files(
        kotlin(
            """
            sealed class Result<out T> {
              class Ok<out T>(val value: T) : Result<T>()
              object Err : Result<Nothing>()
            }

            fun<S, T> Result<S>.bind(f: (S) -> Result<T>): Result<T> =
              when (this) {
                is Result.Ok -> f(value)
                is Result.Err -> this
              }

            interface Parser<T> {
              fun parse(): Result<T>
            }

            class ManyOf<T>(val base: Parser<T>): Parser<Nothing> {
              override fun parse(): Result<Nothing> {
                fun loop(): Result<Nothing> = base.parse().bind { loop() }
                return loop()
              }
            }
            """
              .trimIndent()
          )
          .indented()
      )
      .run()
      .expectClean()
  }

  // Reduced test from com.google.common.reflect.TypeToken.TypeCollector
  fun testRecursiveBranching() {
    lint()
      .files(
        java(
            """
            public abstract class Test<T> {
              private void f(T type) {
                prop(type).toString();
                T t1 = next(type);
                f(t1);
                T t2 = next(type);
                f(t2);
              }

              abstract Object prop(T type);

              abstract T next(T type);
            }
            """
              .trimIndent()
          )
          .indented()
      )
      .run()
      .expectClean()
  }

  fun `test wrapper using argument is not blamed for argument call`() {
    // `wrap` invokes a method on, and passes, the result of `query(c)`. Neither should re-emit `query(c)`'s effect.
    lint()
      .files(
        kotlin(
            """
            package test.pkg
            import androidx.annotation.UiThread
            import androidx.annotation.WorkerThread

            interface Box { fun pure() }
            interface Sink { fun accept(b: Box) }
            interface Client { @WorkerThread fun make(): Box }
            fun query(c: Client): Box = c.make()
            fun wrap(s: Sink, b: Box) { b.pure(); s.accept(b) }
            @UiThread fun test(s: Sink, c: Client) = wrap(s, query(c))
            """
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/Box.kt:10: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
        @UiThread fun test(s: Sink, c: Client) = wrap(s, query(c))
                                                         ~~~~~~~~
        1 error
        """
          .trimIndent()
      )
  }

  fun `test argument call does not fail annotated wrapper's constraint`() {
    // `wrap` may run from any thread, where `b.pure()` is fine. What `make` requires is of `query(c)` alone, which `test` may call.
    lint()
      .files(
        kotlin(
            """
            package test.pkg
            import androidx.annotation.AnyThread
            import androidx.annotation.UiThread

            interface Box { fun pure() }
            interface Client { @UiThread fun make(): Box }
            fun query(c: Client): Box = c.make()
            @AnyThread fun wrap(b: Box) = b.pure()
            @UiThread fun test(c: Client) = wrap(query(c))
            """
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expectClean()
  }

  fun `test nested calls to the same method keep their arguments apart`() {
    lint()
      .files(
        kotlin(
            """
            package test.pkg
            import androidx.annotation.AnyThread
            import androidx.annotation.UiThread

            interface Sink { fun accept(r: Runnable) }
            object UiSink : Sink { @UiThread override fun accept(r: Runnable) { r.run() } }
            object AnySink : Sink { @AnyThread override fun accept(r: Runnable) { r.run() } }
            object UiJob : Runnable { @UiThread override fun run() {} }
            object OkJob : Runnable { @AnyThread override fun run() {} }
            fun feed(s: Sink, r: Runnable): Runnable { s.accept(r); return OkJob }
            // `job` only goes to the inner call's `UiSink`, never to the outer call's `AnySink`.
            fun test(job: Runnable) { feed(AnySink, feed(UiSink, job)) }
            fun caller() { test(UiJob) }
            """
              .trimIndent()
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expectClean()
  }

  fun `test super call's effect on a parameter of the same name`() {
    // `Sub.visit` and `Base.visit` both call their parameter `n`.
    lint()
      .files(
        kotlin(
            """
            package test.pkg
            import androidx.annotation.UiThread
            import androidx.annotation.WorkerThread

            interface Node { fun touch() }
            class Bad : Node { @WorkerThread override fun touch() {} }
            open class Base { open fun visit(n: Node) { n.touch() } }
            class Sub : Base() { override fun visit(n: Node) { super.visit(n) } }
            @UiThread fun test() = Sub().visit(Bad())
            """
              .trimIndent()
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/Node.kt:9: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
        @UiThread fun test() = Sub().visit(Bad())
                                     ~~~~~~~~~~~~
        1 error
        """
          .trimIndent()
      )
  }

  fun `test argument is blamed for what a lambda's checked call does with it`() {
    // Only the constraint of `checked` mentions `n` in the lambda.
    lint()
      .files(
        kotlin(
            """
            package test.pkg
            import androidx.annotation.UiThread
            import androidx.annotation.WorkerThread

            interface Node { fun touch() }
            class Bg : Node { @WorkerThread override fun touch() {} }
            @UiThread fun checked(n: Node) { n.touch() }
            fun interface Action { fun run() }
            fun runIt(a: Action) { a.run() }
            fun f(n: Node) = runIt(Action { checked(n) })
            fun test(bg: Bg) = f(bg)
            """
              .trimIndent()
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/Node.kt:11: Error: Argument must allow calling touch() from @{Main,Ui}Thread, but that call is requiring @WorkerThread [ThreadConstraint]
        fun test(bg: Bg) = f(bg)
                             ~~
        1 error
        """
          .trimIndent()
      )
  }

  // Test reduced from org.locationtech.jts.geom.Geometry.java
  fun testSymbolExplosion() {
    lint()
      .files(
        java(
            """
            public abstract class Geometry {
              public boolean intersects(Geometry g) {
                if (!getEnvelopeInternal().intersects(g.getEnvelopeInternal()))
                  return false;

                if (isRectangle()) return true;
                if (g.isRectangle()) return true;

                if (isGeometryCollection() || g.isGeometryCollection()) {
                  for (int i = 0; i < getNumEntries(); i++) {
                    for (int j = 0; j < g.getNumEntries(); j++) {
                      if (getGeometryN(i).intersects(g.getGeometryN(j))) {
                        return true;
                      }
                    }
                  }
                  return false;
                }
                return relate(g).isIntersects();
              }

              abstract public Envelope getEnvelopeInternal();

              abstract public boolean isRectangle();

              abstract public boolean isGeometryCollection();

              abstract public int getNumEntries();

              abstract public Geometry getGeometryN(int i);

              abstract IntersectionMatrix relate(Geometry g);

              interface Envelope {
                boolean intersects(Envelope e);
              }

              interface IntersectionMatrix {
                boolean isIntersects();
              }
            }
            """
              .trimIndent()
          )
          .indented()
      )
      .run()
      .expectClean()
  }

  // Test reduced from .../dfu/FirmwareUpdateStateMachine
  fun testNested() {
    lint()
      .files(
        java(
            """
            final class Test {

              private Container rec(Tag root) {
                return root.container().map(rec(root));
              }

              interface Tag {
                Container container();
              }

              static final class Container {
                public Container map(Object f) {
                  return this;
                }
              }
            }
            """
              .trimIndent()
          )
          .indented()
      )
      .run()
      .expectClean()
  }

  // Test reduced from third_party/.../kotlin-result/../result/Zip.kt
  fun testNestedLambda() {
    val start = System.currentTimeMillis()
    lint()
      .files(
        kotlin(
            """
            sealed class Res<out V>
            class Ok<out V>(val value: V) : Res<V>()
            object Err : Res<Nothing>()

            fun <T1, T2, T3, T4, T5, V> zip(
              result1: () -> Res<T1>,
              result2: () -> Res<T2>,
              result3: () -> Res<T3>,
              result4: () -> Res<T4>,
              result5: () -> Res<T5>,
              transform: (T1, T2, T3, T4, T5) -> V
            ): Res<V> =
              result1().bind { v1 ->
                result2().bind { v2 ->
                  result3().bind { v3 ->
                    result4().bind { v4 ->
                      result5().map { v5 ->
                        transform(v1, v2, v3, v4, v5)
                      }
                    }
                  }
                }
              }

            private infix fun <V, U> Res<V>.map(transform: (V) -> U): Res<U> =
              when (this) {
                is Ok -> Ok(transform(value))
                is Err -> this
              }

            private infix fun <V, U> Res<V>.bind(transform: (V) -> Res<U>): Res<U> =
              when (this) {
                is Ok -> transform(value)
                is Err -> this
              }

            """
              .trimIndent()
          )
          .indented()
      )
      .run()
      .expectClean()
    val end = System.currentTimeMillis()
    // Before the fix, this test took ~115s on an M3 Pro. After the fix, it takes <2s (including
    // project initialization time). We give it 10x leeway.
    Truth.assertThat(end - start).isLessThan(20_000)
  }

  // Test reduced from ...trix.ritz.shared.model.channels.ReadableChannel
  fun testNestedLambda2() {
    lint()
      .testModes(TestMode.DEFAULT)
      .files(
        java(
            """
            public interface ReadableChannel<V> {

              void forEach(Consume1<V> callback);

              default <X> void join1(ReadableChannel<X> other, Consume2<V, X> callback) {
                forEach(a -> other.forEach(b -> callback.apply(a, b)));
              }

              default <X> void join2(ReadableChannel<X> other, Consume2<V, X> callback) {
                join1(other, (a, b) -> other.forEach(c -> callback.apply(a, b)));
              }

              interface Consume1<V2> {
                void accept(V2 value);
              }

              interface Consume2<A, B> {
                void apply(A a, B b);
              }
            }
            """
              .trimIndent()
          )
          .indented()
      )
      .run()
      .expectClean()
    // This program never converged before the fix.
  }

  // Test reduced from .../dfu/FirmwareUpdateStateMachine
  fun testNestedLambda3() {
    lint()
      .files(
        java(
            """
            import java.util.function.Function;

            public class Test {
              private void trigger(Event event) {
                execute(event.tag());
              }

              private void execute(Tag tag) {
                tag.sig()
                  .flatMap(ignore -> recursiveExecuteFirmware(tag))
                  .tapError(() -> trigger(new Event.Impl()));
              }

              private Sig<Void> recursiveExecuteFirmware(Tag tag) {
                return tag.sig()
                  .flatMap(ignore -> Sig.from())
                  .flatMap(ignore -> recursiveExecuteFirmware(tag));
              }

              interface Event {
                Tag tag();

                class Impl implements Event {
                  @Override public Tag tag() {
                    throw new IllegalStateException();
                  }
                }
              }

              interface Tag {
                Sig<Integer> sig();
              }

              static class Sig<T> {
                <U> Sig<U> flatMap(Function<T, Sig<U>> f) {
                  return new FMapped<>();
                }

                void tapError(Runnable consumer) { }

                static Sig<Boolean> from() {
                  throw new IllegalStateException();
                }

                static class FMapped<U, T> extends Sig<U> {
                  FMapped() { }
                }
              }
            }
            """
              .trimIndent()
          )
          .indented()
      )
      .run()
      .expectClean()
    // This program never converged before the fix
  }

  fun `test recursive lazy passed to virtual call terminates`() {
    lint()
      .files(
        kotlin(
            """
            interface Sink { fun post(r: Lazy<Unit>) }
            fun outer(y: Sink) {
              fun f(x: Sink) { x.post(lazy { f(y) }) }
              f(y)
            }
            """
          )
          .indented()
      )
      .run()
      .expectClean()
  }

  fun `test recursive lambda bound to local variable keeps its effect`() {
    lint()
      .files(
        kotlin(
            """
            import androidx.annotation.UiThread
            import androidx.annotation.WorkerThread

            @WorkerThread fun work() { }
            interface Sink { fun post(r: () -> Unit) }
            class Now : Sink { override fun post(r: () -> Unit) = r() }
            fun f(a: Sink, b: Sink) {
              val r = { work(); g(b) }
              a.post(r)
            }
            fun g(c: Sink) { f(c, c) }
            @UiThread fun main() { g(Now()) }
            """
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/Sink.kt:12: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
        @UiThread fun main() { g(Now()) }
                               ~~~~~~~~
        1 error
        """
          .trimIndent()
      )
  }

  fun `test lambda bound to local variable keeps what it captured`() {
    lint()
      .files(
        kotlin(
            """
            import androidx.annotation.UiThread
            import androidx.annotation.WorkerThread

            @WorkerThread fun work() { }
            @UiThread fun updateUi() { }
            fun wrap(f: () -> Unit): () -> Unit = { f() }
            class Box<T>(val x: T) : Iterable<T> { override fun iterator(): Iterator<T> = TODO() }

            @UiThread fun main() {
              val r = wrap { work() }
              val s = wrap { updateUi() }
              r() // error
              s() // ok
              for (f in Box(wrap { work() })) f() // error
            }
            """
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/Box.kt:12: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
          r() // error
          ~~~
        src/Box.kt:14: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
          for (f in Box(wrap { work() })) f() // error
                                          ~~~
        2 errors
        """
          .trimIndent()
      )
  }

  fun `test local variable bound to either of several lambdas keeps their effects`() {
    lint()
      .files(
        kotlin(
            """
            import androidx.annotation.UiThread
            import androidx.annotation.WorkerThread

            @WorkerThread fun work() = 42
            fun <T> id(x: T): T = x

            @UiThread fun main(c: Boolean) {
              val a = { work() }
              val b = { 42 }
              val r = if (c) a else b
              val s = id(if (c) a else b)
              val p = if (c) lazy { work() } else lazy { 42 }
              val d by id(if (c) lazy { work() } else lazy { 42 })
              val m: Any = if (c) a else "not a lambda"
              r() // error
              s() // error
              p.value // error
              d // error
              m.toString() // ok
            }
            """
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test.kt:15: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
          r() // error
          ~~~
        src/test.kt:16: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
          s() // error
          ~~~
        src/test.kt:17: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
          p.value // error
          ~~~~~~~
        src/test.kt:18: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
          d // error
          ~
        4 errors
        """
          .trimIndent()
      )
  }

  fun `test local variable bound to recursive call swapping its arguments terminates`() {
    lint()
      .files(
        kotlin(
            """
            fun <A, B> f(a: A, b: B, n: Int): A {
              val x = { }
              val r = f(if (n > 0) b else x, a, n - 1)
              return a
            }
            """
          )
          .indented()
      )
      .run()
      .expectClean()
  }

  fun testInterpreter_bigStep() {
    lint()
      .files(
        kotlin(
            """
            import androidx.annotation.AnyThread
            import androidx.annotation.UiThread
            import androidx.annotation.WorkerThread

            /******************************
             *  Syntax
             ******************************/
            sealed interface Prim: Exp, Val, HostVal {
              object Add1: Prim
              object IsInt: Prim
              object IsProc: Prim
            }
            sealed interface Exp
            class App(val fn: Exp, val arg: Exp): Exp
            class Lam(val param: String, val body: Exp): Exp
            class If0(val cnd: Exp, val thn: Exp, val els: Exp): Exp
            class Num(val unboxed: Int): Exp, Val, HostVal
            class Var(val name: String): Exp

            /******************************
             * Runtime
             ******************************/
            sealed interface Env<out T> {
              object Mt: Env<Nothing>
              class Cons<out T>(val key: String, val value: T, val rest: Env<T>): Env<T>
            }
            sealed interface Val
            class Clo(val param: String, val body: Exp, val env: Env<Val>): Val
            private operator fun<T> Env<T>.get(x: String): T = when (this) {
              is Env.Cons -> if (key == x) value else rest[x]
              is Env.Mt -> throw LookupException()
            }
            private fun<T> T.isZero(): Boolean = this is Num && unboxed == 0

            /******************************
             * Direct big-step interpreter
             ******************************/
            fun Exp.eval(): Val = ev(Env.Mt)

            @WorkerThread
            private fun Exp.ev(env: Env<Val>): Val = when (this) {
              is Lam -> Clo(param, body, env)
              is Var -> env[name]
              is App -> fn.ev(env).ap(arg.ev(env))
              is If0 -> (if (cnd.ev(env).isZero()) thn else els).ev(env)
              is Num -> this
              is Prim -> this
            }

            @AnyThread
            private fun Val.ap(x: Val): Val = when (this) {
              is Clo -> body.ev(Env.Cons(param, x, env))
              is Prim -> primAp(x)
              is Num -> throw MisApplication()
            }
            private fun Prim.primAp(x: Val): Val = when (this) {
              Prim.Add1 -> if (x is Num) Num(x.unboxed + 1) else throw MisAdd1()
              Prim.IsInt -> Num(if (x is Num) 0 else 1)
              Prim.IsProc -> Num(if (x is Clo || x is Prim) 0 else 1)
            }
            """
              .trimIndent()
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/Prim.kt:52: Error: Call must be from @WorkerThread, but context is allowing @AnyThread [ThreadConstraint]
          is Clo -> body.ev(Env.Cons(param, x, env))
                         ~~~~~~~~~~~~~~~~~~~~~~~~~~~
        1 error
        """
          .trimIndent()
      )
  }

  fun testInterpreter_cekMachine() {
    lint()
      .files(
        kotlin(
            """

            /******************************
             *  Syntax
             ******************************/
            sealed interface Prim: Exp, Val, HostVal {
              object Add1: Prim
              object IsInt: Prim
              object IsProc: Prim
            }
            sealed interface Exp
            class App(val fn: Exp, val arg: Exp): Exp
            class Lam(val param: String, val body: Exp): Exp
            class If0(val cnd: Exp, val thn: Exp, val els: Exp): Exp
            class Num(val unboxed: Int): Exp, Val, HostVal
            class Var(val name: String): Exp

            /******************************
             * Runtime
             ******************************/
            sealed interface Env<out T> {
              object Mt: Env<Nothing>
              class Cons<out T>(val key: String, val value: T, val rest: Env<T>): Env<T>
            }
            sealed interface Val
            class Clo(val param: String, val body: Exp, val env: Env<Val>): Val
            private operator fun<T> Env<T>.get(x: String): T = when (this) {
              is Env.Cons -> if (key == x) value else rest[x]
              is Env.Mt -> throw LookupException()
            }
            private fun<T> T.isZero(): Boolean = this is Num && unboxed == 0
            private fun Prim.primAp(x: Val): Val = when (this) {
              Prim.Add1 -> if (x is Num) Num(x.unboxed + 1) else throw MisAdd1()
              Prim.IsInt -> Num(if (x is Num) 0 else 1)
              Prim.IsProc -> Num(if (x is Clo || x is Prim) 0 else 1)
            }

            /******************************
             * CEK machine
             ******************************/
            sealed interface State
            sealed class Ongoing(val kont: K): State {
              class Ev(val control: Exp, val env: Env<Val>, kont: K): Ongoing(kont)
              class Co(val ans: Val, kont: K): Ongoing(kont)
            }
            class Ans(val ans: Val): State
            sealed interface K {
              object Mt: K
              class Fn(val arg: Exp, val env: Env<Val>, val rest: K): K
              class Ar(val fn: Val, val rest: K): K
              class If(val thn: Exp, val els: Exp, val env: Env<Val>, val rest: K): K
            }
            private fun Ongoing.step(): State = when (this) {
              is Ongoing.Ev -> when (control) {
                is Lam -> Ongoing.Co(Clo(control.param, control.body, env), kont)
                is Var -> Ongoing.Co(env[control.name], kont)
                is App -> Ongoing.Ev(control.fn, env, K.Fn(control.arg, env, kont))
                is If0 -> Ongoing.Ev(control.cnd, env, K.If(control.thn, control.els, env, kont))
                is Num -> Ongoing.Co(control, kont)
                is Prim -> Ongoing.Co(control, kont)
              }
              is Ongoing.Co -> when (kont) {
                is K.Mt -> Ans(ans)
                is K.Fn -> Ongoing.Ev(kont.arg, kont.env, K.Ar(ans, kont.rest))
                is K.Ar -> when (kont.fn) {
                  is Clo -> Ongoing.Ev(kont.fn.body, Env.Cons(kont.fn.param, ans, kont.fn.env), kont.rest)
                  is Prim -> Ongoing.Co(kont.fn.primAp(ans), kont.rest)
                  is Num -> throw MisApplication()
                }
                is K.If -> Ongoing.Ev(if (ans.isZero()) kont.thn else kont.els, kont.env, kont.rest)
              }
            }
            fun evalStep(e: Exp): Val {
              tailrec fun run(s: Ongoing): Val = when (val s1 = s.step()) {
                is Ans -> s1.ans
                is Ongoing -> run(s1)
              }
              return run(Ongoing.Ev(e, Env.Mt, K.Mt))
            }
            """
              .trimIndent()
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expectClean()
  }

  fun testInterpreter_compilation() {
    lint()
      .files(
        kotlin(
            """
            import androidx.annotation.AnyThread
            import androidx.annotation.UiThread
            import androidx.annotation.WorkerThread

            /******************************
             *  Syntax
             ******************************/
            sealed interface Prim: Exp, Val, HostVal {
              object Add1: Prim
              object IsInt: Prim
              object IsProc: Prim
            }
            sealed interface Exp
            class App(val fn: Exp, val arg: Exp): Exp
            class Lam(val param: String, val body: Exp): Exp
            class If0(val cnd: Exp, val thn: Exp, val els: Exp): Exp
            class Num(val unboxed: Int): Exp, Val, HostVal
            class Var(val name: String): Exp

            /******************************
             * Runtime
             ******************************/
            sealed interface Env<out T> {
              object Mt: Env<Nothing>
              class Cons<out T>(val key: String, val value: T, val rest: Env<T>): Env<T>
            }
            sealed interface Val
            class Clo(val param: String, val body: Exp, val env: Env<Val>): Val
            private operator fun<T> Env<T>.get(x: String): T = when (this) {
              is Env.Cons -> if (key == x) value else rest[x]
              is Env.Mt -> throw LookupException()
            }
            private fun<T> T.isZero(): Boolean = this is Num && unboxed == 0
            private fun Prim.primAp(x: Val): Val = when (this) {
              Prim.Add1 -> if (x is Num) Num(x.unboxed + 1) else throw MisAdd1()
              Prim.IsInt -> Num(if (x is Num) 0 else 1)
              Prim.IsProc -> Num(if (x is Clo || x is Prim) 0 else 1)
            }

            /******************************
             * Compile then run
             ******************************/
            @WorkerThread
            fun Exp.evalComp(): HostVal = comp()(Env.Mt)

            sealed interface HostVal
            private fun interface Proc: HostVal, (HostVal) -> HostVal

            @AnyThread
            private fun Exp.comp(): (Env<HostVal>) -> HostVal = when (this) {
              is Lam -> {
                val c = body.comp()
                val x = param
                fun(env) = Proc { v -> c(Env.Cons(x, v, env)) }
              }
              is Var -> {
                val name = name
                fun(env) = env[name]
              }
              is App -> {
                val fn = fn.comp()
                val arg = arg.comp()
                fun(env): HostVal {
                  val f = fn(env)
                  val v = arg(env)
                  return when (f) {
                    is Proc -> f(v)
                    is Prim -> when (f) {
                      Prim.Add1 -> if (v is Num) Num(v.unboxed + 1) else throw MisAdd1()
                      Prim.IsInt -> Num(if (v is Num) 0 else 1)
                      Prim.IsProc -> Num(if (v is Proc) 0 else 1)
                    }
                    is Num -> throw MisApplication()
                  }
                }
              }
              is If0 -> {
                val cnd = cnd.comp()
                val thn = thn.comp()
                val els = els.comp()
                fun(env) = (if (cnd(env).isZero()) thn else els)(env)
              }
              is Num -> fun(_) = this
              is Prim -> fun(_) = this
            }
            class LookupException: Exception()
            class MisApplication: Exception()
            class MisAdd1: Exception()
            """
              .trimIndent()
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expectClean()
  }

  // TODO(b/390023468)
  fun `test submethod inconsistent with assumption on unannotated supermethod eventually noticed`() {
    lint()
      .files(
        kotlin(
            """
          import androidx.annotation.UiThread
          import androidx.annotation.WorkerThread

          @UiThread fun ui() { }

          interface Intf {
              fun runIt(f: () -> Unit) = f()
          }

          class Impl: Intf {
              override fun runIt(f: () -> Unit) = ui()
          }

          @WorkerThread fun run_falseNeg(impl: Intf) = impl.runIt { } // TODO

          @WorkerThread fun run_caught(impl: Impl) = impl.runIt { }

          fun main_caught() = run_falseNeg(Impl())

          fun main_falseNeg() = run_falseNeg(Impl() as Intf) // TODO
          """
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/Intf.kt:16: Error: Call must be from @{Main,Ui}Thread, but context is allowing @WorkerThread [ThreadConstraint]
        @WorkerThread fun run_caught(impl: Impl) = impl.runIt { }
                                                        ~~~~~~~~~
        src/Intf.kt:18: Error: Argument must allow calling runIt() from @WorkerThread, but that call is requiring @{Main,Ui}Thread [ThreadConstraint]
        fun main_caught() = run_falseNeg(Impl())
                                         ~~~~~~
        2 errors, 0 warnings
        """
          .trimIndent()
      )
  }

  fun `test vararg`() {
    lint()
      .files(
        kotlin(
            """
          import androidx.annotation.UiThread
          import androidx.annotation.WorkerThread

          class UiWork: Runnable {
              @UiThread override fun run() { }
          }

          class HeavyWork: Runnable {
              @WorkerThread override fun run() { }
          }

          fun runEach(vararg tasks: Runnable) {
              for (task in tasks) task.run()
          }

          @WorkerThread fun runEachWorker() = runEach(HeavyWork(), HeavyWork()) // ok
          @WorkerThread fun runNone() = runEach() // also ok
          @WorkerThread fun runEachUi() = runEach(UiWork(), UiWork()) // nope


          """
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/UiWork.kt:18: Error: Call must be from @{Main,Ui}Thread, but context is allowing @WorkerThread [ThreadConstraint]
        @WorkerThread fun runEachUi() = runEach(UiWork(), UiWork()) // nope
                                        ~~~~~~~~~~~~~~~~~~~~~~~~~~~
        1 error
        """
          .trimIndent()
      )
  }

  fun `test kotlin properties`() {
    lint()
      .files(
        kotlin(
            """
          import androidx.annotation.UiThread
          import androidx.annotation.WorkerThread
          import androidx.annotation.AnyThread

          class Test1 {
              var inferredUiProp: Int
                get() = uiWork()
                set(v) { uiWork() }

              var cheapProp: Int
                get() = 42
                set(v) { }

              val lazyProp: Int by lazy {
                uiWork()
              }

              @get:UiThread
              @set:UiThread
              var uiProp: Int
                get() = uiWork() // ok
                set(v) { }

              @get:WorkerThread
              @set:WorkerThread
              var workerProp: Int
                get() = uiWork() // error
                set(v) { }

              @UiThread private fun uiWork(): Int = 42

              @AnyThread fun cheapPropFromAny() {
                  cheapProp
              }

              @AnyThread fun uiFromAny() {
                  inferredUiProp // error
              }
          }

          // class-level annotation ignored by properties
          @WorkerThread
          class Test2 {
              var inferredWorkerProp: Int
                get() = heavyWork()
                set(v) { heavyWork() }

              var cheapProp: Int = 42 // simple property should not inherit class annotation

              val lazyProp: Int by lazy {
                heavyWork()
              }

              @get:WorkerThread
              @set:WorkerThread
              var workerProp: Int
                 get() = heavyWork() // ok
                 set(v) { }

              @get:UiThread
              @set:UiThread
              var uiProp: Int
                 get() = heavyWork() // error
                 set(v) { }

              private fun heavyWork(): Int = 42

              @AnyThread private fun cheapPropFromAny() {
                  cheapProp // ok
              }

              @AnyThread private fun workerPropFromAny() {
                  workerProp // error
              }

              @AnyThread private fun workerPropSetFromAny() {
                  workerProp = 0 // error
              }
          }

          @AnyThread
          fun main1(): Boolean {
              val test = Test1()
              test.uiProp == 32 // error
              test.uiProp++ // error
          }

          @AnyThread
          fun main2() {
              val test = Test2()
              test.workerProp = 42
              id(Test2()).workerProp = 43
          }

          fun<X> id(x: X): X = x
          """
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/Test1.kt:27: Error: Call must be from @{Main,Ui}Thread, but context is allowing @WorkerThread [ThreadConstraint]
              get() = uiWork() // error
                      ~~~~~~~~
        src/Test1.kt:37: Error: Property call must be from @{Main,Ui}Thread, but context is allowing @AnyThread [ThreadConstraint]
                inferredUiProp // error
                ~~~~~~~~~~~~~~
        src/Test1.kt:63: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
               get() = heavyWork() // error
                       ~~~~~~~~~~~
        src/Test1.kt:73: Error: Property call must be from @WorkerThread, but context is allowing @AnyThread [ThreadConstraint]
                workerProp // error
                ~~~~~~~~~~
        src/Test1.kt:77: Error: Call must be from @WorkerThread, but context is allowing @AnyThread [ThreadConstraint]
                workerProp = 0 // error
                ~~~~~~~~~~~~~~
        src/Test1.kt:84: Error: Property call must be from @{Main,Ui}Thread, but context is allowing @AnyThread [ThreadConstraint]
            test.uiProp == 32 // error
            ~~~~~~~~~~~
        src/Test1.kt:85: Error: Call must be from @{Main,Ui}Thread, but context is allowing @AnyThread [ThreadConstraint]
            test.uiProp++ // error
            ~~~~~~~~~~~~~
        src/Test1.kt:91: Error: Call must be from @WorkerThread, but context is allowing @AnyThread [ThreadConstraint]
            test.workerProp = 42
            ~~~~~~~~~~~~~~~~~~~~
        src/Test1.kt:92: Error: Call must be from @WorkerThread, but context is allowing @AnyThread [ThreadConstraint]
            id(Test2()).workerProp = 43
            ~~~~~~~~~~~~~~~~~~~~~~~~~~~
        9 errors
        """
          .trimIndent()
      )
  }

  fun `test unannotated local variable having refined type`() {
    lint()
      .files(
        kotlin(
            """
            import androidx.annotation.WorkerThread
            import androidx.annotation.AnyThread

            @WorkerThread fun work() { }

            @AnyThread
            fun wrapWork(): () -> Unit {
                val doer = { work() }
                return doer
            }

            fun wrapWorkAnnotated(): () -> Unit {
                val doer : () -> Unit = { work() }
                return doer
            }

            fun runIt(run: () -> Unit) = run()

            @AnyThread
            fun main() {
                runIt(wrapWork())
                runIt(wrapWorkAnnotated())
            }
            """
              .trimIndent()
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test.kt:21: Error: Call must be from @WorkerThread, but context is allowing @AnyThread [ThreadConstraint]
            runIt(wrapWork())
            ~~~~~~~~~~~~~~~~~
        src/test.kt:22: Error: Call must be from @WorkerThread, but context is allowing @AnyThread [ThreadConstraint]
            runIt(wrapWorkAnnotated())
            ~~~~~~~~~~~~~~~~~~~~~~~~~~
        2 errors
        """
          .trimIndent()
      )
  }

  fun testOverloadedOperators() {
    lint()
      .files(
        kotlin(
            """
          import androidx.annotation.UiThread
          import androidx.annotation.WorkerThread
          import androidx.annotation.AnyThread
          import androidx.annotation.BinderThread

          data object Value {
              @WorkerThread
              operator fun plus(that: Value): Value = Value

              @WorkerThread
              operator fun get(k: Int): Int = k

              @WorkerThread
              operator fun set(k: String, v: Any) { }

              @WorkerThread
              operator fun invoke(x: String): Int = 0
          }

          @WorkerThread
          operator fun Value.minus(that: Value): Value = that

          @WorkerThread
          operator fun Value.get(k: String): String = k

          @WorkerThread
          operator fun Value.set(k: Int, v: String) { }

          @WorkerThread
          operator fun Value.invoke(x1: String, x2: Int): Int = x2

          class Test {
              var value = Value

              @AnyThread
              fun f() {
                  value += value
                  value[42]
                  value["foo"] = 42
                  value("qux")
                  value -= value
                  value["bar"]
                  value[21] = "word"
                  value("qux", 0)
              }
          }
          """
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/Value.kt:37: Error: Call must be from @WorkerThread, but context is allowing @AnyThread [ThreadConstraint]
                value += value
                ~~~~~~~~~~~~~~
        src/Value.kt:38: Error: Call must be from @WorkerThread, but context is allowing @AnyThread [ThreadConstraint]
                value[42]
                ~~~~~~~~~
        src/Value.kt:39: Error: Call must be from @WorkerThread, but context is allowing @AnyThread [ThreadConstraint]
                value["foo"] = 42
                ~~~~~~~~~~~~~~~~~
        src/Value.kt:40: Error: Call must be from @WorkerThread, but context is allowing @AnyThread [ThreadConstraint]
                value("qux")
                ~~~~~~~~~~~~
        src/Value.kt:41: Error: Call must be from @WorkerThread, but context is allowing @AnyThread [ThreadConstraint]
                value -= value
                ~~~~~~~~~~~~~~
        src/Value.kt:42: Error: Call must be from @WorkerThread, but context is allowing @AnyThread [ThreadConstraint]
                value["bar"]
                ~~~~~~~~~~~~
        src/Value.kt:43: Error: Call must be from @WorkerThread, but context is allowing @AnyThread [ThreadConstraint]
                value[21] = "word"
                ~~~~~~~~~~~~~~~~~~
        src/Value.kt:44: Error: Call must be from @WorkerThread, but context is allowing @AnyThread [ThreadConstraint]
                value("qux", 0)
                ~~~~~~~~~~~~~~~
        8 errors
        """
          .trimIndent()
      )
  }

  fun testLocalFunction() {
    lint()
      .files(
        kotlin(
            """
          import androidx.annotation.UiThread
          import androidx.annotation.WorkerThread
          import androidx.annotation.AnyThread

          @UiThread
          fun main() {
              fun<X> id(x: X): X = x
              @UiThread fun ui() { id(42) }
              @WorkerThread fun work() { id("foo") }
              id(::ui).invoke() // ok
              id(::ui)() //ok
              id(::work).invoke() // ERROR
              id(::work)() // ERROR
          }
          """
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test.kt:12: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
            id(::work).invoke() // ERROR
                       ~~~~~~~~
        src/test.kt:13: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
            id(::work)() // ERROR
            ~~~~~~~~~~~~
        2 errors
        """
          .trimIndent()
      )
  }

  fun testLocalFunctionInsideClass() {
    lint()
      .files(
        kotlin(
            """
          import androidx.annotation.UiThread
          import androidx.annotation.WorkerThread
          import androidx.annotation.AnyThread

          class Test {
              @UiThread
              fun main() {
                  fun<X> id(x: X): X = x
                  @UiThread fun ui() { id(42) }
                  @WorkerThread fun work() { id("foo") }
                  id(::ui)() //ok
                  id(::work)() // ERROR
              }
          }
          """
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/Test.kt:12: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
                id(::work)() // ERROR
                ~~~~~~~~~~~~
        1 error
        """
          .trimIndent()
      )
  }

  fun testSwappedArgumentByName() {
    lint()
      .files(
        kotlin(
            """
            import androidx.annotation.UiThread
            import androidx.annotation.WorkerThread
            import androidx.annotation.AnyThread

            @UiThread fun ui() { }
            @WorkerThread fun worker() { }

            fun acceptCallbacks(used: () -> Unit, ignored: () -> Unit) = used()

            @UiThread fun ok_unnamed() = acceptCallbacks(::ui, ::worker)

            @UiThread fun ok_named_param() = acceptCallbacks(used = ::ui, ignored = ::worker)

            @UiThread fun ok_named_param_swapped() = acceptCallbacks(ignored = ::worker, used = ::ui)

            @UiThread fun error() = acceptCallbacks(::worker, ::ui)

            @UiThread fun error_named_param() = acceptCallbacks(used = ::worker, ignored = ::ui)

            @UiThread fun error_named_param_swapped() = acceptCallbacks(ignored = ::ui, used = ::worker)

            """
              .trimIndent()
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test.kt:16: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
        @UiThread fun error() = acceptCallbacks(::worker, ::ui)
                                ~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~
        src/test.kt:18: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
        @UiThread fun error_named_param() = acceptCallbacks(used = ::worker, ignored = ::ui)
                                            ~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~
        src/test.kt:20: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
        @UiThread fun error_named_param_swapped() = acceptCallbacks(ignored = ::ui, used = ::worker)
                                                    ~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~
        3 errors
        """
          .trimIndent()
      )
  }

  fun testOverloadedReceiver() {
    lint()
      .files(
        kotlin(
            """
          package mykotlin
          import androidx.annotation.UiThread
          import androidx.annotation.WorkerThread
          import androidx.annotation.AnyThread

          class Outer {
              @UiThread open fun f() { }

              inner class Inner {
                  @WorkerThread open fun g() {
                      this@Outer.f() // ERROR
                      f() // ERROR
                      g() // ok
                  }
              }
          }
          """
          )
          .indented(),
        java(
            """
            package myjava;
            import androidx.annotation.UiThread;
            import androidx.annotation.WorkerThread;
            import androidx.annotation.AnyThread;

            class JOuter {
                @WorkerThread public void jf() { }
                private class JInner {
                    @UiThread public void jg() {
                        JOuter.this.jf(); // ERROR
                        jf(); // ERROR
                        jg(); // ok
                    }
                }
            }
          """
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/myjava/JOuter.java:10: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
                    JOuter.this.jf(); // ERROR
                                ~~~~
        src/myjava/JOuter.java:11: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
                    jf(); // ERROR
                    ~~~~
        src/mykotlin/Outer.kt:11: Error: Call must be from @{Main,Ui}Thread, but context is allowing @WorkerThread [ThreadConstraint]
                    this@Outer.f() // ERROR
                               ~~~
        src/mykotlin/Outer.kt:12: Error: Call must be from @{Main,Ui}Thread, but context is allowing @WorkerThread [ThreadConstraint]
                    f() // ERROR
                    ~~~
        4 errors
        """
          .trimIndent()
      )
  }

  fun testAnonObjectUnderStaticMethod() {
    lint()
      .files(
        kotlin(
            """
          import androidx.annotation.UiThread
          import androidx.annotation.WorkerThread
          import androidx.annotation.AnyThread

          interface Interface {
              fun f()

              companion object {
                  @JvmStatic
                  fun getInstance(param: Param): Interface =
                      object : Interface {
                          @WorkerThread override fun f() = 42
                      }
              }
          }

          fun runIntf(intf: Interface) {
              intf.f()
          }

          @UiThread
          fun main() {
              runIntf(Interface.getInstance(object : Param { }))
          }

          interface Param { }
          """
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/Interface.kt:23: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
            runIntf(Interface.getInstance(object : Param { }))
            ~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~
        1 error
        """
          .trimIndent()
      )
  }

  fun testTypeParamInstantiation() {
    lint()
      .files(
        java(
            """
            import androidx.annotation.UiThread;
            import androidx.annotation.WorkerThread;

            class Test {
              interface Box<T> {
                T unbox();
              }

              static<T> T indirectlyUnbox(Box<T> b) {
                  return b.unbox();
              }

              static class Worker {
                  @WorkerThread void work() { }
              }

              @UiThread static void ui(Box<Worker> b) {
                  indirectlyUnbox(b).work();
              }

              /* TODO b/437405527
              interface WorkerBox extends Box<Worker> { }
              @UiThread static void ui1(WorkerBox b) {
                  indirectlyUnbox(b).work();
              }
              */
            }
            """
              .trimIndent()
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/Test.java:18: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
              indirectlyUnbox(b).work();
                                 ~~~~~~
        1 error
        """
          .trimIndent()
      )
  }

  fun testDifferentModules() {
    val project1 =
      project()
        .files(
          kotlin(
              """
              package module1
              import androidx.annotation.WorkerThread

              @WorkerThread fun work() { }

              fun runIt(f: () -> Unit) = f()

              fun ignoreIt(f: () -> Unit) { }
              """
                .trimIndent()
            )
            .indented(),
          SUPPORT_ANNOTATIONS_JAR,
        )

    val project2 =
      project()
        .files(
          kotlin(
              """
              package module2
              import androidx.annotation.UiThread
              import androidx.annotation.WorkerThread
              import module1.work
              import module1.runIt
              import module1.ignoreIt

              @UiThread fun main() = work() // error

              @WorkerThread fun runWorkerOnWorker() = runIt(::work) // ok

              @UiThread fun ignoreWorkerOnUi() = ignoreIt(::work) // ok

              @UiThread fun runWorkerOnUi() = runIt(::runWorkerOnWorker) // error
              """
                .trimIndent()
            )
            .indented(),
          SUPPORT_ANNOTATIONS_JAR,
        )
        .dependsOn(project1)

    val project3 =
      project()
        .files(
          kotlin(
              """
              package module3
              import androidx.annotation.UiThread
              import androidx.annotation.WorkerThread
              import module1.runIt
              import module2.runWorkerOnUi

              @WorkerThread fun main() = runIt(::runWorkerOnUi) // error
              """
                .trimIndent()
            )
            .indented(),
          SUPPORT_ANNOTATIONS_JAR,
        )
        .dependsOn(project1)
        .dependsOn(project2)

    lint()
      .projects(project1, project2, project3)
      .run()
      .expect(
        """
        src/module3/test.kt:7: Error: Call must be from @{Main,Ui}Thread, but context is allowing @WorkerThread [ThreadConstraint]
@WorkerThread fun main() = runIt(::runWorkerOnUi) // error
                           ~~~~~~~~~~~~~~~~~~~~~~
../lib2/src/module2/test.kt:8: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
@UiThread fun main() = work() // error
                       ~~~~~~
../lib2/src/module2/test.kt:14: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
@UiThread fun runWorkerOnUi() = runIt(::runWorkerOnWorker) // error
                                ~~~~~~~~~~~~~~~~~~~~~~~~~~
3 errors
        """
      )
  }

  fun `test lambda passed to method from different module`() {
    val project1 =
      project()
        .files(
          kotlin(
              """
              package module1
              import androidx.annotation.UiThread

              @UiThread fun onUi(f: () -> Unit) = f()
              """
                .trimIndent()
            )
            .indented(),
          SUPPORT_ANNOTATIONS_JAR,
        )

    val project2 =
      project()
        .files(
          kotlin(
              """
              package module2
              import androidx.annotation.UiThread
              import androidx.annotation.WorkerThread
              import module1.onUi

              @WorkerThread fun work() { }
              @UiThread fun ui() { }

              fun caller() {
                onUi {
                  work() // ERROR: pinpointed against the lambda's requirement
                  ui() // OK
                }
              }
              """
                .trimIndent()
            )
            .indented(),
          SUPPORT_ANNOTATIONS_JAR,
        )
        .dependsOn(project1)

    lint()
      // Windows CI runs only the default mode; force the partial one, which is checked separately
      .testModes(TestMode.DEFAULT, TestMode.PARTIAL)
      .projects(project1, project2)
      // In global analysis the callee is indexed in the module, whose evolving summary can't
      // soundly seed the lambda's inference, so the report stays on the whole argument. In
      // partial analysis the callee's summary is a loaded, final result, so its constraint
      // checks the lambda body statement by statement.
      .expectIdenticalTestModeOutput(false)
      .run()
      .expect(
        """
        src/module2/test.kt:10: Error: Argument must run from @{Main,Ui}Thread, but has an unsatisfiable thread requirement [ThreadConstraint]
          onUi {
               ^
        src/module2/test.kt:11: Error: Statement must run from @{Main,Ui}Thread, incompatible with earlier code that must run from @WorkerThread [ThreadConstraint]
            work() // ERROR: pinpointed against the lambda's requirement
            ^
        2 errors
        """
          .trimIndent()
      )
      .expect(
        """
        src/module2/test.kt:11: Error: Call must be from @WorkerThread, but the work passed to onUi is expected to run from @{Main,Ui}Thread [ThreadConstraint]
            work() // ERROR: pinpointed against the lambda's requirement
            ~~~~~~
        1 error
        """
          .trimIndent(),
        testMode = TestMode.PARTIAL,
      )
  }

  fun `test partial analysis without partial-results-dir`() {
    val dir =
      getProjectDir(
        null,
        java("src/Test.java", "class Test {}"),
        xml(
          "project.xml",
          """
          <project>
            <module name="app" android="true">
              <src file="src/Test.java"/>
              <dep module="lib"/>
            </module>
            <module name="lib" library="true"/>
          </project>
          """,
        ),
      )
    val projectXml = File(dir, "project.xml").path
    MainTest.checkDriver(
      "",
      "",
      ERRNO_SUCCESS,
      arrayOf("--check", "ThreadConstraint", "--analyze-only", "--project", projectXml),
      null,
      null,
    )
    MainTest.checkDriver(
      "No issues found.",
      "",
      ERRNO_SUCCESS,
      arrayOf("--check", "ThreadConstraint,LintError", "--report-only", "--project", projectXml),
      null,
      null,
    )
  }

  /* Old tests from [ThreadDetectorTest] */

  fun testThreading() {
    lint()
      .files(
        java(
          "src/test/pkg/ThreadTest.java",
          "" +
            "package test.pkg;\n" +
            "\n" +
            "import androidx.annotation.MainThread;\n" +
            "import androidx.annotation.UiThread;\n" +
            "import androidx.annotation.WorkerThread;\n" +
            "\n" +
            "public class ThreadTest {\n" +
            "    public static AsyncTask testTask() {\n" +
            "\n" +
            "        return new AsyncTask() {\n" +
            "            final CustomView view = new CustomView();\n" +
            "\n" +
            "            @Override\n" +
            "            protected void doInBackground(Object... params) {\n" +
            "                onPreExecute(); // ERROR\n" +
            "                view.paint(); // OK, subclass more permissive\n" +
            "                publishProgress(); // OK\n" +
            "            }\n" +
            "\n" +
            "            @Override\n" +
            "            protected void onPreExecute() {\n" +
            "                publishProgress(); // ERROR\n" +
            "                onProgressUpdate(); // OK\n" +
            "            }\n" +
            "        };\n" +
            "    }\n" +
            "\n" +
            "    @UiThread\n" +
            "    public static class View {\n" +
            "        public void paint() {\n" +
            "        }\n" +
            "    }\n" +
            "\n" +
            "    public static class CustomView extends View {\n" +
            "        @Override public void paint() {\n" +
            "        }\n" +
            "    }\n" +
            "\n" +
            "    public abstract static class AsyncTask {\n" +
            "        @WorkerThread\n" +
            "        protected abstract void doInBackground(Object... params);\n" +
            "\n" +
            "        @MainThread\n" +
            "        protected void onPreExecute() {\n" +
            "        }\n" +
            "\n" +
            "        @MainThread\n" +
            "        protected void onProgressUpdate(Object... values) {\n" +
            "        }\n" +
            "\n" +
            "        @WorkerThread\n" +
            "        protected final void publishProgress(Object... values) {\n" +
            "        }\n" +
            "    }\n" +
            "}\n",
        ),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/ThreadTest.java:15: Error: Call must be from @{Main,Ui}Thread, but super method AsyncTask.doInBackground(…) is allowing @WorkerThread [ThreadConstraint]
                        onPreExecute(); // ERROR
                        ~~~~~~~~~~~~~~
        src/test/pkg/ThreadTest.java:22: Error: Call must be from @WorkerThread, but super method AsyncTask.onPreExecute(…) is allowing @{Main,Ui}Thread [ThreadConstraint]
                        publishProgress(); // ERROR
                        ~~~~~~~~~~~~~~~~~
        2 errors
        """
          .trimIndent()
      )
  }

  fun testFieldReferencesOk() {
    lint()
      .files(
        java(
            "src/test/pkg/ThreadTest.java",
            """
                package test.pkg;

                import androidx.annotation.MainThread;
                import androidx.annotation.UiThread;
                import androidx.annotation.WorkerThread;

                @SuppressWarnings({"ClassNameDiffersFromFileName", "MethodMayBeStatic"})
                public class ThreadTest2 {
                    @UiThread
                    public static class View {
                        public int field = 42;
                        public void paint() {
                        }
                    }

                    @WorkerThread
                    protected final void useView(View view) {
                        int status = view.field; // OK
                    }
                }
                """,
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expectClean()
  }

  fun testConstructor() {
    lint()
      .files(
        LintDetectorTest.java(
          "src/test/pkg/ConstructorTest.java",
          "" +
            "package test.pkg;\n" +
            "\n" +
            "import androidx.annotation.DrawableRes;\n" +
            "import androidx.annotation.IntRange;\n" +
            "import androidx.annotation.UiThread;\n" +
            "import androidx.annotation.WorkerThread;\n" +
            "\n" +
            "public class ConstructorTest {\n" +
            "    @UiThread\n" +
            "    ConstructorTest(@DrawableRes int iconResId, @IntRange(from = 5) int start) {\n" +
            "    }\n" +
            "\n" +
            "    public void testParameters() {\n" +
            "        new ConstructorTest(1, 3);\n" +
            "    }\n" +
            "\n" +
            "    @WorkerThread\n" +
            "    public void testMethod(int res, int range) {\n" +
            "        new ConstructorTest(res, range);\n" +
            "    }\n" +
            "}\n",
        ),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/ConstructorTest.java:19: Error: Call must be from @{Main,Ui}Thread, but context is allowing @WorkerThread [ThreadConstraint]
                new ConstructorTest(res, range);
                ~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~
        1 errors, 0 warnings
        """
          .trimIndent()
      )
  }

  fun testThreadingIssue207313() {
    // Regression test for scenario in
    //  https://code.google.com/p/android/issues/detail?id=207313
    lint()
      .files(
        java(
          "src/test/pkg/BigClass.java",
          "" +
            "package test.pkg;\n" +
            "\n" +
            "import androidx.annotation.UiThread;\n" +
            "import androidx.annotation.WorkerThread;\n" +
            "\n" +
            "@UiThread // it's here to prevent putting it on all 100 methods\n" +
            "class BigClass {\n" +
            "    void f1() { }\n" +
            "    void f2() { }\n" +
            "    //...\n" +
            "    void f100() { }\n" +
            "    @WorkerThread // this single method is not UI, it's something else\n" +
            "    void g() { }\n" +
            "    BigClass() { }\n" +
            "}\n",
        ),
        java(
          "src/test/pkg/BigClassClient.java",
          "" +
            "package test.pkg;\n" +
            "\n" +
            "import androidx.annotation.UiThread;\n" +
            "import androidx.annotation.WorkerThread;\n" +
            "\n" +
            "@SuppressWarnings(\"unused\")\n" +
            "public class BigClassClient {\n" +
            "    @WorkerThread\n" +
            "    void worker() {\n" +
            "        BigClass o = new BigClass();\n" +
            "        o.f1();   // correct WrongThread: must be called from the UI thread currently inferred thread is worker\n" +
            "        o.f2();   // correct WrongThread: must be called from the UI thread currently inferred thread is worker\n" +
            "        o.f100(); // correct WrongThread: must be called from the UI thread currently inferred thread is worker\n" +
            "        o.g();    // unexpected WrongThread: must be called from the UI thread currently inferred thread is worker\n" +
            "    }\n" +
            "    @UiThread\n" +
            "    void ui() {\n" +
            "        BigClass o = new BigClass();\n" +
            "        o.f1();   // no problem\n" +
            "        o.f2();   // no problem\n" +
            "        o.f100(); // no problem\n" +
            "        o.g();    // correct WrongThread: must be called from the worker thread currently inferred thread is UI\n" +
            "    }\n" +
            "}\n",
        ),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/BigClassClient.java:11: Error: Call must be from @{Main,Ui}Thread, but context is allowing @WorkerThread [ThreadConstraint]
                o.f1();   // correct WrongThread: must be called from the UI thread currently inferred thread is worker
                  ~~~~
        src/test/pkg/BigClassClient.java:12: Error: Call must be from @{Main,Ui}Thread, but context is allowing @WorkerThread [ThreadConstraint]
                o.f2();   // correct WrongThread: must be called from the UI thread currently inferred thread is worker
                  ~~~~
        src/test/pkg/BigClassClient.java:13: Error: Call must be from @{Main,Ui}Thread, but context is allowing @WorkerThread [ThreadConstraint]
                o.f100(); // correct WrongThread: must be called from the UI thread currently inferred thread is worker
                  ~~~~~~
        src/test/pkg/BigClassClient.java:22: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
                o.g();    // correct WrongThread: must be called from the worker thread currently inferred thread is UI
                  ~~~
        4 errors
        """
          .trimIndent()
      )
  }

  fun testThreadingIssue207302() {
    // Regression test for
    //    https://code.google.com/p/android/issues/detail?id=207302
    lint()
      .files(
        java(
          "src/test/pkg/TestPostRunnable.java",
          "" +
            "package test.pkg;\n" +
            "\n" +
            "import androidx.annotation.WorkerThread;\n" +
            "import android.view.View;\n" +
            "\n" +
            "public class TestPostRunnable {\n" +
            "    View view;\n" +
            "    @WorkerThread\n" +
            "    void f() {\n" +
            "        view.post(new Runnable() {\n" +
            "            @Override public void run() {\n" +
            "                // stuff on UI thread\n" +
            "            }\n" +
            "        });\n" +
            "    }\n" +
            "}",
        ),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expectClean()
  }

  fun `test View's assumptions working for EditText`() {
    lint()
      .files(
        kotlin(
            """
            package test.pkg
            import android.widget.EditText
            import androidx.annotation.UiThread
            import androidx.annotation.WorkerThread

            @UiThread fun ui() { }

            @WorkerThread fun worker() { }

            @WorkerThread
            fun schedule(editText: EditText) {
                editText.post { ui() } // OK: safe from any thread, and the runnable runs on the UI thread
                editText.post { worker() } // ERROR: the runnable runs on the UI thread
                editText.postDelayed({ worker() }, 100) // ERROR: the runnable runs on the UI thread
                editText.post(::worker) // ERROR: same, with the runnable's effect known only when applying `View.post`'s assumption
            }
            """
              .trimIndent()
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/test.kt:13: Error: Call must be from @WorkerThread, but the work passed to post is expected to run from @{Main,Ui}Thread [ThreadConstraint]
            editText.post { worker() } // ERROR: the runnable runs on the UI thread
                            ~~~~~~~~
        src/test/pkg/test.kt:14: Error: Call must be from @WorkerThread, but the work passed to postDelayed is expected to run from @{Main,Ui}Thread [ThreadConstraint]
            editText.postDelayed({ worker() }, 100) // ERROR: the runnable runs on the UI thread
                                   ~~~~~~~~
        src/test/pkg/test.kt:15: Error: Argument must allow calling run() from @{Main,Ui}Thread, but that call is requiring @WorkerThread [ThreadConstraint]
            editText.post(::worker) // ERROR: same, with the runnable's effect known only when applying `View.post`'s assumption
                          ~~~~~~~~
        3 errors
        """
          .trimIndent()
      )
  }

  fun `test View's assumptions working for subclass in scope without overriding`() {
    lint()
      .files(
        kotlin(
            """
            package test.pkg
            import android.content.Context
            import android.view.View
            import androidx.annotation.WorkerThread

            @WorkerThread fun worker() { }

            class MyView(context: Context) : View(context)

            @WorkerThread
            fun schedule(view: MyView) {
                view.post { worker() } // ERROR: `MyView` is indexed but doesn't declare `post`, which `View` does
            }
            """
              .trimIndent()
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/MyView.kt:12: Error: Call must be from @WorkerThread, but the work passed to post is expected to run from @{Main,Ui}Thread [ThreadConstraint]
            view.post { worker() } // ERROR: `MyView` is indexed but doesn't declare `post`, which `View` does
                        ~~~~~~~~
        1 error
        """
          .trimIndent()
      )
  }

  fun `test assumptions working through chain of overriding declarations`() {
    lint()
      .files(
        java(
            """
            package test.pkg;

            import androidx.annotation.UiThread;
            import androidx.annotation.WorkerThread;
            import java.util.HashMap;
            import java.util.LinkedHashMap;

            class Test {
                @WorkerThread static void worker() { }

                @UiThread static void updateUi() { }

                @UiThread
                static void ui(HashMap<String, Integer> h, LinkedHashMap<String, Integer> lh) {
                    h.forEach((k, v) -> worker()); // ERROR: `HashMap.forEach` overrides `Map.forEach`
                    lh.forEach((k, v) -> worker()); // ERROR: `LinkedHashMap.forEach` overrides `HashMap.forEach`, which overrides `Map.forEach`
                    lh.forEach((k, v) -> updateUi()); // OK
                }
            }
            """
              .trimIndent()
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/Test.java:15: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
                h.forEach((k, v) -> worker()); // ERROR: `HashMap.forEach` overrides `Map.forEach`
                  ~~~~~~~~~~~~~~~~~~~~~~~~~~~
        src/test/pkg/Test.java:16: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
                lh.forEach((k, v) -> worker()); // ERROR: `LinkedHashMap.forEach` overrides `HashMap.forEach`, which overrides `Map.forEach`
                   ~~~~~~~~~~~~~~~~~~~~~~~~~~~
        2 errors
        """
          .trimIndent()
      )
  }

  fun `test super-class's annotation as default for compiled subclasses' methods`() {
    lint()
      .files(
        kotlin(
            """
            package test.pkg
            import android.content.Context
            import android.view.View
            import android.widget.EditText
            import androidx.annotation.WorkerThread

            @WorkerThread fun worker() { }

            @WorkerThread
            fun update(editText: EditText) {
                editText.post { editText.setText("!") } // OK: `post` is assumed safe from any thread, and the runnable runs on the UI thread
                editText.setVisibility(View.GONE) // ERROR: `setVisibility` is declared by the annotated `View` itself
                editText.setText("!") // ERROR: `setText` is declared by `TextView`, class-annotated via `View`
                editText.setSelection(0) // ERROR: `setSelection` is declared by `EditText`, class-annotated via `TextView` and `View`
            }

            open class MyEditText(context: Context) : EditText(context) {
                override fun setSelection(index: Int) { worker() } // ERROR: overriding `EditText.setSelection` takes the same default
            }

            class MyOtherEditText(context: Context) : MyEditText(context) {
                override fun setSelection(index: Int) { worker() } // ERROR: so does overriding it through an override in scope
            }
            """
              .trimIndent()
          )
          .indented(),
        VIEW_UI_THREAD_ANNOTATIONS,
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/MyEditText.kt:12: Error: Call must be from @{Main,Ui}Thread, but context is allowing @WorkerThread [ThreadConstraint]
            editText.setVisibility(View.GONE) // ERROR: `setVisibility` is declared by the annotated `View` itself
                     ~~~~~~~~~~~~~~~~~~~~~~~~
        src/test/pkg/MyEditText.kt:13: Error: Call must be from @{Main,Ui}Thread, but context is allowing @WorkerThread [ThreadConstraint]
            editText.setText("!") // ERROR: `setText` is declared by `TextView`, class-annotated via `View`
                     ~~~~~~~~~~~~
        src/test/pkg/MyEditText.kt:14: Error: Call must be from @{Main,Ui}Thread, but context is allowing @WorkerThread [ThreadConstraint]
            editText.setSelection(0) // ERROR: `setSelection` is declared by `EditText`, class-annotated via `TextView` and `View`
                     ~~~~~~~~~~~~~~~
        src/test/pkg/MyEditText.kt:18: Error: Call must be from @WorkerThread, but super method EditText.setSelection(…) is allowing @{Main,Ui}Thread [ThreadConstraint]
            override fun setSelection(index: Int) { worker() } // ERROR: overriding `EditText.setSelection` takes the same default
                                                    ~~~~~~~~
        src/test/pkg/MyEditText.kt:22: Error: Call must be from @WorkerThread, but super method EditText.setSelection(…) is allowing @{Main,Ui}Thread [ThreadConstraint]
            override fun setSelection(index: Int) { worker() } // ERROR: so does overriding it through an override in scope
                                                    ~~~~~~~~
        5 errors
        """
          .trimIndent()
      )
  }

  fun `test new methods in scope inferred despite annotated superclass`() {
    lint()
      .files(
        kotlin(
            """
            package test.pkg
            import android.content.Context
            import android.widget.EditText
            import androidx.annotation.UiThread
            import androidx.annotation.WorkerThread

            @WorkerThread fun worker() { }

            class MyEditText(context: Context) : EditText(context) {
                fun refresh() { worker() } // OK: a method introduced in scope is inferred rather than defaulted to `View`'s annotation
            }

            @WorkerThread
            fun background(editText: MyEditText) {
                editText.refresh() // OK: `refresh` is inferred to require the worker thread
            }

            @UiThread
            fun foreground(editText: MyEditText) {
                editText.refresh() // ERROR: the inferred requirement is checked at the call site instead
            }
            """
              .trimIndent()
          )
          .indented(),
        VIEW_UI_THREAD_ANNOTATIONS,
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/MyEditText.kt:20: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
            editText.refresh() // ERROR: the inferred requirement is checked at the call site instead
                     ~~~~~~~~~
        1 error
        """
          .trimIndent()
      )
  }

  fun `test statics not defaulted to their class's annotation`() {
    lint()
      .files(
        java(
            """
            package test.pkg;
            import androidx.annotation.UiThread;

            @UiThread
            public class Util {
                public static void helper() { }
                public void refresh() { }
            }
            """
              .trimIndent()
          )
          .indented(),
        kotlin(
            """
            package test.pkg
            import android.view.View
            import androidx.annotation.WorkerThread

            @WorkerThread
            fun work(util: Util) {
                Util.helper() // OK: statics aren't defaulted to their class's annotation, in scope...
                View.generateViewId() // OK: ...or out
                util.refresh() // ERROR: instance methods take the class's annotation
            }
            """
              .trimIndent()
          )
          .indented(),
        VIEW_UI_THREAD_ANNOTATIONS,
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/test.kt:9: Error: Call must be from @{Main,Ui}Thread, but context is allowing @WorkerThread [ThreadConstraint]
            util.refresh() // ERROR: instance methods take the class's annotation
                 ~~~~~~~~~
        1 error
        """
          .trimIndent()
      )
  }

  fun `test compiled base's default honored alongside other annotated bases`() {
    lint()
      .files(
        kotlin(
            """
            package test.pkg
            import android.content.Context
            import android.widget.EditText
            import androidx.annotation.WorkerThread

            @WorkerThread fun worker() { }

            interface Selectable {
                @WorkerThread fun setSelection(index: Int)
            }

            class MyEditText(context: Context) : EditText(context), Selectable {
                override fun setSelection(index: Int) { worker() } // ERROR: `Selectable`'s annotation doesn't hide `EditText.setSelection`'s default
            }

            class MyOtherEditText(context: Context) : EditText(context), Selectable {
                @WorkerThread override fun setSelection(index: Int) { } // ERROR: likewise conflicting with `EditText.setSelection`'s default
            }
            """
              .trimIndent()
          )
          .indented(),
        VIEW_UI_THREAD_ANNOTATIONS,
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/Selectable.kt:13: Error: Call must be from @WorkerThread, but super method EditText.setSelection(…) is allowing @{Main,Ui}Thread [ThreadConstraint]
            override fun setSelection(index: Int) { worker() } // ERROR: `Selectable`'s annotation doesn't hide `EditText.setSelection`'s default
                                                    ~~~~~~~~
        src/test/pkg/Selectable.kt:17: Error: @WorkerThread restricts @{Main,Ui}Thread (from super method EditText.setSelection(…)) [ThreadConstraint]
            @WorkerThread override fun setSelection(index: Int) { } // ERROR: likewise conflicting with `EditText.setSelection`'s default
            ~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~
        2 errors
        """
          .trimIndent()
      )
  }

  fun testRunOnUiThread() {
    lint()
      .files(
        kotlin(
            """
            package test.pkg
            import android.app.Activity
            import androidx.annotation.UiThread
            import androidx.annotation.WorkerThread

            @UiThread fun ui() { }

            @WorkerThread fun worker() { }

            class MyActivity : Activity() {
                @WorkerThread
                fun scheduleFromWorker() {
                    runOnUiThread { ui() } // OK: safe from any thread, and the runnable runs on the UI thread
                    runOnUiThread { worker() } // ERROR: the runnable runs on the UI thread
                }
            }
            """
              .trimIndent()
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/MyActivity.kt:14: Error: Call must be from @WorkerThread, but the work passed to runOnUiThread is expected to run from @{Main,Ui}Thread [ThreadConstraint]
                runOnUiThread { worker() } // ERROR: the runnable runs on the UI thread
                                ~~~~~~~~
        1 error
        """
          .trimIndent()
      )
  }

  fun testRunOnUiThreadSamConstructor() {
    lint()
      .files(
        kotlin(
            """
            package test.pkg
            import android.app.Activity
            import androidx.annotation.WorkerThread

            @WorkerThread fun worker() { }

            class MyActivity : Activity() {
                @WorkerThread
                fun scheduleFromWorker() {
                    runOnUiThread(Runnable { worker() }) // ERROR: pinpointed like a bare lambda
                    runOnUiThread(Runnable { }) // OK
                }
            }
            """
              .trimIndent()
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/MyActivity.kt:10: Error: Call must be from @WorkerThread, but the work passed to runOnUiThread is expected to run from @{Main,Ui}Thread [ThreadConstraint]
                runOnUiThread(Runnable { worker() }) // ERROR: pinpointed like a bare lambda
                                         ~~~~~~~~
        1 error
        """
          .trimIndent()
      )
  }

  fun testMixedPlatformAndAndroidxAnnotations() {
    // Platform code uses the `android.annotation.*` thread annotations, and may call libraries annotated with
    // `androidx.annotation.*`, and vice versa
    lint()
      .files(
        java(
            """
            package android.annotation;
            import static java.lang.annotation.ElementType.*;
            import static java.lang.annotation.RetentionPolicy.SOURCE;
            import java.lang.annotation.*;
            @Retention(SOURCE)
            @Target({METHOD, CONSTRUCTOR, TYPE, PARAMETER})
            public @interface UiThread {}
            """
          )
          .indented(),
        java(
            """
            package android.annotation;
            import static java.lang.annotation.ElementType.*;
            import static java.lang.annotation.RetentionPolicy.SOURCE;
            import java.lang.annotation.*;
            @Retention(SOURCE)
            @Target({METHOD, CONSTRUCTOR, TYPE, PARAMETER})
            public @interface WorkerThread {}
            """
          )
          .indented(),
        java(
            """
            package test.pkg;

            public class Mixed {
                @androidx.annotation.UiThread static void androidxUi() { }

                @androidx.annotation.MainThread static void androidxMain() { }

                @android.annotation.UiThread static void platformUi() { }

                @android.annotation.WorkerThread
                static void platformWorkerCallsAndroidxUi() {
                    androidxUi(); // ERROR
                }

                @androidx.annotation.WorkerThread
                static void androidxWorkerCallsPlatformUi() {
                    platformUi(); // ERROR
                }

                @android.annotation.UiThread
                static void platformUiCallsAndroidxMain() {
                    androidxMain(); // OK: `@UiThread` and `@MainThread` are equivalent
                }

                @androidx.annotation.MainThread
                static void androidxMainCallsPlatformUi() {
                    platformUi(); // OK: `@UiThread` and `@MainThread` are equivalent
                }
            }
            """
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      // The test mode would rewrite the AndroidX annotations into platform ones, defeating the purpose of mixing them
      .skipTestModes(PLATFORM_ANNOTATIONS_TEST_MODE)
      .run()
      .expect(
        """
        src/test/pkg/Mixed.java:12: Error: Call must be from @{Main,Ui}Thread, but context is allowing @WorkerThread [ThreadConstraint]
                androidxUi(); // ERROR
                ~~~~~~~~~~~~
        src/test/pkg/Mixed.java:17: Error: Call must be from @{Main,Ui}Thread, but context is allowing @WorkerThread [ThreadConstraint]
                platformUi(); // ERROR
                ~~~~~~~~~~~~
        2 errors
        """
          .trimIndent()
      )
  }

  fun testPlatformAssumptions() {
    // When analyzing the platform itself, these methods' bodies are available and would otherwise be inferred, or their classes
    // annotated, as `@{Main,Ui}Thread`. Assumptions take precedence, while their non-assumed siblings are still checked.
    lint()
      .files(
        java(
            """
            package android.content.res;
            import android.graphics.drawable.Drawable;
            import androidx.annotation.UiThread;

            public class Resources {
                @UiThread static void ui() { }

                public Drawable getDrawable(int id) { ui(); return null; }
                public Drawable getDrawable(int id, Theme theme) { ui(); return null; }
                public int getColor(int id) { ui(); return 0; }

                public final class Theme {
                    public Drawable getDrawable(int id) { ui(); return null; }
                }
            }
            """
          )
          .indented(),
        java(
            """
            package android.view;
            import androidx.annotation.UiThread;

            @UiThread
            public class View {
                public boolean removeCallbacks(Runnable action) { return true; }
                public void invalidate() { }
            }
            """
          )
          .indented(),
        java(
            """
            package test.pkg;
            import android.content.res.Resources;
            import android.view.View;
            import androidx.annotation.WorkerThread;

            public class Preloader {
                @WorkerThread
                static void preload(Resources resources, Resources.Theme theme, View view, Runnable r) {
                    resources.getDrawable(1); // OK
                    resources.getDrawable(2, theme); // OK
                    theme.getDrawable(3); // OK
                    view.removeCallbacks(r); // OK
                    resources.getColor(4); // ERROR
                    view.invalidate(); // ERROR
                }
            }
            """
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/Preloader.java:13: Error: Call must be from @{Main,Ui}Thread, but context is allowing @WorkerThread [ThreadConstraint]
                resources.getColor(4); // ERROR
                          ~~~~~~~~~~~
        src/test/pkg/Preloader.java:14: Error: Call must be from @{Main,Ui}Thread, but context is allowing @WorkerThread [ThreadConstraint]
                view.invalidate(); // ERROR
                     ~~~~~~~~~~~~
        2 errors
        """
          .trimIndent()
      )
  }

  fun testRunOnUiThreadMatchesLegacyBaseline() {
    // After b/459895811 fixed, old baseline holding the coarser report should still silence the new report
    lint()
      .files(
        kotlin(
            """
            package test.pkg
            import android.app.Activity
            import androidx.annotation.UiThread
            import androidx.annotation.WorkerThread

            @WorkerThread fun worker() { }

            class MyActivity : Activity() {
                @WorkerThread
                fun scheduleFromWorker() {
                    runOnUiThread { worker() } // ERROR: the runnable runs on the UI thread
                }
            }
            """
              .trimIndent()
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .baseline(
        xml(
          "lint-baseline.xml",
          """
          <issues format="5">
              <issue
                  id="ThreadConstraint"
                  message="Argument at `x₀` must allow calling `run()` from @{Main,Ui}Thread, but that call is requiring @WorkerThread."
                  errorLine1="        runOnUiThread { worker() } // ERROR: the runnable runs on the UI thread"
                  errorLine2="        ~~~~~~~~~~~~~~~~~~~~~~~~~~">
                  <location
                      file="src/test/pkg/MyActivity.kt"
                      line="11"/>
              </issue>
          </issues>
          """,
        )
      )
      .run()
      .expectClean()
  }

  fun testLegacyArgumentMessagesInBaselines() {
    val baseline = LintBaseline(ToolsBaseTestLintClient(), File(""))
    val issue = InferredThreadDetector.THREAD
    val pinpointed = "Call must be from @WorkerThread, but the work passed to `runOnUiThread` is expected to run from @{Main,Ui}Thread"
    val legacy = "Argument at `x₀` must allow calling `run()` from @{Main,Ui}Thread, but that call is requiring @WorkerThread."
    // Several failing arguments used to be joined into one message
    val legacyJoined =
      "Argument at `x₀` must run from @WorkerThread, but is requiring @{Main,Ui}Thread. " +
        "Argument at `x₁` must allow calling `run()` from @{Main,Ui}Thread, but that call is requiring @WorkerThread."

    // The legacy whole-call report, with or without backticks
    assertTrue(baseline.sameMessage(issue, pinpointed, legacy))
    assertTrue(baseline.sameMessage(issue, pinpointed, "Argument at x₀ must run from @{Main,Ui}Thread, but is requiring @WorkerThread."))
    assertTrue(baseline.sameMessage(issue, pinpointed, legacyJoined))
    // The legacy requirement was the whole callback's; the pinpointed one is a single statement's, so only the expectation is compared
    assertTrue(baseline.sameMessage(issue, pinpointed, "Argument at `x₀` must run from @{Main,Ui}Thread, but is requiring `@NoThread`."))
    assertTrue(
      baseline.sameMessage(
        issue,
        "Call has an unsatisfiable thread requirement, but the work passed to `runOnUiThread` is expected to run from @{Main,Ui}Thread",
        "Argument at `x₀` must run from @{Main,Ui}Thread, but is requiring @WorkerThread.",
      )
    )

    // Different expected thread, in every sentence, compared whole
    assertFalse(
      baseline.sameMessage(
        issue,
        pinpointed,
        "Argument at `x₀` must allow calling `run()` from @WorkerThread, but that call is requiring @{Main,Ui}Thread.",
      )
    )
    assertFalse(
      baseline.sameMessage(
        issue,
        "Call must be from @WorkerThread, but the work passed to `runOnUiThread` is expected to run from @BinderThread",
        legacyJoined,
      )
    )
    assertFalse(baseline.sameMessage(issue, pinpointed, "Argument at `x₀` must run from @{Main,Ui}, but is requiring @WorkerThread."))

    // Reports on the argument itself are still made, and don't stand for the pinpointed one
    assertFalse(baseline.sameMessage(issue, pinpointed, "Argument must run from @{Main,Ui}Thread, but is requiring @WorkerThread"))
    assertFalse(
      baseline.sameMessage(
        issue,
        pinpointed,
        "Argument must allow calling `run()` from @{Main,Ui}Thread, but that call is requiring @WorkerThread",
      )
    )

    // Pinpointed reports are matched exactly
    assertFalse(
      baseline.sameMessage(
        issue,
        pinpointed,
        "Call must be from @BinderThread, but the work passed to `runOnUiThread` is expected to run from @{Main,Ui}Thread",
      )
    )
    assertFalse(
      baseline.sameMessage(
        issue,
        pinpointed,
        "Call must be from @WorkerThread, but the work passed to `runOnUiThreadLater` is expected to run from @{Main,Ui}Thread",
      )
    )
    assertFalse(
      baseline.sameMessage(
        issue,
        pinpointed,
        "Call must be from @WorkerThread, but the work passed to `runOnUiThread` is expected to run from @UiThread",
      )
    )

    // The report on a method reference used to be on the whole call as well
    val onArgument = "Argument must allow calling `run()` from @{Main,Ui}Thread, but that call is requiring @WorkerThread"
    assertTrue(baseline.sameMessage(issue, onArgument, legacy))
    assertTrue(baseline.sameMessage(issue, onArgument, legacyJoined))
    assertFalse(
      baseline.sameMessage(
        issue,
        onArgument,
        "Argument at `x₀` must allow calling `run()` from @{Main,Ui}Thread, but that call is requiring @BinderThread.",
      )
    )
    assertFalse(baseline.sameMessage(issue, onArgument, "Argument at `x₀` must run from @{Main,Ui}Thread, but is requiring @WorkerThread."))

    // An unsatisfiable requirement used to be spelled as requiring `@NoThread`, on the argument and on the whole call alike
    assertTrue(
      baseline.sameMessage(
        issue,
        "Argument must run from @{Main,Ui}Thread, but has an unsatisfiable thread requirement",
        "Argument must run from @{Main,Ui}Thread, but is requiring `@NoThread`",
      )
    )
    assertTrue(
      baseline.sameMessage(
        issue,
        "Argument at `x₀` must allow calling `run()` from @{Main,Ui}Thread, but that call has an unsatisfiable thread requirement.",
        "Argument at `x₀` must allow calling `run()` from @{Main,Ui}Thread, but that call is requiring `@NoThread`.",
      )
    )
    assertTrue(
      baseline.sameMessage(
        issue,
        "Argument must allow calling `run()` from @{Main,Ui}Thread, but that call has an unsatisfiable thread requirement",
        "Argument at `x₀` must allow calling `run()` from @{Main,Ui}Thread, but that call is requiring `@NoThread`.",
      )
    )
    assertFalse(
      baseline.sameMessage(
        issue,
        "Argument must run from @{Main,Ui}Thread, but has an unsatisfiable thread requirement",
        "Argument must run from @{Main,Ui}Thread, but is requiring @WorkerThread",
      )
    )

    // Other conflicts with a base annotation
    assertFalse(
      baseline.sameMessage(issue, "Call must be from @WorkerThread, but super method `Base.run(…)` is allowing @{Main,Ui}Thread", legacy)
    )
    assertFalse(baseline.sameMessage(issue, "Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread", legacy))
    assertFalse(baseline.sameMessage(issue, pinpointed, "Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread"))
  }

  fun testBaseAssumption_concurrencyUtils() {
    lint()
      .files(
        kotlin(
            """
            package test.pkg
            import androidx.annotation.UiThread
            import androidx.annotation.WorkerThread
            import java.util.Timer
            import java.util.TimerTask
            import java.util.concurrent.CompletableFuture
            import kotlin.concurrent.thread

            @UiThread fun ui() { }

            @WorkerThread fun worker() { }

            @UiThread
            fun schedule(timer: Timer) {
                thread { worker() } // OK: the block runs on a fresh background thread
                thread { ui() } // ERROR
                Thread { worker() }.start() // OK
                Thread { ui() }.start() // ERROR
                CompletableFuture.runAsync { worker() } // OK
                CompletableFuture.runAsync { ui() } // ERROR
                CompletableFuture.supplyAsync { worker(); 42 } // OK
                timer.schedule(object : TimerTask() {
                    override fun run() { worker() } // OK
                }, 100L)
                timer.schedule(object : TimerTask() {
                    override fun run() { ui() } // ERROR
                }, 100L)
            }
            """
              .trimIndent()
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/test.kt:16: Error: Call must be from @{Main,Ui}Thread, but the work passed to thread is expected to run from @WorkerThread [ThreadConstraint]
            thread { ui() } // ERROR
                     ~~~~
        src/test/pkg/test.kt:18: Error: Call must be from @{Main,Ui}Thread, but the work passed to constructor Thread is expected to run from @WorkerThread [ThreadConstraint]
            Thread { ui() }.start() // ERROR
                     ~~~~
        src/test/pkg/test.kt:20: Error: Call must be from @{Main,Ui}Thread, but the work passed to runAsync is expected to run from @WorkerThread [ThreadConstraint]
            CompletableFuture.runAsync { ui() } // ERROR
                                         ~~~~
        src/test/pkg/test.kt:26: Error: Call must be from @{Main,Ui}Thread, but the work passed to schedule is expected to run from @WorkerThread [ThreadConstraint]
                override fun run() { ui() } // ERROR
                                     ~~~~
        4 errors
        """
          .trimIndent()
      )
  }

  fun testBaseAssumption_moreCombinators() {
    lint()
      .files(
        kotlin(
            """
            package test.pkg
            import androidx.annotation.WorkerThread
            import androidx.annotation.UiThread
            import java.io.Closeable

            @WorkerThread fun worker() { }

            @UiThread
            fun ui(l: List<String>, m: MutableMap<String, Int>, c: Closeable) {
                l.takeIf { worker(); it.isEmpty() }
                runCatching { worker() }
                c.use { worker() }
                requireNotNull(l) { worker(); "message" }
                buildList { worker(); add(1) }
                l.mapNotNull { worker(); it }
                l.firstOrNull { worker(); true }
                l.groupBy { worker(); it }
                l.sortedBy { worker(); it }
                m.getOrPut("k") { worker(); 0 }
            }
            """
              .trimIndent()
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/test.kt:10: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
            l.takeIf { worker(); it.isEmpty() }
              ~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~
        src/test/pkg/test.kt:11: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
            runCatching { worker() }
            ~~~~~~~~~~~~~~~~~~~~~~~~
        src/test/pkg/test.kt:12: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
            c.use { worker() }
              ~~~~~~~~~~~~~~~~
        src/test/pkg/test.kt:13: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
            requireNotNull(l) { worker(); "message" }
            ~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~
        src/test/pkg/test.kt:14: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
            buildList { worker(); add(1) }
            ~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~
        src/test/pkg/test.kt:15: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
            l.mapNotNull { worker(); it }
              ~~~~~~~~~~~~~~~~~~~~~~~~~~~
        src/test/pkg/test.kt:16: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
            l.firstOrNull { worker(); true }
              ~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~
        src/test/pkg/test.kt:17: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
            l.groupBy { worker(); it }
              ~~~~~~~~~~~~~~~~~~~~~~~~
        src/test/pkg/test.kt:18: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
            l.sortedBy { worker(); it }
              ~~~~~~~~~~~~~~~~~~~~~~~~~
        src/test/pkg/test.kt:19: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
            m.getOrPut("k") { worker(); 0 }
              ~~~~~~~~~~~~~~~~~~~~~~~~~~~~~
        10 errors
        """
          .trimIndent()
      )
  }

  fun testAnyThread() {
    lint()
      .files(
        java(
          "src/test/pkg/AnyThreadTest.java",
          "" +
            "package test.pkg;\n" +
            "\n" +
            "import androidx.annotation.AnyThread;\n" +
            "import androidx.annotation.UiThread;\n" +
            "import androidx.annotation.WorkerThread;\n" +
            "\n" +
            "@UiThread\n" +
            "class AnyThreadTest {\n" +
            "    @AnyThread\n" +
            "    static void threadSafe() {\n" +
            "        worker(); // ERROR\n" +
            "    }\n" +
            "    @WorkerThread\n" +
            "    static void worker() {\n" +
            "        threadSafe(); // OK\n" +
            "    }\n" +
            "}\n",
        ),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/AnyThreadTest.java:11: Error: Call must be from @WorkerThread, but context is allowing @AnyThread [ThreadConstraint]
                worker(); // ERROR
                ~~~~~~~~
        1 errors, 0 warnings
        """
          .trimIndent()
      )
  }

  fun testMultipleThreads() {
    // Ensure that when multiple threading annotations are specified
    // on methods, this is handled properly: calls can satisfy any one
    // threading annotation on the target, but if multiple threads are
    // found in the context, all of them must be valid for all targets
    lint()
      .files(
        java(
          "src/test/pkg/MultiThreadTest.java",
          "" +
            "package test.pkg;\n" +
            "\n" +
            "import androidx.annotation.BinderThread;\n" +
            "import androidx.annotation.UiThread;\n" +
            "import androidx.annotation.WorkerThread;\n" +
            "\n" +
            "class MultiThreadTest {\n" +
            "    @UiThread\n" +
            "    @WorkerThread\n" +
            "    private static void callee() {\n" +
            "    }\n" +
            "\n" +
            "    @WorkerThread\n" +
            "    private static void call1() {\n" +
            "        callee(); // OK - context is included in target\n" +
            "    }\n" +
            "\n" +
            "    @BinderThread\n" +
            "    @WorkerThread\n" +
            "    private static void call2() {\n" +
            "        callee(); // Not ok: thread could be binder thread, not supported by target\n" +
            "    }\n" +
            "\n" +
            "    // Same case as call2 but different order to make sure we don't just test the first one:\n" +
            "    @WorkerThread\n" +
            "    @BinderThread\n" +
            "    private static void call3() {\n" +
            "        callee(); // Not ok: thread could be binder thread, not supported by target\n" +
            "    }\n" +
            "}\n",
        ),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/MultiThreadTest.java:21: Error: Call must be from @{Main,Ui}Thread|@WorkerThread, but context is allowing @WorkerThread|@BinderThread [ThreadConstraint]
                callee(); // Not ok: thread could be binder thread, not supported by target
                ~~~~~~~~
        src/test/pkg/MultiThreadTest.java:28: Error: Call must be from @{Main,Ui}Thread|@WorkerThread, but context is allowing @WorkerThread|@BinderThread [ThreadConstraint]
                callee(); // Not ok: thread could be binder thread, not supported by target
                ~~~~~~~~
        2 errors, 0 warnings
        """
          .trimIndent()
      )
  }

  fun testMultipleThreadNonTrivialSubsumption() {
    lint()
      .files(
        java(
          "src/test/pkg/MultiThreadTest.java",
          "" +
            "package test.pkg;\n" +
            "\n" +
            "import androidx.annotation.BinderThread;\n" +
            "import androidx.annotation.UiThread;\n" +
            "import androidx.annotation.WorkerThread;\n" +
            "import androidx.annotation.MainThread;\n" +
            "\n" +
            "class MultiThreadTest {\n" +
            "    @UiThread\n" +
            "    @WorkerThread\n" +
            "    private static void callee() {\n" +
            "    }\n" +
            "\n" +
            "    @MainThread\n" +
            "    @WorkerThread\n" +
            "    private static void caller() {\n" +
            "        callee(); // OK - context is included in target\n" +
            "    }\n" +
            "}\n",
        ),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expectClean()
  }

  fun testStaticMethod() {
    // Regression test for
    //  https://code.google.com/p/android/issues/detail?id=175397
    lint()
      .files(
        java(
          "src/test/pkg/StaticMethods.java",
          "" +
            "package test.pkg;\n" +
            "\n" +
            "import android.content.Context;\n" +
            "import android.os.AsyncTask;\n" +
            "import androidx.annotation.WorkerThread;\n" +
            "import android.view.View;\n" +
            "\n" +
            "public class StaticMethods extends View {\n" +
            "    public StaticMethods(Context context) {\n" +
            "        super(context);\n" +
            "    }\n" +
            "\n" +
            "    class MyAsyncTask extends AsyncTask<Long, Void, Boolean> {\n" +
            "        @Override\n" +
            "        protected Boolean doInBackground(Long... sizes) {\n" +
            "            return workerThreadMethod();\n" +
            "        }\n" +
            "\n" +
            "        @Override\n" +
            "        protected void onPostExecute(Boolean isEnoughFree) {\n" +
            "        }\n" +
            "    }\n" +
            "\n" +
            "    // Static utility method which happens to be in a custom view,\n" +
            "    // but doesn't require UI thread.\n" +
            "    public static boolean workerThreadMethod() {\n" +
            "        return true;\n" +
            "    }\n" +
            "}",
        ),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expectClean()
  }

  fun testThreadingWithinLambdas() {
    // Regression test for https://code.google.com/p/android/issues/detail?id=223101
    lint()
      .files(
        java(
            // language=java
            """package test.pkg;

                import android.app.Activity;
                import android.os.Bundle;
                import androidx.annotation.WorkerThread;
                import androidx.annotation.UiThread;

                public class LambdaThreadTest extends Activity {
                    @WorkerThread
                    static void compute() {}

                    static void doInBackground(@WorkerThread Runnable r) {}
                    static void doInUiThread(@UiThread Runnable r) {}

                    @Override protected void onCreate(Bundle savedInstanceState) {
                        super.onCreate(savedInstanceState);

                        doInBackground(new Runnable() {
                            @Override public void run() {
                                compute();
                            }
                        });
                        doInBackground(() -> compute());
                        doInBackground(LambdaThreadTest::compute);

                        doInUiThread(new Runnable() {
                            @Override public void run() {
                                compute();
                            }
                        });
                        doInUiThread(() -> compute());
                        doInUiThread(LambdaThreadTest::compute);
                    }
                }
                """
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/LambdaThreadTest.java:26: Error: Call must be from @WorkerThread, but a super method is allowing @{Main,Ui}Thread [ThreadConstraint]
                                doInUiThread(new Runnable() {
                                             ^
        src/test/pkg/LambdaThreadTest.java:31: Error: Call must be from @WorkerThread, but a super method is allowing @{Main,Ui}Thread [ThreadConstraint]
                                doInUiThread(() -> compute());
                                                   ~~~~~~~~~
        src/test/pkg/LambdaThreadTest.java:32: Error: Call must be from @WorkerThread, but a super method is allowing @{Main,Ui}Thread [ThreadConstraint]
                                doInUiThread(LambdaThreadTest::compute);
                                             ~~~~~~~~~~~~~~~~~~~~~~~~~
        3 errors
        """
          .trimIndent()
      )
  }

  fun testThreadsInLambdas() {
    // Regression test for b/38069472
    lint()
      .files(
        LintDetectorTest.manifest().minSdk(1),
        java(
          "" +
            "package test.pkg;\n" +
            "\n" +
            "import androidx.annotation.MainThread;\n" +
            "import androidx.annotation.WorkerThread;\n" +
            "\n" +
            "import java.util.concurrent.Executor;\n" +
            "\n" +
            "public abstract class ApiCallInLambda<T> {\n" +
            "    Executor networkExecutor;\n" +
            "    @MainThread\n" +
            "    private void fetchFromNetwork(T data) {\n" +
            "        networkExecutor.execute(() -> {\n" +
            "            Call<T> call = createCall();\n" +
            "        });\n" +
            "    }\n" +
            "\n" +
            "    @WorkerThread\n" +
            "    protected abstract Call<T> createCall();\n" +
            "\n" +
            "    private static class Call<T> {\n" +
            "    }\n" +
            "}\n"
        ),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expectClean()
  }

  fun testWrongThread() {

    lint()
      .files(
        LintDetectorTest.java(
          "" +
            "package test.pkg;\n" +
            "import androidx.annotation.MainThread;\n" +
            "import androidx.annotation.UiThread;\n" +
            "import androidx.annotation.WorkerThread;\n" +
            "\n" +
            "public class X {\n" +
            "    public AsyncTask testTask() {\n" +
            "\n" +
            "        return new AsyncTask() {\n" +
            "            final CustomView view = new CustomView();\n" +
            "\n" +
            "            @Override\n" +
            "            protected void doInBackground(Object... params) {\n" +
            "                onPreExecute(); // ERROR\n" +
            "                view.paint(); // ERROR\n" +
            "                publishProgress(); // OK\n" +
            "            }\n" +
            "\n" +
            "            @Override\n" +
            "            protected void onPreExecute() {\n" +
            "                publishProgress(); // ERROR\n" +
            "                onProgressUpdate(); // OK\n" +
            "            }\n" +
            "        };\n" +
            "    }\n" +
            "\n" +
            "    @UiThread\n" +
            "    public static class View {\n" +
            "        public void paint() {\n" +
            "        }\n" +
            "    }\n" +
            "    @some.pkg.UnrelatedNameEndsWithThread\n" +
            "    public static void test1(View view) {\n" +
            "        view.paint();\n" +
            "    }\n" +
            "\n" +
            "    @UiThread\n" +
            "    public static void test2(View view) {\n" +
            "        test1(view);\n" +
            "    }\n" +
            "\n" +
            "    @UiThread\n" +
            "    public static void test3(View view) {\n" +
            "        TestClass.test4();\n" +
            "    }\n" +
            "\n" +
            "    @some.pkg.UnrelatedNameEndsWithThread\n" +
            "    public static class TestClass {\n" +
            "        public static void test4() {\n" +
            "        }\n" +
            "    }\n" +
            "\n" +
            "    public static class CustomView extends View {\n" +
            "    }\n" +
            "\n" +
            "    public static abstract class AsyncTask {\n" +
            "        @WorkerThread\n" +
            "        protected abstract void doInBackground(Object... params);\n" +
            "\n" +
            "        @MainThread\n" +
            "        protected void onPreExecute() {\n" +
            "        }\n" +
            "\n" +
            "        @MainThread\n" +
            "        protected void onProgressUpdate(Object... values) {\n" +
            "        }\n" +
            "\n" +
            "        @WorkerThread\n" +
            "        protected final void publishProgress(Object... values) {\n" +
            "        }\n" +
            "    }\n" +
            "}\n"
        ),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .allowCompilationErrors()
      .run()
      .expect(
        """
        src/test/pkg/X.java:14: Error: Call must be from @{Main,Ui}Thread, but super method AsyncTask.doInBackground(…) is allowing @WorkerThread [ThreadConstraint]
                        onPreExecute(); // ERROR
                        ~~~~~~~~~~~~~~
        src/test/pkg/X.java:15: Error: Call must be from @{Main,Ui}Thread, but super method AsyncTask.doInBackground(…) is allowing @WorkerThread [ThreadConstraint]
                        view.paint(); // ERROR
                             ~~~~~~~
        src/test/pkg/X.java:21: Error: Call must be from @WorkerThread, but super method AsyncTask.onPreExecute(…) is allowing @{Main,Ui}Thread [ThreadConstraint]
                        publishProgress(); // ERROR
                        ~~~~~~~~~~~~~~~~~
        3 errors
        """
          .trimIndent()
      )
  }

  /**
   * Test that the parent class annotations are not inherited by the static methods declared in a child class. In the example below,
   * android.view.View is annotated with the UiThread annotation. The test checks that workerThreadMethod does not inherit that annotation.
   */
  fun testStaticWrongThread() {

    lint()
      .files(
        LintDetectorTest.java(
          "" +
            "package test.pkg;\n" +
            "\n" +
            "import android.content.Context;\n" +
            "import android.os.AsyncTask;\n" +
            "import androidx.annotation.WorkerThread;\n" +
            "import android.view.View;\n" +
            "\n" +
            "public class X extends View {\n" +
            "    public X(Context context) {\n" +
            "        super(context);\n" +
            "    }\n" +
            "\n" +
            "    class MyAsyncTask extends AsyncTask<Long, Void, Boolean> {\n" +
            "        @Override\n" +
            "        protected Boolean doInBackground(Long... sizes) {\n" +
            "            return workedThreadMethod();\n" +
            "        }\n" +
            "\n" +
            "        @Override\n" +
            "        protected void onPostExecute(Boolean isEnoughFree) {\n" +
            "        }\n" +
            "    }\n" +
            "\n" +
            "    public static boolean workedThreadMethod() {\n" +
            "        return true;\n" +
            "    }\n" +
            "}"
        ),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expectClean()
  }

  fun testAnyThread2() {
    // Tests support for the @AnyThread annotation as well as fixing bugs
    // suppressing AndroidLintWrongThread and
    // 207313: Class-level threading annotations are not overridable
    // 207302: @WorkerThread cannot call View.post

    lint()
      .files(
        LintDetectorTest.java(
          "" +
            "package test.pkg;\n" +
            "\n" +
            "import androidx.annotation.BinderThread;\n" +
            "import androidx.annotation.MainThread;\n" +
            "import androidx.annotation.UiThread;\n" +
            "import androidx.annotation.WorkerThread;\n" +
            "\n" +
            "@SuppressWarnings({\"WeakerAccess\", \"unused\"})\n" +
            "public class X {\n" +
            "    @UiThread\n" +
            "    static class AnyThreadTest {\n" +
            "        //    @AnyThread\n" +
            "        void threadSafe() {\n" +
            "            worker(); // ERROR\n" +
            "        }\n" +
            "\n" +
            "        @WorkerThread\n" +
            "        void worker() {\n" +
            "            threadSafe(); // OK\n" +
            "        }\n" +
            "\n" +
            "        // Multi thread test\n" +
            "        @UiThread\n" +
            "        @WorkerThread\n" +
            "        private void callee() {\n" +
            "        }\n" +
            "\n" +
            "        @WorkerThread\n" +
            "        private void call1() {\n" +
            "            callee(); // OK - context is included in target\n" +
            "        }\n" +
            "\n" +
            "        @BinderThread\n" +
            "        @WorkerThread\n" +
            "        private void call2() {\n" +
            "            callee(); // Not ok: thread could be binder thread, not supported by target\n" +
            "        }\n" +
            "    }\n" +
            "\n" +
            "    public static AsyncTask testTask() {\n" +
            "\n" +
            "        return new AsyncTask() {\n" +
            "            final CustomView view = new CustomView();\n" +
            "\n" +
            "            @Override\n" +
            "            protected void doInBackground(Object... params) {\n" +
            "                onPreExecute(); // ERROR\n" +
            "                view.paint(); // ERROR\n" +
            "                publishProgress(); // OK\n" +
            "            }\n" +
            "\n" +
            "            @Override\n" +
            "            protected void onPreExecute() {\n" +
            "                publishProgress(); // ERROR\n" +
            "                onProgressUpdate(); // OK\n" +
            "            }\n" +
            "        };\n" +
            "    }\n" +
            "\n" +
            "    @UiThread\n" +
            "    public static class View {\n" +
            "        public void paint() {\n" +
            "        }\n" +
            "    }\n" +
            "\n" +
            "    public static class CustomView extends View {\n" +
            "        @Override public void paint() {\n" +
            "        }\n" +
            "    }\n" +
            "\n" +
            "    public abstract static class AsyncTask {\n" +
            "        @WorkerThread\n" +
            "        protected abstract void doInBackground(Object... params);\n" +
            "\n" +
            "        @MainThread\n" +
            "        protected void onPreExecute() {\n" +
            "        }\n" +
            "\n" +
            "        @MainThread\n" +
            "        protected void onProgressUpdate(Object... values) {\n" +
            "        }\n" +
            "\n" +
            "        @WorkerThread\n" +
            "        protected final void publishProgress(Object... values) {\n" +
            "        }\n" +
            "    }\n" +
            "}\n"
        ),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/X.java:14: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
                    worker(); // ERROR
                    ~~~~~~~~
        src/test/pkg/X.java:19: Error: Call must be from @{Main,Ui}Thread, but context is allowing @WorkerThread [ThreadConstraint]
                    threadSafe(); // OK
                    ~~~~~~~~~~~~
        src/test/pkg/X.java:36: Error: Call must be from @{Main,Ui}Thread|@WorkerThread, but context is allowing @WorkerThread|@BinderThread [ThreadConstraint]
                    callee(); // Not ok: thread could be binder thread, not supported by target
                    ~~~~~~~~
        src/test/pkg/X.java:47: Error: Call must be from @{Main,Ui}Thread, but super method AsyncTask.doInBackground(…) is allowing @WorkerThread [ThreadConstraint]
                        onPreExecute(); // ERROR
                        ~~~~~~~~~~~~~~
        src/test/pkg/X.java:54: Error: Call must be from @WorkerThread, but super method AsyncTask.onPreExecute(…) is allowing @{Main,Ui}Thread [ThreadConstraint]
                        publishProgress(); // ERROR
                        ~~~~~~~~~~~~~~~~~
        5 errors
        """
          .trimIndent()
      )
  }

  fun testMismatchedAnnotationPackages() {
    // Make sure we treat the old and new package annotations
    // as synonymous
    // Regression test for 74351531.
    lint()
      .files(
        java(
            """
                    package test.pkg;

                    @SuppressWarnings("ClassNameDiffersFromFileName")
                    public class X {
                        @androidx.annotation.WorkerThread
                        static class MyWorkerThreadCode {
                            static void method() {
                                MyOtherWorkerThreadCode.method();
                            }
                        }

                        @androidx.annotation.WorkerThread
                        public static class MyOtherWorkerThreadCode {
                            static void method() { }
                        }

                        @androidx.annotation.WorkerThread
                        static class MyWorkerThreadCode2 {
                            static void method() {
                                MyOtherWorkerThreadCode2.method();
                            }
                        }

                        @androidx.annotation.WorkerThread
                        public static class MyOtherWorkerThreadCode2 {
                            static void method() { }
                        }
                    }
                """
          )
          .indented(),
        java(
          """
                    package android.support.annotation;

                    import static java.lang.annotation.ElementType.METHOD;
                    import static java.lang.annotation.ElementType.CONSTRUCTOR;
                    import static java.lang.annotation.ElementType.TYPE;
                    import static java.lang.annotation.ElementType.PARAMETER;
                    import static java.lang.annotation.RetentionPolicy.CLASS;
                    import java.lang.annotation.Documented;
                    import java.lang.annotation.Retention;
                    import java.lang.annotation.Target;
                    @SuppressWarnings("ALL")
                    @Documented
                    @Retention(CLASS)
                    @Target({METHOD,CONSTRUCTOR,TYPE,PARAMETER})
                    public @interface WorkerThread {
                    }
                """
        ),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expectClean()
  }

  fun testAnyThread80002895() {
    // Regression test for
    // 80002895 : WrongThread doesn't support @AnyThread
    lint()
      .files(
        java(
          """
                package test.pkg;

                import android.os.Handler;
                import android.os.Looper;
                import androidx.annotation.AnyThread;
                import androidx.annotation.MainThread;
                import androidx.annotation.NonNull;
                import androidx.annotation.WorkerThread;

                import java.util.Collection;
                import java.util.LinkedList;

                @SuppressWarnings({"unused", "ClassNameDiffersFromFileName"})
                public class BackgroundSomething {
                    private final BackupListeners listeners = new BackupListeners();

                    @WorkerThread
                    private void someBackgroundThing() {
                        listeners.started();
                        // do stuff
                        listeners.finished();
                    }
                }

                @MainThread
                @SuppressWarnings("ClassNameDiffersFromFileName")
                interface BackupListener {
                    void started();

                    void finished();
                }

                @SuppressWarnings({"Convert2Lambda", "unused", "Anonymous2MethodRef", "ClassNameDiffersFromFileName"})
                @AnyThread
                class BackupListeners implements BackupListener {
                    private final Collection<BackupListener> listeners = new LinkedList<>();
                    private final Handler main = new Handler(Looper.getMainLooper());

                    public void add(@NonNull BackupListener listener) {
                        synchronized (listeners) {
                            listeners.add(listener);
                        }
                    }

                    public void remove(@NonNull BackupListener listener) {
                        synchronized (listeners) {
                            listeners.remove(listener);
                        }
                    }

                    @Override
                    public void started() {
                        synchronized (listeners) {
                            for (final BackupListener listener : listeners) {
                                main.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        listener.started();
                                    }
                                });
                            }
                        }
                    }

                    @Override
                    public void finished() {
                        synchronized (listeners) {
                            for (final BackupListener listener : listeners) {
                                main.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        listener.finished();
                                    }
                                });
                            }
                        }
                    }
                }
                """
        ),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expectClean()
  }

  /** Similar to [testAnyThread80002895], but respect explicit weaker type annotation */
  fun testAnyThread80002895_conservative() {
    lint()
      .files(
        java(
          """
                package test.pkg;

                import android.os.Handler;
                import android.os.Looper;
                import androidx.annotation.AnyThread;
                import androidx.annotation.MainThread;
                import androidx.annotation.NonNull;
                import androidx.annotation.WorkerThread;

                import java.util.Collection;
                import java.util.LinkedList;

                @SuppressWarnings({"unused", "ClassNameDiffersFromFileName"})
                public class BackgroundSomething {
                    private final BackupListener listeners = new BackupListeners();

                    @WorkerThread
                    private void someBackgroundThing() {
                        listeners.started();
                        // do stuff
                        listeners.finished();
                    }
                }

                @MainThread
                @SuppressWarnings("ClassNameDiffersFromFileName")
                interface BackupListener {
                    void started();

                    void finished();
                }

                @SuppressWarnings({"Convert2Lambda", "unused", "Anonymous2MethodRef", "ClassNameDiffersFromFileName"})
                @AnyThread
                class BackupListeners implements BackupListener {
                    private final Collection<BackupListener> listeners = new LinkedList<>();
                    private final Handler main = new Handler(Looper.getMainLooper());

                    public void add(@NonNull BackupListener listener) {
                        synchronized (listeners) {
                            listeners.add(listener);
                        }
                    }

                    public void remove(@NonNull BackupListener listener) {
                        synchronized (listeners) {
                            listeners.remove(listener);
                        }
                    }

                    @Override
                    public void started() {
                        synchronized (listeners) {
                            for (final BackupListener listener : listeners) {
                                main.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        listener.started();
                                    }
                                });
                            }
                        }
                    }

                    @Override
                    public void finished() {
                        synchronized (listeners) {
                            for (final BackupListener listener : listeners) {
                                main.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        listener.finished();
                                    }
                                });
                            }
                        }
                    }
                }
                """
        ),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/BackgroundSomething.java:20: Error: Call must be from @{Main,Ui}Thread, but context is allowing @WorkerThread [ThreadConstraint]
                                listeners.started();
                                          ~~~~~~~~~
        src/test/pkg/BackgroundSomething.java:22: Error: Call must be from @{Main,Ui}Thread, but context is allowing @WorkerThread [ThreadConstraint]
                                listeners.finished();
                                          ~~~~~~~~~~
        2 errors, 0 warnings
        """
          .trimIndent()
      )
  }

  /** Similar to [testAnyThread80002895], but sub-listener called outside of `Handler.post` */
  fun testAnyThread80002895_wrong() {
    lint()
      .files(
        java(
          """
                package test.pkg;

                import android.os.Handler;
                import android.os.Looper;
                import androidx.annotation.AnyThread;
                import androidx.annotation.MainThread;
                import androidx.annotation.NonNull;
                import androidx.annotation.WorkerThread;

                import java.util.Collection;
                import java.util.LinkedList;

                @SuppressWarnings({"unused", "ClassNameDiffersFromFileName"})
                public class BackgroundSomething {
                    private final BackupListeners listeners = new BackupListeners();

                    @WorkerThread
                    private void someBackgroundThing() {
                        listeners.started();
                        // do stuff
                        listeners.finished();
                    }
                }

                @MainThread
                @SuppressWarnings("ClassNameDiffersFromFileName")
                interface BackupListener {
                    void started();

                    void finished();
                }

                @SuppressWarnings({"Convert2Lambda", "unused", "Anonymous2MethodRef", "ClassNameDiffersFromFileName"})
                @AnyThread
                class BackupListeners implements BackupListener {
                    private final Collection<BackupListener> listeners = new LinkedList<>();
                    private final Handler main = new Handler(Looper.getMainLooper());

                    public void add(@NonNull BackupListener listener) {
                        synchronized (listeners) {
                            listeners.add(listener);
                        }
                    }

                    public void remove(@NonNull BackupListener listener) {
                        synchronized (listeners) {
                            listeners.remove(listener);
                        }
                    }

                    @Override
                    public void started() {
                        synchronized (listeners) {
                            for (final BackupListener listener : listeners) {
                                listener.started();
                            }
                        }
                    }

                    @Override
                    public void finished() {
                        synchronized (listeners) {
                            for (final BackupListener listener : listeners) {
                                listener.finished();
                            }
                        }
                    }
                }
                """
        ),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/BackgroundSomething.java:56: Error: Call must be from @{Main,Ui}Thread, but context is allowing @AnyThread [ThreadConstraint]
                                        listener.started();
                                                 ~~~~~~~~~
        src/test/pkg/BackgroundSomething.java:65: Error: Call must be from @{Main,Ui}Thread, but context is allowing @AnyThread [ThreadConstraint]
                                        listener.finished();
                                                 ~~~~~~~~~~
        2 errors, 0 warnings
        """
          .trimIndent()
      )
  }

  fun testAnonymousInnerClasses() {
    lint()
      .files(
        java(
            """
                package test.pkg;

                import androidx.annotation.UiThread;
                import androidx.annotation.WorkerThread;

                @SuppressWarnings({"unused", "ClassNameDiffersFromFileName", "Convert2Lambda", "Convert2MethodRef", "Anonymous2MethodRef"})
                public class ThreadNesting {
                    @WorkerThread
                    public void workerWithAnonymousClass() {
                        DispatchingFramework dispatcher = new DispatchingFramework();

                        return dispatcher.dispatch(new Runnable() {
                            @Override
                            public void run() {
                                ui();
                            }
                        });
                    }

                    @WorkerThread
                    public void workerWithLambdas() {
                        DispatchingFramework dispatcher = new DispatchingFramework();
                        return dispatcher.dispatch(() -> ui());
                    }

                    @WorkerThread
                    public void workerWithMethodReference() {
                        // Anonymous inner class
                        DispatchingFramework dispatcher = new DispatchingFramework();
                        return dispatcher.dispatch(this::ui);
                    }

                    @UiThread
                    public void ui() {
                    }

                    @SuppressWarnings("WeakerAccess")
                    public class DispatchingFramework {
                        public boolean dispatch(Runnable run) {
                            return true;
                        }
                    }
                }
                """
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expectClean()
  }

  fun testAnonymousInnerClasses2() {
    lint()
      .files(
        java(
            """
                package test.pkg;

                import android.annotation.SuppressLint;
                import android.app.Activity;
                import android.os.AsyncTask;
                import android.os.Bundle;
                import android.util.Pair;
                import android.view.View;
                import android.widget.Button;

                import java.util.List;

                import androidx.annotation.Nullable;

                @SuppressWarnings("ClassNameDiffersFromFileName")
                public class ThreadNesting2 extends Activity {
                    @Override
                    protected void onCreate(@Nullable Bundle savedInstanceState) {
                        super.onCreate(savedInstanceState);
                        Button shuffle = new Button(this);

                        shuffle.setOnClickListener(new View.OnClickListener() {
                            @SuppressLint("StaticFieldLeak")
                            @Override
                            public void onClick(View view) {
                                //noinspection unchecked
                                new AsyncTask<List<String>, Void, Pair<List<String>, Object>>() {

                                    @Override
                                    protected Pair<List<String>, Object> doInBackground(
                                            List<String>... lists) {
                                        return new Pair(null, null);
                                    }
                                }.execute();
                            }
                        });
                    }
                }
                """
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expectClean()
  }

  fun testExplicitAnnotationAcrossFiles() {
    // Sanity check for the batch mode counterpart of
    // [testExplicitAnnotationAcrossFiles_isolated], where all files are indexed
    lint()
      .files(CROSS_FILE_CALLER, CROSS_FILE_CALLEE, SUPPORT_ANNOTATIONS_JAR)
      .run()
      .expect(
        """
        src/test/pkg/Caller.kt:6: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
            w.doWork()
              ~~~~~~~~
        1 error
        """
          .trimIndent()
      )
  }

  fun testExplicitAnnotationAcrossFiles_isolated() {
    // Emulates the IDE's on-the-fly mode, where only the current file is analyzed:
    // calls to explicitly annotated methods declared in a *different* file must still be
    // checked (like `ThreadDetector` does), even though only the current file is indexed.
    lint()
      .files(CROSS_FILE_CALLER, CROSS_FILE_CALLEE, SUPPORT_ANNOTATIONS_JAR)
      .isolated("src/test/pkg/Caller.kt")
      .run()
      .expect(
        """
        src/test/pkg/Caller.kt:6: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
            w.doWork()
              ~~~~~~~~
        1 error
        """
          .trimIndent()
      )
  }

  fun testExplicitAnnotationAcrossFiles_isolated_classAndInherited() {
    // Like [testExplicitAnnotationAcrossFiles_isolated], but with the callee's constraint
    // coming from a class-level annotation and from an annotated super method, respectively
    lint()
      .files(
        kotlin(
            """
            package test.pkg
            import androidx.annotation.UiThread

            class Caller2 {
              @UiThread fun callFromUi(s: Store, w: WorkerImpl) {
                s.query()
                w.doWork()
              }
            }
            """
          )
          .indented(),
        kotlin(
            """
            package test.pkg
            import androidx.annotation.WorkerThread

            @WorkerThread
            class Store {
              fun query() { }
            }
            """
          )
          .indented(),
        kotlin(
            """
            package test.pkg
            import androidx.annotation.WorkerThread

            abstract class WorkerBase {
              @WorkerThread abstract fun doWork()
            }

            class WorkerImpl : WorkerBase() {
              override fun doWork() { }
            }
            """
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .isolated("src/test/pkg/Caller2.kt")
      .run()
      .expect(
        """
        src/test/pkg/Caller2.kt:6: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
            s.query()
              ~~~~~~~
        src/test/pkg/Caller2.kt:7: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
            w.doWork()
              ~~~~~~~~
        2 errors
        """
          .trimIndent()
      )
  }

  fun testLambdas() {
    lint()
      .files(
        java(
            """
                package test.pkg;

                import android.app.Activity;
                import android.os.AsyncTask;
                import android.os.Bundle;
                import android.util.Pair;
                import android.widget.Button;

                import java.util.List;

                @SuppressWarnings("ClassNameDiffersFromFileName")
                public class ThreadNesting2 extends Activity {
                    @Override
                    protected void onCreate(Bundle savedInstanceState) {
                        super.onCreate(savedInstanceState);
                        Button shuffle = new Button(this);

                        shuffle.setOnClickListener(view -> {
                            //noinspection unchecked
                            new AsyncTask<List<String>, Void, Pair<List<String>, Object>>() {
                                @Override
                                protected Pair<List<String>, Object> doInBackground(
                                        List<String>... lists) {
                                    return null;
                                }
                            }.execute();
                        });
                    }
                }
                """
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expectClean()
  }

  fun testFunctionalInterfacesJava() {
    lint()
      .files(
        java(
            """
                    package test.pkg;

                    import androidx.annotation.MainThread;
                    import androidx.annotation.WorkerThread;

                    public class Test {

                        interface Foo {
                            @WorkerThread
                            void foo();
                        }

                        @MainThread
                        void uiMethod() {}

                        void test(Foo foo) {}

                        void testLambda() {
                            test(() -> { uiMethod(); }); // ERROR
                        }

                        void testMethodRef() {
                            test(this::uiMethod); // ERROR
                        }
                    }
                """
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/Test.java:19: Error: Call must be from @{Main,Ui}Thread, but super method Foo.foo(…) is allowing @WorkerThread [ThreadConstraint]
                test(() -> { uiMethod(); }); // ERROR
                             ~~~~~~~~~~
        src/test/pkg/Test.java:23: Error: Call must be from @{Main,Ui}Thread, but super method Foo.foo(…) is allowing @WorkerThread [ThreadConstraint]
                test(this::uiMethod); // ERROR
                     ~~~~~~~~~~~~~~
        2 errors
        """
          .trimIndent()
      )
  }

  fun `test Java method references against known interface`() {
    lint()
      .files(
        java(
            """
            package test.pkg;

            import androidx.annotation.UiThread;
            import androidx.annotation.WorkerThread;

            class MethodRef {
              interface Callback {
                @UiThread void run();
              }

              @WorkerThread static void work() { }

              static Callback field;

              static Callback asReturn() {
                return MethodRef::work; // ERROR
              }

              static Callback asConditional(boolean b) {
                return b ? MethodRef::work : null; // ERROR
              }

              static void asAssignment() {
                field = MethodRef::work; // ERROR
              }

              static Callback asCast() {
                return (Callback) MethodRef::work; // ERROR
              }
            }
            """
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/MethodRef.java:16: Error: Call must be from @WorkerThread, but super method Callback.run(…) is allowing @{Main,Ui}Thread [ThreadConstraint]
            return MethodRef::work; // ERROR
                   ~~~~~~~~~~~~~~~
        src/test/pkg/MethodRef.java:20: Error: Call must be from @WorkerThread, but super method Callback.run(…) is allowing @{Main,Ui}Thread [ThreadConstraint]
            return b ? MethodRef::work : null; // ERROR
                       ~~~~~~~~~~~~~~~
        src/test/pkg/MethodRef.java:24: Error: Call must be from @WorkerThread, but super method Callback.run(…) is allowing @{Main,Ui}Thread [ThreadConstraint]
            field = MethodRef::work; // ERROR
                    ~~~~~~~~~~~~~~~
        src/test/pkg/MethodRef.java:28: Error: Call must be from @WorkerThread, but super method Callback.run(…) is allowing @{Main,Ui}Thread [ThreadConstraint]
            return (Callback) MethodRef::work; // ERROR
                              ~~~~~~~~~~~~~~~
        4 errors
        """
          .trimIndent()
      )
  }

  fun `test Kotlin SAM constructors applied to callable references`() {
    lint()
      .files(
        java(
            """
            package test.pkg;

            import androidx.annotation.UiThread;

            public interface JCallback {
              @UiThread void run();
            }
            """
          )
          .indented(),
        kotlin(
            """
            package test.pkg

            import androidx.annotation.UiThread
            import androidx.annotation.WorkerThread

            fun interface KCallback {
              @UiThread fun run()
            }

            @WorkerThread fun work() { }

            fun register(c: JCallback) { }

            fun javaSamReturn(): JCallback = JCallback(::work) // ERROR
            fun kotlinSamReturn(): KCallback = KCallback(::work) // ERROR
            fun javaSamArgument() = register(JCallback(::work)) // ERROR
            """
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/KCallback.kt:14: Error: Call must be from @WorkerThread, but super method JCallback.run(…) is allowing @{Main,Ui}Thread [ThreadConstraint]
        fun javaSamReturn(): JCallback = JCallback(::work) // ERROR
                                                   ~~~~~~
        src/test/pkg/KCallback.kt:15: Error: Call must be from @WorkerThread, but super method KCallback.run(…) is allowing @{Main,Ui}Thread [ThreadConstraint]
        fun kotlinSamReturn(): KCallback = KCallback(::work) // ERROR
                                                     ~~~~~~
        src/test/pkg/KCallback.kt:16: Error: Call must be from @WorkerThread, but super method JCallback.run(…) is allowing @{Main,Ui}Thread [ThreadConstraint]
        fun javaSamArgument() = register(JCallback(::work)) // ERROR
                                                   ~~~~~~
        3 errors
        """
          .trimIndent()
      )
  }

  fun `test functional arguments against their own interface`() {
    lint()
      .files(
        java(
            """
            package test.pkg;

            import androidx.annotation.UiThread;

            public interface JCallback {
              @UiThread void run();
            }
            """
          )
          .indented(),
        java(
            """
            package test.pkg;

            import androidx.annotation.WorkerThread;

            class Varargs {
              @WorkerThread static void work() { }

              static void runAll(JCallback... cs) { }

              static void methodRef() {
                runAll(Varargs::work); // ERROR
              }
            }
            """
          )
          .indented(),
        kotlin(
            """
            package test.pkg

            import androidx.annotation.WorkerThread

            @WorkerThread fun work() { }

            fun takeAny(a: Any) { }

            fun callableReference() = takeAny(JCallback(::work)) // ERROR
            fun lambda() = takeAny(JCallback { work() }) // ERROR
            """
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/Varargs.java:11: Error: Call must be from @WorkerThread, but super method JCallback.run(…) is allowing @{Main,Ui}Thread [ThreadConstraint]
            runAll(Varargs::work); // ERROR
                   ~~~~~~~~~~~~~
        src/test/pkg/test.kt:9: Error: Call must be from @WorkerThread, but super method JCallback.run(…) is allowing @{Main,Ui}Thread [ThreadConstraint]
        fun callableReference() = takeAny(JCallback(::work)) // ERROR
                                                    ~~~~~~
        src/test/pkg/test.kt:10: Error: Call must be from @WorkerThread, but super method JCallback.run(…) is allowing @{Main,Ui}Thread [ThreadConstraint]
        fun lambda() = takeAny(JCallback { work() }) // ERROR
                                           ~~~~~~
        3 errors
        """
          .trimIndent()
      )
  }

  fun testFunctionalInterfacesKotlin_indirect() {
    lint()
      .files(
        kotlin(
            """
                    package test.pkg

                    import androidx.annotation.MainThread
                    import androidx.annotation.WorkerThread

                    class Test {
                        fun interface Foo {
                            @WorkerThread
                            fun foo()
                        }

                        @MainThread
                        fun uiMethod() {}

                        fun indirectUiMethod() = uiMethod()

                        fun test(foo: Foo) {}

                        fun testLambda() {
                            test { indirectUiMethod() } // ERROR
                        }

                        fun testMethodRef() {
                            test(this::indirectUiMethod) // ERROR
                        }
                    }
                """
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/Test.kt:20: Error: Call must be from @{Main,Ui}Thread, but super method Foo.foo(…) is allowing @WorkerThread [ThreadConstraint]
                test { indirectUiMethod() } // ERROR
                       ~~~~~~~~~~~~~~~~~~
        src/test/pkg/Test.kt:24: Error: Call must be from @{Main,Ui}Thread, but super method Foo.foo(…) is allowing @WorkerThread [ThreadConstraint]
                test(this::indirectUiMethod) // ERROR
                     ~~~~~~~~~~~~~~~~~~~~~~
        2 errors
        """
          .trimIndent()
      )
  }

  /** Old tests from [WrongTheadInterproceduralDetectorTest] */
  fun testThreadingFromJava() {
    lint()
      .files(
        java(
            """
                    package test.pkg;

                    import androidx.annotation.UiThread;
                    import androidx.annotation.WorkerThread;

                    @SuppressWarnings({"UnnecessaryInterfaceModifier", "ClassNameDiffersFromFileName"})
                    @FunctionalInterface
                    public interface Runnable {
                      public abstract void run();
                    }

                    @SuppressWarnings({"Convert2MethodRef", "MethodMayBeStatic", "override", "ClassNameDiffersFromFileName", "InnerClassMayBeStatic"})
                    class Test {
                      @UiThread static void uiThreadStatic() { unannotatedStatic(); }
                      static void unannotatedStatic() { workerThreadStatic(); }
                      @WorkerThread static void workerThreadStatic() {}

                      @UiThread void uiThread() { unannotated(); }
                      void unannotated() { workerThread(); }
                      @WorkerThread void workerThread() {}

                      @UiThread void runUi() {}
                      void runIt(Runnable r) { r.run(); }
                      @WorkerThread void callRunIt() {
                        runIt(() -> runUi());
                      }

                      public static void main(String[] args) {
                        Test instance = new Test();
                        instance.uiThread();
                      }

                      interface It {
                        void run(Runnable r);
                      }

                      class A implements It {
                        @UiThread
                        public void run(Runnable r) { r.run(); }
                      }

                      class B implements It {
                        @WorkerThread
                        public void run(Runnable r) { r.run(); }
                      }

                      @UiThread
                      void a() {}

                      @WorkerThread
                      void b() {}

                      void runWithIt(It it, Runnable r) { it.run(r); }

                      void f() {
                        runWithIt(new A(), this::b);
                        runWithIt(new B(), this::a);
                      }

                      public static void invokeLater(@UiThread Runnable runnable) { /* place on queue to invoke on UiThread */ }

                      public static void invokeInBackground(@WorkerThread Runnable runnable) { /* place on queue to invoke on background thread */ }

                      @WorkerThread
                      void c() {}

                      @UiThread
                      void d() {}

                      void callInvokeLater() {
                        invokeLater(() -> c());
                        invokeLater(() -> d()); // Ok.
                      }

                      void callInvokeInBackground() {
                        invokeInBackground(() -> d());
                        invokeInBackground(() -> c()); // Ok.
                      }
                    }
                    """
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .allowSystemErrors(true)
      .run()
      .expect(
        """
        src/test/pkg/Runnable.java:14: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
          @UiThread static void uiThreadStatic() { unannotatedStatic(); }
                                                   ~~~~~~~~~~~~~~~~~~~
        src/test/pkg/Runnable.java:18: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
          @UiThread void uiThread() { unannotated(); }
                                      ~~~~~~~~~~~~~
        src/test/pkg/Runnable.java:25: Error: Call must be from @{Main,Ui}Thread, but context is allowing @WorkerThread [ThreadConstraint]
            runIt(() -> runUi());
            ~~~~~~~~~~~~~~~~~~~~
        src/test/pkg/Runnable.java:56: Error: Argument must allow calling run() from @{Main,Ui}Thread, but that call is requiring @WorkerThread [ThreadConstraint]
            runWithIt(new A(), this::b);
                               ~~~~~~~
        src/test/pkg/Runnable.java:57: Error: Argument must allow calling run() from @WorkerThread, but that call is requiring @{Main,Ui}Thread [ThreadConstraint]
            runWithIt(new B(), this::a);
                               ~~~~~~~
        src/test/pkg/Runnable.java:71: Error: Call must be from @WorkerThread, but a super method is allowing @{Main,Ui}Thread [ThreadConstraint]
            invokeLater(() -> c());
                              ~~~
        src/test/pkg/Runnable.java:76: Error: Call must be from @{Main,Ui}Thread, but a super method is allowing @WorkerThread [ThreadConstraint]
            invokeInBackground(() -> d());
                                     ~~~
        7 errors
        """
          .trimIndent()
      )
  }

  fun testThreadingFromKotlin() {
    lint()
      .files(
        kotlin(
            """
                    package test.pkg

                    import androidx.annotation.UiThread
                    import androidx.annotation.WorkerThread

                    @Suppress("MemberVisibilityCanBePrivate")
                    class Test {

                      @UiThread fun uiThread() { unannotated() }
                      fun unannotated() { workerThread() }
                      @WorkerThread fun workerThread() {}

                      @UiThread fun runUi() {}
                      fun runIt(r: () -> Unit) { r() }
                      @WorkerThread fun callRunIt() { runIt({ runUi() }) }


                      interface It { fun run(r: () -> Unit) }

                      inner class A : It {
                        @UiThread
                        override fun run(r: () -> Unit) { r() }
                      }

                      inner class B : It {
                        @WorkerThread
                        override fun run(r: () -> Unit) { r() }
                      }

                      @UiThread
                      fun a() {}

                      @WorkerThread
                      fun b() {}

                      fun runWithIt(it: It, r: () -> Unit) { it.run(r) }

                      fun f() {
                        runWithIt(A(), this::b)
                        runWithIt(B(), this::a)
                      }

                      @WorkerThread
                      fun c() {}

                      @UiThread
                      fun d() {}

                      fun callInvokeLater() {
                        invokeLater({ c() })
                        invokeLater({ d() }) // Ok.
                      }

                      fun callInvokeInBackground() {
                        invokeInBackground({ d() })
                        invokeInBackground({ c() }) // Ok.
                      }

                      companion object {
                        @UiThread fun uiThreadStatic() { unannotatedStatic() }

                        fun unannotatedStatic() { workerThreadStatic() }

                        @WorkerThread fun workerThreadStatic() {}

                        @JvmStatic fun main(args: Array<String>) {
                          val instance = Test()
                          instance.uiThread()
                        }

                        fun invokeLater(@UiThread runnable: () -> Unit) { /* place on queue to invoke on UiThread */ }

                        fun invokeInBackground(@WorkerThread runnable: () -> Unit) { /* place on queue to invoke on background thread */ }
                      }
                    }
                    """
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/Test.kt:9: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
          @UiThread fun uiThread() { unannotated() }
                                     ~~~~~~~~~~~~~
        src/test/pkg/Test.kt:15: Error: Call must be from @{Main,Ui}Thread, but context is allowing @WorkerThread [ThreadConstraint]
          @WorkerThread fun callRunIt() { runIt({ runUi() }) }
                                          ~~~~~~~~~~~~~~~~~~
        src/test/pkg/Test.kt:39: Error: Argument must run from @{Main,Ui}Thread, but is requiring @WorkerThread [ThreadConstraint]
            runWithIt(A(), this::b)
                           ~~~~~~~
        src/test/pkg/Test.kt:40: Error: Argument must run from @WorkerThread, but is requiring @{Main,Ui}Thread [ThreadConstraint]
            runWithIt(B(), this::a)
                           ~~~~~~~
        src/test/pkg/Test.kt:50: Error: Call must be from @WorkerThread, but a super method is allowing @{Main,Ui}Thread [ThreadConstraint]
            invokeLater({ c() })
                          ~~~
        src/test/pkg/Test.kt:55: Error: Call must be from @{Main,Ui}Thread, but a super method is allowing @WorkerThread [ThreadConstraint]
            invokeInBackground({ d() })
                                 ~~~
        src/test/pkg/Test.kt:60: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
            @UiThread fun uiThreadStatic() { unannotatedStatic() }
                                             ~~~~~~~~~~~~~~~~~~~
        7 errors
        """
          .trimIndent()
      )
  }

  fun testExtensionWithDefaultedParameterAndTrailingLambda() {
    lint()
      .files(
        kotlin(
            """
            package test.pkg
            import androidx.annotation.UiThread
            import androidx.annotation.WorkerThread

            @WorkerThread fun load(): Int = 0

            fun String.withRetries(retries: Int = 3, block: () -> Unit) = block()

            @UiThread fun render() {
              "x".withRetries { load() }
              "x".withRetries(retries = 5) { load() }
              "x".withRetries(block = { load() })
            }
            """
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/test.kt:10: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
          "x".withRetries { load() }
              ~~~~~~~~~~~~~~~~~~~~~~
        src/test/pkg/test.kt:11: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
          "x".withRetries(retries = 5) { load() }
              ~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~
        src/test/pkg/test.kt:12: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
          "x".withRetries(block = { load() })
              ~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~
        3 errors
        """
          .trimIndent()
      )
  }

  fun testJavaGetterAsKotlinProperty() {
    lint()
      .files(
        java(
            """
            package test.pkg;
            import androidx.annotation.WorkerThread;

            public class Store {
              @WorkerThread public String getLabel() { return ""; }
            }
            """
          )
          .indented(),
        kotlin(
            """
            package test.pkg
            import androidx.annotation.UiThread

            @UiThread fun render(store: Store): String = store.label
            """
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/test.kt:4: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
        @UiThread fun render(store: Store): String = store.label
                                                     ~~~~~~~~~~~
        1 errors, 0 warnings
        """
          .trimIndent()
      )
  }

  fun testJavaCallOfKotlinExtension() {
    lint()
      .files(
        kotlin(
            """
            @file:JvmName("RepositoryUtil")
            package test.pkg

            fun Repository.locales(): Set<String> = emptySet()
            """
          )
          .indented(),
        java(
            """
            package test.pkg;
            import androidx.annotation.WorkerThread;

            public interface Repository {
              @WorkerThread Repository getProjectResources();
            }
            """
          )
          .indented(),
        java(
            """
            package test.pkg;
            import androidx.annotation.UiThread;
            import static test.pkg.RepositoryUtil.locales;

            public class Menu {
              @UiThread public void update(Repository manager) {
                RepositoryUtil.locales(manager.getProjectResources());
              }
              @UiThread public void updateStaticImport(Repository manager) {
                locales(manager.getProjectResources());
              }
            }
            """
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/Menu.java:7: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
            RepositoryUtil.locales(manager.getProjectResources());
                                           ~~~~~~~~~~~~~~~~~~~~~
        src/test/pkg/Menu.java:10: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
            locales(manager.getProjectResources());
                            ~~~~~~~~~~~~~~~~~~~~~
        2 errors
        """
          .trimIndent()
      )
  }

  fun testSetterAsKotlinProperty() {
    lint()
      .files(
        java(
            """
            package test.pkg;
            import androidx.annotation.WorkerThread;

            public class Store {
              public String getLabel() { return ""; }
              @WorkerThread public void setLabel(String s) {}
            }
            """
          )
          .indented(),
        bytecode(
          "libs/box.jar",
          kotlin(
              """
              package test.lib
              import androidx.annotation.WorkerThread

              class Box {
                var value: Int = 0
                  @WorkerThread set
              }
              """
            )
            .indented(),
          0x1d233519,
          """
          META-INF/setter_box.kotlin_module:
          H4sIAAAAAAAC/2NgYGBmYGBgAmIWBihQYtBiAAAPGQqpGAAAAA==
          """,
          """
          test/lib/Box.class:
          H4sIAAAAAAAC/21RTW/TQBB9u3Zs101Tp4XSpnw1fKWVwG3FCSo+ioRkKbRS
          QQEpB7RprHab1Ja8myjHiAM/hBMHLkggJA4oypEfhZh1ogoKl5m3b9/b2Zn5
          +ev7DwD3scFQ1LHSYVe2wt104IIxBCeiL8KuSI7C/dZJfKhdWAzOjkykfsRg
          1dYbRRTg+LDhMtj6WCqGUv3Phx4yeEexbohuL84tEUOhPzmxqIg5lGbAMU8y
          dSaza9F6g6FaF0k7S2V7EIokSbXQMk3C12nWibNXx1ks2vS6u0O+u4/pP+V6
          J9VdmYQvYi3aQgu65ad9ixrkJtgmgMp2DKD++EAatEmovcXQHA0rPl/mPg9G
          Q597FgGPsp2To+HyaLjNN9muO/7g2B4PrIO1wK7wzcIT9834fWn8jnHPp7sS
          aSu25wRu1fa8YGb80Zk1JbaZqe7Td3WcvW2lA5olTeheR1PHz9I2NT5fl0m8
          1zttUYOi1SVmoZ4eim5DZNKcp+TqQS/R8jSOkr5UkqinZ+OhBfgv0152GD+X
          RroylTb+EWKL5m7nE+FmDYQswrRPijfpFJpZUS5sfIP32UwRtyg6OWnjNsXi
          RIAZ+JTLmM2Zv81fEHw6Zy7811zGAqmM+QFlbtQbq18RnC/t5O6liWLqNugC
          9cBwZ6pbzF21PN7AOuV9Yi9SvaUmrAiXIixHWEElwiouR7iCq00whWu43kRR
          0Z6wplBQcBTmcjyrDF9WWFBYVKj+BrN10Fk9AwAA
          """,
        ),
        kotlin(
            """
            package test.pkg
            import androidx.annotation.UiThread
            import test.lib.Box

            @UiThread fun update(store: Store, box: Box) {
              store.label = ""
              box.value = 1
            }
            """
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/test.kt:6: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
          store.label = ""
          ~~~~~~~~~~~~~~~~
        src/test/pkg/test.kt:7: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
          box.value = 1
          ~~~~~~~~~~~~~
        2 errors
        """
          .trimIndent()
      )
  }

  fun `test calls on a union of instantiations keep their type arguments paired`() {
    // `make` returns either pairing, and `self` dispatches on each. Mixing them up would let `Runner` run a `UiJob`.
    lint()
      .files(
        java(
            """
            package test.pkg;
            import androidx.annotation.UiThread;
            import androidx.annotation.WorkerThread;
            import java.util.function.Consumer;

            class Tasks {
              static class UiJob implements Runnable { @UiThread public void run() {} }
              static class BgJob implements Runnable { @WorkerThread public void run() {} }

              static class Runner<J extends Runnable> implements Consumer<J> { public void accept(J job) { job.run(); } }
              static class Dropper<J> implements Consumer<J> { public void accept(J job) {} }

              static class Task<H extends Consumer<J>, J> {
                H handler;
                J job;
                Task(H handler, J job) { this.handler = handler; this.job = job; }
                Task<H, J> self() { return this; }
                void go() { handler.accept(job); }
              }

              static Task<?, ?> make(boolean f) {
                return f ? new Task<>(new Runner<BgJob>(), new BgJob()) : new Task<>(new Dropper<UiJob>(), new UiJob());
              }

              @WorkerThread static void work(boolean f) { make(f).self().go(); }

              @UiThread static void ui(boolean f) { make(f).self().go(); }
            }
            """
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expect(
        """
        src/test/pkg/Tasks.java:27: Error: Call must be from @WorkerThread, but context is allowing @{Main,Ui}Thread [ThreadConstraint]
          @UiThread static void ui(boolean f) { make(f).self().go(); }
                                                               ~~~~
        1 errors, 0 warnings
        """
          .trimIndent()
      )
  }

  fun `test long chain of calls swapping type arguments`() {
    // Each `maybeSwap` may swap the type arguments. The analysis must not track every combination of them.
    val n = 30
    val classes = (0 until n).joinToString(" ") { "static final class V$it {}" }
    val steps = (0 until n).joinToString("") { ".put(new V$it()).maybeSwap(f)" }
    lint()
      .files(
        java(
            """
            package test.pkg;
            import androidx.annotation.UiThread;

            class Registry {
              $classes

              static class Pair<X, Y> {
                Pair<X, Y> put(X x) {
                  return this;
                }
                Pair<Y, X> swap() {
                  return new Pair<Y, X>();
                }
                Pair maybeSwap(boolean f) {
                  return f ? this : swap();
                }
              }

              @UiThread static Object chain(boolean f) {
                return new Pair<Object, Object>()$steps;
              }
            }
            """
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expectClean()
  }

  fun `test long chain of calls accumulating type arguments`() {
    // Each `put` joins a new value type into the builder's type argument. The analysis must not track every subset of them.
    val n = 40
    val valueClasses = (0 until n).joinToString(" ") { "static final class V$it extends Value {}" }
    val puts = (0 until n).joinToString("") { ".put(\"v$it\", new V$it())" }
    lint()
      .files(
        java(
            """
            package test.pkg;
            import androidx.annotation.UiThread;

            class Registry {
              static class Value {}
              $valueClasses

              static class Builder<K, V> {
                Builder<K, V> put(K key, V value) {
                  return this;
                }
              }

              @UiThread static Builder<String, Value> registry() {
                return new Builder<String, Value>()$puts;
              }
            }
            """
          )
          .indented(),
        SUPPORT_ANNOTATIONS_JAR,
      )
      .run()
      .expectClean()
  }
}

class AndroidThreadConstraintLatticeTest : ThreadConstraintLatticeTest<Thread>(threadLattice) {
  companion object {
    val threadLattice = ThreadConstraintDetector.ThreadConstraintLattice(Thread::class.java)
  }
}

private val CROSS_FILE_CALLER =
  LintDetectorTest.kotlin(
      """
      package test.pkg
      import androidx.annotation.UiThread

      class Caller {
        @UiThread fun callFromUi(w: Worker) {
          w.doWork()
        }
      }
      """
    )
    .indented()

private val CROSS_FILE_CALLEE =
  LintDetectorTest.kotlin(
      """
      package test.pkg
      import androidx.annotation.WorkerThread

      class Worker {
        @WorkerThread fun doWork() { }
      }
      """
    )
    .indented()

// Mirrors the class-level `@UiThread` on `android.view.View` in the SDK's external annotations (android-36 and up)
private val VIEW_UI_THREAD_ANNOTATIONS =
  LintDetectorTest.jar(
    "annotations.zip",
    LintDetectorTest.xml(
        "android/view/annotations.xml",
        """
        <root>
          <item name="android.view.View">
            <annotation name="androidx.annotation.UiThread"/>
          </item>
        </root>
        """,
      )
      .indented(),
  )
