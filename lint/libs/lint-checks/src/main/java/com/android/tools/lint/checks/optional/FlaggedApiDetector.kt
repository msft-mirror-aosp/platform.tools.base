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

import com.android.SdkConstants.ATTR_VALUE
import com.android.sdklib.SdkVersionInfo.CUR_DEVELOPMENT
import com.android.support.AndroidxName
import com.android.tools.lint.checks.ApiLookup
import com.android.tools.lint.checks.BuiltinIssueRegistry
import com.android.tools.lint.checks.TypedefDetector
import com.android.tools.lint.client.api.JavaEvaluator
import com.android.tools.lint.client.api.LintBaseline.Companion.stringsEquivalent
import com.android.tools.lint.detector.api.AnnotationInfo
import com.android.tools.lint.detector.api.AnnotationUsageInfo
import com.android.tools.lint.detector.api.AnnotationUsageType
import com.android.tools.lint.detector.api.ApiConstraint
import com.android.tools.lint.detector.api.Category
import com.android.tools.lint.detector.api.ConstantEvaluator
import com.android.tools.lint.detector.api.Detector
import com.android.tools.lint.detector.api.Implementation
import com.android.tools.lint.detector.api.Incident
import com.android.tools.lint.detector.api.Issue
import com.android.tools.lint.detector.api.JavaContext
import com.android.tools.lint.detector.api.Scope
import com.android.tools.lint.detector.api.Severity
import com.android.tools.lint.detector.api.SourceCodeScanner
import com.android.tools.lint.detector.api.UastLintUtils.Companion.getAnnotationStringValue
import com.android.tools.lint.detector.api.UastLintUtils.Companion.getAnnotationStringValues
import com.android.tools.lint.detector.api.getInternalMethodName
import com.android.tools.lint.detector.api.getMethodName
import com.android.tools.lint.detector.api.isUnconditionalReturn
import com.android.utils.SdkUtils.constantNameToCamelCase
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiClassType
import com.intellij.psi.PsiCompiledElement
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiField
import com.intellij.psi.PsiMember
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiModifierListOwner
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiVariable
import org.jetbrains.uast.UAnnotated
import org.jetbrains.uast.UAnnotation
import org.jetbrains.uast.UBlockExpression
import org.jetbrains.uast.UCallExpression
import org.jetbrains.uast.UClass
import org.jetbrains.uast.UClassLiteralExpression
import org.jetbrains.uast.UElement
import org.jetbrains.uast.UExpression
import org.jetbrains.uast.UFile
import org.jetbrains.uast.UIfExpression
import org.jetbrains.uast.ULiteralExpression
import org.jetbrains.uast.UMethod
import org.jetbrains.uast.UParenthesizedExpression
import org.jetbrains.uast.UPolyadicExpression
import org.jetbrains.uast.UReferenceExpression
import org.jetbrains.uast.UUnaryExpression
import org.jetbrains.uast.UastBinaryOperator
import org.jetbrains.uast.UastFacade
import org.jetbrains.uast.UastPrefixOperator
import org.jetbrains.uast.getParentOfType
import org.jetbrains.uast.skipParenthesizedExprDown
import org.jetbrains.uast.tryResolve
import org.jetbrains.uast.util.isArrayInitializer

/**
 * Enforced flag checking in the Android platform; see go/android-flagged-apis.
 *
 * NOTE: This lint check is not part of the standard distribution via [BuiltinIssueRegistry]; it's part of [AospIssueRegistry] which can
 * conditionally be enabled.
 */
