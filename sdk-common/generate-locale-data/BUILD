load("@rules_java//java:defs.bzl", "java_binary", "java_library", "java_test")

java_library(
    name = "generate_locale_data_lib",
    srcs = glob(["src/main/java/**/*.java"]),
    resources = glob(
        ["src/main/resources/**"],
        allow_empty = True,
    ),
    deps = [
        "@maven//:com.google.guava.guava",
        "@maven//:com.ibm.icu.icu4j",
    ],
)

java_binary(
    name = "generate_locale_data",
    jvm_flags = ["-ea"],
    main_class = "com.android.ide.common.generate.locale.LocaleTableGenerator",
    runtime_deps = [":generate_locale_data_lib"],
)

java_test(
    name = "generate_locale_data_test",
    srcs = ["src/test/java/com/android/ide/common/generate/locale/LocaleTableGeneratorTest.java"],
    test_class = "com.android.ide.common.generate.locale.LocaleTableGeneratorTest",
    deps = [
        ":generate_locale_data_lib",
        "@maven//:com.google.guava.guava",
        "@maven//:junit.junit",
    ],
)
