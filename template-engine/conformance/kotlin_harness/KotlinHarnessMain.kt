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
package com.android.template.engine.conformance

import com.android.template.engine.DefaultTemplateMessageSink
import com.android.template.engine.DependencyInstaller
import com.android.template.engine.TemplateDefinition
import com.android.template.engine.TemplateEngineFactory
import com.android.template.engine.TemplateList
import com.android.template.engine.TemplateMessageSink
import com.android.template.engine.TemplateMessageSink.Severity
import com.android.template.engine.copyAndLoadAllFiles
import com.android.template.engine.copyAndLoadExtraFiles
import com.android.template.engine.copyAndLoadTemplateFiles
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.io.PrintWriter
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipInputStream

/**
 * Thin pass-through conformance harness wrapping Kotlin `tools.template-engine`.
 *
 * Supports:
 * - `--batch`: reads one JSON command per line from stdin, writes one JSON result per line to stdout.
 * - One-shot CLI: `list` and `process` subcommands.
 */
object KotlinHarnessMain {
  private val gson = Gson()

  @JvmStatic
  fun main(args: Array<String>) {
    // Capture raw stdout before redirecting System.out to System.err so stray prints never corrupt JSON output.
    val rawOut = PrintWriter(OutputStreamWriter(BufferedOutputStream(FileOutputStream(FileDescriptor.out)), StandardCharsets.UTF_8), true)
    val rawIn = BufferedReader(InputStreamReader(System.`in`, StandardCharsets.UTF_8))
    System.setOut(System.err)

    if (args.size == 1 && args[0] == "--batch") {
      while (true) {
        val line = rawIn.readLine() ?: break
        val trimmed = line.trim()
        if (trimmed.isEmpty()) continue
        val resp = handleJsonLine(trimmed)
        rawOut.println(gson.toJson(resp))
        rawOut.flush()
      }
      return
    }

    val resp =
      try {
        val cmd = parseCliArgs(args)
        if (cmd.has("op")) executeCommand(cmd) else cmd
      } catch (e: Exception) {
        errorJson("CLI error: ${e.javaClass.simpleName}: ${e.message}")
      }
    rawOut.println(gson.toJson(resp))
    rawOut.flush()
  }

  private fun handleJsonLine(line: String): JsonObject {
    return try {
      val cmd = JsonParser.parseString(line).asJsonObject
      executeCommand(cmd)
    } catch (e: Exception) {
      errorJson("Harness error: ${e.javaClass.simpleName}: ${e.message}")
    }
  }

  private fun executeCommand(cmd: JsonObject): JsonObject {
    val op = cmd.get("op")?.asString ?: return errorJson("Missing 'op'")
    return when (op) {
      "list" -> handleList(cmd)
      "process" -> handleProcess(cmd)
      else -> errorJson("Unknown op: $op")
    }
  }

  private class CapturingSink(severity: Severity) : DefaultTemplateMessageSink(severity) {
    override fun onMessage(entry: MessageEntry) {
      // Capture in memory only; never print to stdout.
    }
  }

  private fun buildFactory(cmd: JsonObject): TemplateEngineFactory {
    val filterTags = cmd.getAsJsonArray("filter_tags")?.map { it.asString }?.toSet()
    val filterShortNames = cmd.getAsJsonArray("filter_short_names")?.map { it.asString }?.toSet()
    if (filterTags == null && filterShortNames == null) {
      return TemplateEngineFactory.createDefault()
    }
    return TemplateEngineFactory.createDefault { def ->
      val tagsOk = filterTags == null || filterTags.any { it in def.metadata.tags }
      val nameOk = filterShortNames == null || def.shortName in filterShortNames
      tagsOk && nameOk
    }
  }

  private fun loadTemplates(cmd: JsonObject, factory: TemplateEngineFactory, sink: TemplateMessageSink): TemplateList {
    val zips = cmd.getAsJsonArray("zips")?.map { it.asString } ?: emptyList()
    val loadMode = cmd.get("load_mode")?.asString ?: "file"
    val builder = factory.createTemplateListBuilder(sink)
    for (zipStr in zips) {
      val zipPath = Path.of(zipStr)
      when (loadMode) {
        "file" -> builder.loadFromZipFile(zipPath)
        "stream" -> {
          val bytes = Files.readAllBytes(zipPath)
          ZipInputStream(ByteArrayInputStream(bytes)).use { zis -> builder.loadFromZipStream(zis) }
        }
        else -> throw IllegalArgumentException("Unknown load_mode: $loadMode")
      }
    }
    var list = builder.toTemplateList()
    when (cmd.get("copy_load")?.asString ?: "none") {
      "extra" -> list = list.copyAndLoadExtraFiles()
      "template" -> list = list.copyAndLoadTemplateFiles()
      "all" -> list = list.copyAndLoadAllFiles()
      "none" -> {}
      else -> throw IllegalArgumentException("Unknown copy_load: ${cmd.get("copy_load")?.asString}")
    }
    return list
  }