class FlaggedApiDetector : Detector(), SourceCodeScanner {
  companion object Issues {
    private val IMPLEMENTATION = Implementation(FlaggedApiDetector::class.java, Scope.JAVA_FILE_SCOPE)

    /** Accessing flagged api without check. */
    @JvmField
    val ISSUE =
      Issue.create(
        id = "FlaggedApi",
        explanation =
          """
          This lint check looks for accesses of APIs marked with `@FlaggedApi(X)` or \
          `@RequiresFlag(X)` without a guarding `if (Flags.X)` check. Calling a method \
          annotated with `@ChecksFlag(X)` also counts as a check. \
          See go/android-flagged-apis.
          """,
        briefDescription = "FlaggedApi access without check",
        category = Category.CORRECTNESS,
        priority = 6,
        severity = Severity.ERROR,
        androidSpecific = true,
        implementation = IMPLEMENTATION,
      )

    /** Specifying flag as a raw string literal instead of a constant. */
    @JvmField
    val FLAG_AS_RAW_STRING =
      Issue.create(
        id = "FlagAsRawString",
        explanation =
          """
          This lint check looks for `@FlaggedApi` or `@RequiresFlag` annotations \
          that specify raw string literals instead of flag constants. Raw string literals \
          are discouraged and not enforced.
          """,
        briefDescription = "Flag specified as raw string literal",
        category = Category.CORRECTNESS,
        priority = 6,
        severity = Severity.ERROR,
        androidSpecific = true,
        implementation = IMPLEMENTATION,
      )

    private val FLAGGED_API_ANNOTATION = AndroidxName("android.annotation.FlaggedApi", "androidx.annotation.FlaggedApi")
    private val REQUIRES_FLAG_ANNOTATION = AndroidxName("android.annotation.RequiresFlag", "androidx.annotation.RequiresFlag")
    private val CHECKS_FLAG_ANNOTATION = AndroidxName("android.annotation.ChecksFlag", "androidx.annotation.ChecksFlag")
    private const val ENABLE_FLAGS_ANNOTATION = "android.platform.test.annotations.EnableFlags"
    private const val REQUIRES_FLAGS_ENABLED_ANNOTATION = "android.platform.test.annotations.RequiresFlagsEnabled"

    private fun isFlagAnnotation(qualifiedName: String?): Boolean {
      return FLAGGED_API_ANNOTATION.isEquals(qualifiedName) || REQUIRES_FLAG_ANNOTATION.isEquals(qualifiedName)
    }

    private fun isEnclosingFlagGuardAnnotation(qualifiedName: String?): Boolean {
      return isFlagAnnotation(qualifiedName) ||
        qualifiedName == ENABLE_FLAGS_ANNOTATION ||
        qualifiedName == REQUIRES_FLAGS_ENABLED_ANNOTATION
    }

    /** Is the given [resolved] class/method/field annotated with a `@FlaggedApi` or `@RequiresFlag` annotation? */
    fun isAlreadyAnnotated(evaluator: JavaEvaluator, resolved: PsiElement?): Boolean {
      if (resolved !is PsiModifierListOwner) return false
      val typeClass = (resolved as? PsiVariable)?.let { (it.type.deepComponentType as? PsiClassType)?.resolve() }
      if (typeClass != null && isAlreadyAnnotated(evaluator, typeClass)) {
        return true
      }
      val containingClass = (resolved as? PsiMember)?.containingClass
      // Check both the annotation on the member itself and its surrounding class.
      return listOfNotNull(resolved, containingClass).any { owner ->
        evaluator.getAnnotations(owner).any { isFlagAnnotation(it.qualifiedName) }
      }
    }

    // Legacy messages emitted when Flags was absent from the classpath used the last package
    // segment (or empty string for leading-dot descriptors) before '.' instead of "Flags".
    private val LEGACY_FLAG_CLASS_REGEX = Regex("""(if \(|@RequiresFlag\()(?:[a-z0-9_][a-zA-Z0-9_]*)?\.""")
  }

  override fun applicableAnnotations(): List<String> {
    return listOf(
      FLAGGED_API_ANNOTATION.oldName(),
      FLAGGED_API_ANNOTATION.newName(),
      REQUIRES_FLAG_ANNOTATION.oldName(),
      REQUIRES_FLAG_ANNOTATION.newName(),
    )
  }

  override fun isApplicableAnnotationUsage(type: AnnotationUsageType): Boolean {
    return when (type) {
      AnnotationUsageType.METHOD_CALL,
      AnnotationUsageType.METHOD_REFERENCE,
      AnnotationUsageType.FIELD_REFERENCE,
      AnnotationUsageType.CLASS_REFERENCE,
      AnnotationUsageType.ANNOTATION_REFERENCE,
      AnnotationUsageType.EXTENDS,
      AnnotationUsageType.DEFINITION -> true
      else -> false
    }
  }

  override fun inheritAnnotation(annotation: String): Boolean {
    return false
  }

  override fun sameMessage(issue: Issue, new: String, old: String): Boolean {
    if (issue !== ISSUE && issue !== FLAG_AS_RAW_STRING) return super.sameMessage(issue, new, old)
    if (new == old) return true
    val normalizedNew = new.replace("FlaggedApi", "RequiresFlag")
    val normalizedOld =
      old.replace("FlaggedApi", "RequiresFlag").let {
        if (issue === ISSUE) it.replace(LEGACY_FLAG_CLASS_REGEX, "$1Flags.") else it
      }
    return stringsEquivalent(normalizedNew, normalizedOld)
  }

  override fun visitAnnotationUsage(
    context: JavaContext,
    element: UElement,
    annotationInfo: AnnotationInfo,
    usageInfo: AnnotationUsageInfo,
  ) {
    val qualifiedName = annotationInfo.qualifiedName ?: return
    val annotation = annotationInfo.annotation
    if (usageInfo.type == AnnotationUsageType.DEFINITION) {
      checkFlagApiDeclaration(annotation, context, usageInfo, qualifiedName)
      return
    }
    // 2. Usage checks (ONLY for @RequiresFlag)
    if (REQUIRES_FLAG_ANNOTATION.isEquals(qualifiedName)) {
      checkFlagApiUsage(context, element, annotationInfo, usageInfo)
    }
  }

  private fun checkFlagApiUsage(context: JavaContext, element: UElement, annotationInfo: AnnotationInfo, usageInfo: AnnotationUsageInfo) {
    val annotation = annotationInfo.annotation
    val compiled = usageInfo.referenced is PsiCompiledElement
    val evaluator = context.evaluator

    val flagString = getFlagString(annotation)
    val flags =
      if (compiled) {
        flagString?.let { getFlaggedApiFromString(evaluator, it) }
      } else {
        getFlagFieldsFromSource(evaluator, annotation, flagString)
      }

    val flagClass = flags?.flag1?.containingClass
    val flagClass2 = flags?.flag2?.containingClass
    val flagName = flags?.flag1?.name ?: flagString?.substringAfterLast(".")?.takeIf { it.isNotEmpty() } ?: return
    val flagMethodName = getFlagMethodName(flagName)

    if (isAlreadyAnnotated(evaluator, element, flagString, flags)) {
      return
    }

    val isFlagCheckMethod = { method: PsiMethod ->
      (flagClass != null && isFlagMethod(method, flagClass, flagClass2, flagMethodName)) ||
        isAnnotatedWithChecksFlag(evaluator, method, flagString, flags)
    }
    if (isFlagChecked(element, isFlagCheckMethod)) {
      return
    }

    // Make sure the API hasn't already been finalized; once it is, it will already be
    // checked by ApiDetector, and we don't want duplicate warnings.
    if (isFinalized(context, element, annotationInfo.annotated)) {
      return
    }

    val flagClassName =
      flagClass?.name
        ?: flagString?.substringBeforeLast(".", "")?.substringAfterLast(".")?.takeIf { it.isNotEmpty() && it[0].isUpperCase() }
        ?: "Flags"
    reportError(context, element, flagClassName, flagName, flagMethodName)
  }