  private fun handleList(cmd: JsonObject): JsonObject {
    val severity = parseSeverity(cmd.get("severity")?.asString ?: "info")
    val sink = CapturingSink(severity)
    val factory = buildFactory(cmd)
    val readExtraFiles = cmd.get("read_extra_files")?.asBoolean ?: false
    return try {
      val list = loadTemplates(cmd, factory, sink)
      val templatesArr = JsonArray()
      for (t in list.templates) {
        templatesArr.add(serializeTemplate(t, readExtraFiles))
      }
      JsonObject().apply {
        addProperty("ok", true)
        addProperty("has_errors", sink.hasErrors())
        add("messages", serializeMessages(sink.messages))
        add("templates", templatesArr)
      }
    } catch (e: Exception) {
      JsonObject().apply {
        addProperty("ok", false)
        addProperty("has_errors", true)
        addProperty("error", "${e.javaClass.simpleName}: ${e.message}")
        add("messages", serializeMessages(sink.messages))
      }
    }
  }

  private fun handleProcess(cmd: JsonObject): JsonObject {
    val severity = parseSeverity(cmd.get("severity")?.asString ?: "info")
    val sink = CapturingSink(severity)
    val factory = buildFactory(cmd)
    val templateShortName = cmd.get("template")?.asString ?: return errorJson("Missing 'template'")
    val destStr = cmd.get("dest")?.asString ?: return errorJson("Missing 'dest'")
    val dryRun = cmd.get("dry_run")?.asBoolean ?: false
    val overwrite = cmd.get("overwrite")?.asBoolean ?: false
    val failSdkPkg = cmd.get("fail_sdk_install")?.takeIf { !it.isJsonNull }?.asString
    val predefined = parseStringMap(cmd.getAsJsonObject("predefined"))
    val explicitArgs = parseStringMap(cmd.getAsJsonObject("args"))

    val installedPackages = mutableListOf<String>()
    val installer =
      object : DependencyInstaller {
        override fun installAndroidSdkPackage(packagePath: String) {
          installedPackages.add(packagePath)
          if (failSdkPkg != null && (failSdkPkg == "*" || failSdkPkg == packagePath)) {
            throw IOException("Simulated SDK install failure for $packagePath")
          }
        }
      }

    return try {
      val list = loadTemplates(cmd, factory, sink)
      val template =
        list.templates.firstOrNull { it.shortName == templateShortName }
          ?: return JsonObject().apply {
            addProperty("ok", false)
            addProperty("has_errors", true)
            addProperty("error", "Template not found: $templateShortName")
            add("messages", serializeMessages(sink.messages))
            add("installed_sdk_packages", JsonArray())
          }

      val destPath = Path.of(destStr)
      val engine =
        if (dryRun) {
          factory.createDryRunEngine(sink, destinationPathProvider = { destPath }, overwriteExistingFiles = overwrite)
        } else {
          factory.createDefaultEngine(sink, installer, destinationPathProvider = { destPath }, overwriteExistingFiles = overwrite)
        }
      engine.processTemplate(template, predefinedArguments = predefined, explicitArguments = explicitArgs)

      val pkgsArr = JsonArray()
      installedPackages.forEach { pkgsArr.add(it) }
      JsonObject().apply {
        addProperty("ok", true)
        addProperty("has_errors", sink.hasErrors())
        add("messages", serializeMessages(sink.messages))
        add("installed_sdk_packages", pkgsArr)
      }
    } catch (e: Exception) {
      val pkgsArr = JsonArray()
      installedPackages.forEach { pkgsArr.add(it) }
      JsonObject().apply {
        addProperty("ok", false)
        addProperty("has_errors", true)
        addProperty("error", "${e.javaClass.simpleName}: ${e.message}")
        add("messages", serializeMessages(sink.messages))
        add("installed_sdk_packages", pkgsArr)
      }
    }
  }