  private fun isFinalized(context: JavaContext, reference: UElement, annotated: PsiElement?): Boolean {
    val apiDatabase = ApiLookup.getOrNull(context.client, context.project.buildTarget) ?: return false

    val element = reference.tryResolve() ?: annotated ?: return false
    when (element) {
      is PsiClass -> {
        val qualifiedName = element.qualifiedName ?: return false
        return apiDatabase.getClassVersions(qualifiedName).isFinalized()
      }
      is PsiMember -> {
        val cls = element.containingClass ?: return false
        val qualifiedName = cls.qualifiedName ?: return false
        if (element is PsiField) {
          return apiDatabase.getFieldVersions(qualifiedName, element.name).isFinalized()
        } else if (element is PsiMethod) {
          val desc = context.evaluator.getMethodDescription(element, false, false)
          if (desc != null) {
            val internalName = getInternalMethodName(element)
            return apiDatabase.getMethodVersions(qualifiedName, internalName, desc).isFinalized()
          }
        } // PsiClass is also a PsiMember
      }
    }

    return false
  }

  private fun ApiConstraint.isFinalized(): Boolean {
    // ApiLookup returns UNKNOWN for symbols absent from api-versions.xml (e.g. developer helpers),
    // whose fromInclusive() is -1 (!= CUR_DEVELOPMENT).
    return this !== ApiConstraint.UNKNOWN && getConstraints().any { it.fromInclusive() != CUR_DEVELOPMENT }
  }

  private fun getFlagMethodName(flagName: String): String = constantNameToCamelCase(flagName.removePrefix("FLAG_"))

  private fun checkFlagApiDeclaration(
    annotation: UAnnotation,
    context: JavaContext,
    usageInfo: AnnotationUsageInfo,
    qualifiedName: String,
  ) {
    val expression = annotation.attributeValues.firstOrNull()?.expression
    if (expression is ULiteralExpression) {
      val flagString = ConstantEvaluator.evaluateString(context, expression, false)
      if (usageInfo.type == AnnotationUsageType.DEFINITION) {
        val label = qualifiedName.substringAfterLast('.')
        if (flagString != null && flagString.indexOf('.') == -1) {
          context.report(ISSUE, expression, context.getLocation(expression), "Invalid @$label descriptor; should be `package.name`")
        } else {
          val incident =
            Incident(
              FLAG_AS_RAW_STRING,
              expression,
              context.getLocation(expression),
              "@$label should specify an actual flag constant; " + "raw strings are discouraged",
            )
          context.report(incident)
        }
      }
    }
  }

  private fun reportError(context: JavaContext, element: UElement, flagClassName: String, flagName: String, flagMethodName: String) {
    val referenced = element.tryResolve()
    val description =
      when {
        referenced is PsiMethod -> "Method `${referenced.name}()`"
        element is UCallExpression -> "Method `${getMethodName(element)}()`"
        referenced is PsiField -> "Field `${referenced.name}`"
        referenced is PsiClass -> "Class `${referenced.name}`"
        element is UClassLiteralExpression -> "Class `${element.expression?.sourcePsi?.text}`"
        referenced is PsiNamedElement -> "Reference `${referenced.name}`"
        else -> "This"
      }
    val name = element.getParentOfType<UMethod>()?.name ?: "?"
    val message =
      "$description is a flagged API and should be inside an `if (${flagClassName}.$flagMethodName())` check " +
        "(or annotate the surrounding method `$name` with `@RequiresFlag(${flagClassName}.$flagName) to transfer requirement to caller`)"
    context.report(ISSUE, element, context.getLocation(element), message)
  }

  /**
   * Represents one or two flag fields; this is primarily a result object from the [getFlagFieldsFromSource] and [getFlaggedApiFromString]
   * methods which need to return a pair of flags.
   */
  private class OneOrTwoFlagFields(val flag1: PsiField, val flag2: PsiField?) {
    operator fun component1(): PsiField = flag1

    operator fun component2(): PsiField? = flag2

    /** Is the given [flag] one of these flag fields? */
    operator fun contains(flag: PsiField): Boolean = flag1.isEquivalentTo(flag) || flag2 != null && flag2.isEquivalentTo(flag)
  }

  /** Given a flag annotation in source or bytecode, returns its constant flag string value, or null if absent or empty. */
  private fun getFlagString(annotation: UAnnotation): String? {
    return getAnnotationStringValue(annotation, ATTR_VALUE)?.takeIf { it.isNotEmpty() }
  }

  /** Returns whether [annotation] names the same non-empty flag as [flagString] (or [flags] when no constant initializer is available). */
  private fun matchesFlag(
    evaluator: JavaEvaluator,
    annotation: UAnnotation,
    flagString: String?,
    flags: OneOrTwoFlagFields?,
  ): Boolean {
    if (flagString == null && flags == null) return false
    if (annotation.javaPsi is PsiCompiledElement) {
      val annotationFlagStrings = getAnnotationStringValues(annotation, ATTR_VALUE) ?: return false
      return annotationFlagStrings.any { annotationFlag ->
        if (annotationFlag.isEmpty()) return@any false
        if (flagString != null) {
          annotationFlag == flagString
        } else {
          val (flag1, flag2) = getFlaggedApiFromString(evaluator, annotationFlag) ?: return@any false
          flag1 in flags!! || flag2 != null && flag2 in flags
        }
      }
    }
    return getFlagExpressions(annotation).any { expression ->
      val rawExprFlagString = ConstantEvaluator.evaluateString(null, expression, false)
      if (rawExprFlagString == "") return@any false
      if (flagString != null && rawExprFlagString != null) {
        rawExprFlagString == flagString
      } else if (flags != null) {
        val (flag1, flag2) = getFlagFieldsFromExpression(evaluator, expression, rawExprFlagString) ?: return@any false
        flag1 in flags || flag2 != null && flag2 in flags
      } else {
        false
      }
    }
  }

  /** Returns the flag expression(s) specified in [annotation]'s `value` attribute. */
  private fun getFlagExpressions(annotation: UAnnotation): List<UExpression> {
    val expression =
      (annotation.findDeclaredAttributeValue(ATTR_VALUE) ?: annotation.attributeValues.firstOrNull()?.expression)
        ?.skipParenthesizedExprDown() ?: return emptyList()
    return if (expression.isArrayInitializer()) {
      (expression as UCallExpression).valueArguments
    } else {
      listOf(expression)
    }
  }

  /** Given a `@FlaggedApi` or `@RequiresFlag` annotation in source, returns the resolved flag fields if available. */
  private fun getFlagFieldsFromSource(evaluator: JavaEvaluator, annotation: UAnnotation, flagString: String?): OneOrTwoFlagFields? {
    val expression = annotation.findDeclaredAttributeValue(ATTR_VALUE) ?: return flagString?.let { getFlaggedApiFromString(evaluator, it) }
    return getFlagFieldsFromExpression(evaluator, expression, flagString)
  }

  /** Given a flag constant or string literal expression, returns the resolved flag field(s). */
  private fun getFlagFieldsFromExpression(
    evaluator: JavaEvaluator,
    expression: UExpression,
    flagString: String?,
  ): OneOrTwoFlagFields? {
    val flag = expression.skipParenthesizedExprDown().tryResolve() as? PsiField
    if (flag == null) {
      return flagString?.let { getFlaggedApiFromString(evaluator, it) }
    }
    val name = flag.containingClass?.qualifiedName
    if (name != null) {
      val fieldName = flag.name
      val packageName = name.substringBeforeLast(".")
      if (name.endsWith(".Flags")) {
        return OneOrTwoFlagFields(flag, findFlagField(evaluator, packageName, "ExportedFlags", fieldName))
      }
      if (name.endsWith(".ExportedFlags")) {
        return OneOrTwoFlagFields(flag, findFlagField(evaluator, packageName, "Flags", fieldName))
      }
    }
    return flagString?.let { getFlaggedApiFromString(evaluator, it) } ?: OneOrTwoFlagFields(flag, null)
  }