  private fun serializeTemplate(t: TemplateDefinition, readExtraFiles: Boolean): JsonObject {
    val obj = JsonObject()
    obj.addProperty("name", t.name)
    obj.addProperty("short_name", t.shortName)
    val tagsArr = JsonArray()
    t.metadata.tags.forEach { tagsArr.add(it) }
    obj.add("tags", tagsArr)
    obj.addProperty("schema_version", t.metadata.schemaVersion.toString())
    obj.addProperty("source_location", t.metadata.sourceLocation.toString())

    val argsArr = JsonArray()
    for (arg in t.metadata.arguments) {
      argsArr.add(
        JsonObject().apply {
          addProperty("id", arg.id)
          addProperty("default_value", arg.defaultValue)
          addProperty("source_location", arg.sourceLocation.toString())
        }
      )
    }
    obj.add("arguments", argsArr)

    val depsArr = JsonArray()
    for (dep in t.metadata.dependencies) {
      depsArr.add(
        JsonObject().apply {
          addProperty("sdk_package", dep.sdkPackage)
          addProperty("source_location", dep.sourceLocation.toString())
        }
      )
    }
    obj.add("dependencies", depsArr)

    val filesArr = JsonArray()
    t.files.forEach { filesArr.add(it.relativePath) }
    obj.add("files", filesArr)

    val extraArr = JsonArray()
    t.extraFiles.forEach { extraArr.add(it.relativePath) }
    obj.add("extra_files", extraArr)

    if (readExtraFiles && t.extraFiles.isNotEmpty()) {
      val hexObj = JsonObject()
      t.loader.withLoader { loader ->
        for (entry in t.extraFiles) {
          val loaded = loader.loadFile(entry)
          hexObj.addProperty(entry.relativePath, toHex(loaded.content))
        }
      }
      obj.add("extra_file_hex", hexObj)
    }
    return obj
  }

  private fun serializeMessages(messages: List<DefaultTemplateMessageSink.MessageEntry>): JsonArray {
    val arr = JsonArray()
    for (m in messages) {
      arr.add(
        JsonObject().apply {
          addProperty("severity", m.severity.name.uppercase())
          addProperty("message", m.message)
        }
      )
    }
    return arr
  }

  private fun parseSeverity(s: String): Severity =
    when (s.lowercase()) {
      "debug" -> Severity.Debug
      "verbose" -> Severity.Verbose
      "info" -> Severity.Info
      "warn" -> Severity.Warn
      "error" -> Severity.Error
      else -> throw IllegalArgumentException("Unknown severity: $s")
    }

  private fun parseStringMap(obj: JsonObject?): Map<String, String> {
    if (obj == null) return emptyMap()
    val map = LinkedHashMap<String, String>()
    for ((k, v) in obj.entrySet()) {
      map[k] = v.asString
    }
    return map
  }

  private fun toHex(bytes: ByteArray): String {
    val sb = StringBuilder(bytes.size * 2)
    for (b in bytes) {
      val v = b.toInt() and 0xFF
      sb.append("0123456789abcdef"[v ushr 4])
      sb.append("0123456789abcdef"[v and 0x0F])
    }
    return sb.toString()
  }

  private fun errorJson(message: String): JsonObject =
    JsonObject().apply {
      addProperty("ok", false)
      addProperty("has_errors", true)
      addProperty("error", message)
      add("messages", JsonArray())
    }

  private fun parseCliArgs(args: Array<String>): JsonObject {
    if (args.isEmpty()) return errorJson("Expected subcommand: list | process | --batch")
    val obj = JsonObject()
    obj.addProperty("op", args[0])
    val zips = JsonArray()
    val predefined = JsonObject()
    val explicit = JsonObject()
    var i = 1
    while (i < args.size) {
      when (args[i]) {
        "--zip" -> {
          zips.add(args[++i])
        }
        "--load-mode" -> obj.addProperty("load_mode", args[++i])
        "--severity" -> obj.addProperty("severity", args[++i])
        "--template" -> obj.addProperty("template", args[++i])
        "--dest" -> obj.addProperty("dest", args[++i])
        "--dry-run" -> obj.addProperty("dry_run", true)
        "--overwrite" -> obj.addProperty("overwrite", true)
        "--fail-sdk-install" -> obj.addProperty("fail_sdk_install", args[++i])
        "--predefined" -> {
          val kv = args[++i].split("=", limit = 2)
          predefined.addProperty(kv[0], kv.getOrElse(1) { "" })
        }
        "--arg" -> {
          val kv = args[++i].split("=", limit = 2)
          explicit.addProperty(kv[0], kv.getOrElse(1) { "" })
        }
        else -> throw IllegalArgumentException("Unknown CLI flag: ${args[i]}")
      }
      i++
    }
    obj.add("zips", zips)
    obj.add("predefined", predefined)
    obj.add("args", explicit)
    return obj
  }
}