  private fun getFlaggedApiFromString(evaluator: JavaEvaluator, flag: String): OneOrTwoFlagFields? {
    val separator = flag.lastIndexOf('.')
    if (separator != -1) {
      val packageName = flag.substring(0, separator)
      val fieldName = "FLAG_" + flag.substring(separator + 1).uppercase()
      val primary = findFlagField(evaluator, packageName, "Flags", fieldName)
      val secondary = findFlagField(evaluator, packageName, "ExportedFlags", fieldName)
      if (primary != null) {
        return OneOrTwoFlagFields(primary, secondary)
      } else if (secondary != null) {
        return OneOrTwoFlagFields(secondary, null)
      }
    }

    return null
  }

  private fun findFlagField(evaluator: JavaEvaluator, packageName: String, className: String, fieldName: String): PsiField? {
    return evaluator.findClass("$packageName.$className")?.findFieldByName(fieldName, true)
  }

  /** Is the given [element] within a code block already annotated with the same flag as [flagString] / [flags]. */
  private fun isAlreadyAnnotated(
    evaluator: JavaEvaluator,
    element: UElement?,
    flagString: String?,
    flags: OneOrTwoFlagFields?,
  ): Boolean {
    var current = element
    while (current != null) {
      if (current is UAnnotated) {
        //noinspection AndroidLintExternalAnnotations
        for (annotation in current.uAnnotations) {
          if (!isEnclosingFlagGuardAnnotation(annotation.qualifiedName)) continue
          if (matchesFlag(evaluator, annotation, flagString, flags)) {
            return true
          }
        }
        if (current is UClass && current.uAnnotations.none { it.qualifiedName == REQUIRES_FLAGS_ENABLED_ANNOTATION }) {
          val inherited = findInheritedRequiresFlagsEnabled(evaluator, current.javaPsi)
          if (inherited != null && matchesFlag(evaluator, inherited, flagString, flags)) {
            return true
          }
        }
      }
      if (current is UAnnotation) {
        if (TypedefDetector.isTypeDef(current.qualifiedName)) {
          return true
        }
      } else if (current is UFile) {
        // Also consult any package annotations
        val pkg = evaluator.getPackage(current.javaPsi ?: current.sourcePsi)
        if (pkg != null) {
          for (psiAnnotation in pkg.annotations) {
            val annotation = UastFacade.convertElement(psiAnnotation, null) as? UAnnotation ?: continue
            if (!isFlagAnnotation(annotation.qualifiedName)) continue
            if (matchesFlag(evaluator, annotation, flagString, flags)) {
              return true
            }
          }
        }

        break
      }
      current = current.uastParent
    }

    return false
  }

  /**
   * Returns the nearest `@RequiresFlagsEnabled` annotation inherited from a superclass of [psiClass], matching Java `@Inherited` semantics
   * (superclasses only, shadowed by the closest declaring class).
   */
  private fun findInheritedRequiresFlagsEnabled(evaluator: JavaEvaluator, psiClass: PsiClass): UAnnotation? {
    val visited = HashSet<PsiClass>()
    var superClass = psiClass.superClass
    while (superClass != null && visited.add(superClass)) {
      evaluator.getAnnotation(superClass, REQUIRES_FLAGS_ENABLED_ANNOTATION)?.let {
        return it
      }
      superClass = superClass.superClass
    }
    return null
  }

  /**
   * Is the given [element] inside a flag check (where [isFlagCheckMethod] tells whether calling a method checks the flag), or after an
   * early return of the flag not being set?
   */
  private fun isFlagChecked(element: UElement, isFlagCheckMethod: (PsiMethod) -> Boolean): Boolean {
    var curr = element.uastParent ?: return false

    var prev = element
    while (curr !is UFile) {
      if (curr is UIfExpression) {
        val condition = curr.condition
        if (prev !== condition) {
          val fromThen = prev == curr.thenExpression
          if (fromThen) {
            if (isFlagExpression(condition, isFlagCheckMethod)) {
              return true
            }
          } else {
            // Handle "if (!Flags.X) else <CALL>"
            val op = condition.skipParenthesizedExprDown()
            if (
              op is UUnaryExpression && op.operator == UastPrefixOperator.LOGICAL_NOT && isFlagExpression(op.operand, isFlagCheckMethod)
            ) {
              return true
            } else if (
              op is UPolyadicExpression &&
                op.operator == UastBinaryOperator.LOGICAL_OR &&
                (op.operands.any {
                  val nested = it.skipParenthesizedExprDown()
                  nested is UUnaryExpression &&
                    nested.operator == UastPrefixOperator.LOGICAL_NOT &&
                    isFlagExpression(nested.operand, isFlagCheckMethod)
                })
            ) {
              return true
            }
          }
        }
      } else if (curr is UPolyadicExpression && curr.operator == UastBinaryOperator.LOGICAL_AND) {
        for (operand in curr.operands) {
          if (operand === prev) {
            break
          } else if (isFlagExpression(operand, isFlagCheckMethod)) {
            return true
          }
        }
      } else if (curr is UMethod) {
        // See if there's an early return. We *only* handle a very simple canonical format here;
        // must be first statement in method.
        val body = curr.uastBody
        if (body is UBlockExpression && body.expressions.size > 1) {
          val first = body.expressions[0]
          if (first is UIfExpression) {
            val condition = first.condition.skipParenthesizedExprDown()
            if (
              condition is UUnaryExpression &&
                condition.operator == UastPrefixOperator.LOGICAL_NOT &&
                isFlagExpression(condition.operand, isFlagCheckMethod)
            ) {
              // It's a flag check; make sure we just return
              val then = first.thenExpression?.skipParenthesizedExprDown()
              if (then != null && then.isUnconditionalReturn()) {
                return true
              }
            }
          }
        }
      }

      prev = curr
      curr = curr.uastParent ?: break
    }

    return false
  }

  /**
   * Is the given [element] a flag expression (e.g. "Flags.set()"), where [isFlagCheckMethod] tells whether calling a method checks the
   * flag?
   */
  private fun isFlagExpression(element: UElement, isFlagCheckMethod: (PsiMethod) -> Boolean): Boolean {
    if (element is UReferenceExpression || element is UCallExpression) {
      val resolved = element.tryResolve()
      if (resolved is PsiMethod) {
        if (isFlagCheckMethod(resolved)) {
          return true
        }
      } else if (resolved is PsiField) {
        // Arguably we should look for final fields here, but on the other hand
        // there may be cases where it's initialized later, so it's a bit like
        // Kotlin's "lateinit". Treat them all as constant.
        val initializer = UastFacade.getInitializerBody(resolved)
        if (initializer != null) {
          return isFlagExpression(initializer, isFlagCheckMethod)
        }
      }
    } else if (element is UParenthesizedExpression) {
      return isFlagExpression(element.expression, isFlagCheckMethod)
    } else if (element is UPolyadicExpression) {
      if (element.operator == UastBinaryOperator.LOGICAL_AND) {
        for (operand in element.operands) {
          if (isFlagExpression(operand, isFlagCheckMethod)) {
            return true
          }
        }
      }
    }
    return false
  }

  /** Is the given [method] the flag checking method [flagMethodName] of [flagClass1] or [flagClass2] (e.g. "Flags.set()") ? */
  private fun isFlagMethod(method: PsiMethod, flagClass1: PsiClass, flagClass2: PsiClass?, flagMethodName: String): Boolean {
    if (method.name != flagMethodName) {
      return false
    }
    val cls = method.containingClass
    return flagClass1.isEquivalentTo(cls) || flagClass2 != null && flagClass2.isEquivalentTo(cls)
  }

  /** Is the given [method] (or an overridden method in its hierarchy) annotated with `@ChecksFlag` for the given flag? */
  private fun isAnnotatedWithChecksFlag(
    evaluator: JavaEvaluator,
    method: PsiMethod,
    flagString: String?,
    flags: OneOrTwoFlagFields?,
  ): Boolean {
    val annotation =
      evaluator.getAnnotationInHierarchy(method, CHECKS_FLAG_ANNOTATION.oldName(), CHECKS_FLAG_ANNOTATION.newName()) ?: return false
    return matchesFlag(evaluator, annotation, flagString, flags)
  }
}
