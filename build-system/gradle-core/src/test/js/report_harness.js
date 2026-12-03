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

'use strict';

/**
 * Loads an HTML report of the Android Gradle plugin, with its real index.html and scripts, into a fresh
 * happy-dom Window, so that tests drive the code that ships.
 *
 * - The report scripts are classic scripts that share top-level const/let/class bindings across files:
 *   sourceviewscript.js uses CoverageReportApp from codecoveragescript.js, which in turn uses SourceViewApp
 *   once the page has loaded. A binding like that can only be declared once per realm, so every load gets
 *   a new Window, which is its own vm context, and each file runs in it as a vm.Script, like consecutive
 *   <script> tags in a browser.
 * - happy-dom itself runs <script> elements with window.eval(), which keeps the top-level const/let of each
 *   script to itself. So the harness removes the page's <script src> tags and evaluates those files.
 * - Under `bazel test` there is no network, and outside of it nothing should leak out: every request of the
 *   page is answered in memory, and anything unknown is a 404. happy-dom fetches a <script> that has no
 *   async or defer attribute synchronously, so both the sync and the async hooks are needed.
 */

const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const { BrowserErrorCaptureEnum, Window, VirtualConsoleLogLevelEnum } = require('happy-dom');

/**
 * The root of the workspace. Under `bazel test`, the runfiles tree mirrors it at $TEST_SRCDIR/$TEST_WORKSPACE,
 * as in TestUtils.getWorkspaceRoot(). Otherwise, the closest parent directory with a MODULE.bazel file.
 */
function workspaceRoot() {
  const { TEST_SRCDIR, TEST_WORKSPACE } = process.env;
  if (TEST_SRCDIR && TEST_WORKSPACE) {
    return path.join(TEST_SRCDIR, TEST_WORKSPACE);
  }
  for (let dir = process.cwd(); dir !== path.dirname(dir); dir = path.dirname(dir)) {
    if (fs.existsSync(path.join(dir, 'MODULE.bazel'))) {
      return dir;
    }
  }
  throw new Error('Run the tests with `bazel test`, or from inside the workspace');
}

/** The resources of gradle-core that contain the report renderers. */
const RENDERERS_DIR = path.join(
  workspaceRoot(),
  'tools/base/build-system/gradle-core/src/main/resources/com/android/build/gradle/internal',
);

const ORIGIN = 'https://report.test/';
const EXPECTED_ORIGIN = new URL(ORIGIN).origin;

const CONTENT_TYPES = { '.css': 'text/css', '.html': 'text/html', '.js': 'text/javascript' };

const SCRIPT_SRC_TAG = /<script\b[^>]*\bsrc=(?:"([^"]+)"|'([^']+)')[^>]*>\s*<\/script>/gi;

/**
 * Installs an in-memory History implementation for same-document navigation.
 *
 * happy-dom 18.0.1 does not update `history.state` or dispatch `popstate` when `history.go()`,
 * `back()`, or `forward()` traverses `pushState`/`replaceState` entries, which both HTML reports use
 * for in-page navigation.
 */
function installSameDocumentHistory(window) {
  const entries = [{ state: null, url: window.location.href }];
  let index = 0;
  const resolveUrl = url => {
    if (!url) {
      return window.location.href;
    }
    const resolved = new URL(String(url), window.location.href);
    if (resolved.origin !== EXPECTED_ORIGIN) {
      throw new window.DOMException(
        `Failed to execute 'pushState'/'replaceState' on 'History': cross-origin URL '${url}' is not allowed.`,
        'SecurityError',
      );
    }
    return resolved.href;
  };
  const setUrl = href => {
    if (href !== window.location.href) {
      window.happyDOM.setURL(href);
    }
  };
  const navigate = delta => {
    const steps = delta | 0;
    const next = index + steps;
    if (!steps || next < 0 || next >= entries.length) {
      return;
    }
    index = next;
    const entry = entries[index];
    setUrl(entry.url);
    const event = Object.assign(new window.Event('popstate'), { state: structuredClone(entry.state) });
    window.dispatchEvent(event);
  };
  Object.defineProperty(window, 'history', {
    configurable: true,
    value: {
      get length() {
        return entries.length;
      },
      get state() {
        return entries[index].state;
      },
      scrollRestoration: 'auto',
      pushState(state, _unused, url) {
        const href = resolveUrl(url);
        entries.splice(index + 1);
        entries.push({ state: structuredClone(state ?? null), url: href });
        index = entries.length - 1;
        setUrl(href);
      },
      replaceState(state, _unused, url) {
        const href = resolveUrl(url);
        entries[index] = { state: structuredClone(state ?? null), url: href };
        setUrl(href);
      },
      go: navigate,
      back() {
        navigate(-1);
      },
      forward() {
        navigate(1);
      },
    },
  });
}

/**
 * Loads a report.
 *
 * Reads `<script src>` tags from `index.html` in document order so removing, renaming, or reordering a script
 * tag in `index.html` is exercised directly by the tests.
 *
 * @param {object} options
 * @param {string} options.rendererDir Directory that contains index.html and the static files of the report.
 * @param {Object<string, string>} [options.generatedScripts] Generated data scripts (such as `data/report-data.js`)
 *     keyed by their `<script src>` path in `index.html`.
 * @param {function(string): (string|undefined)} [options.serve] Returns the content of a file that the page
 *     loads lazily, by its path relative to index.html, or undefined if it doesn't exist.
 */
async function loadReport({ rendererDir, generatedScripts = {}, serve = () => undefined }) {
  const requested = [];
  const respond = url => {
    const parsed = new URL(url, ORIGIN);
    if (parsed.origin !== EXPECTED_ORIGIN) {
      requested.push(parsed.href);
      return { status: 404, contentType: 'text/plain', body: '' };
    }
    const relativePath = parsed.pathname.slice(1);
    requested.push(relativePath);
    let body = serve(relativePath);
    if (body === undefined && relativePath.endsWith('.css') && fs.existsSync(path.join(rendererDir, relativePath))) {
      body = fs.readFileSync(path.join(rendererDir, relativePath), 'utf8');
    }
    const contentType = CONTENT_TYPES[path.extname(relativePath)] || 'text/plain';
    return body === undefined ? { status: 404, contentType, body: '' } : { status: 200, contentType, body };
  };

  const window = new Window({
    url: ORIGIN + 'index.html',
    settings: {
      // Let exceptions in DOMContentLoaded and event listeners propagate instead of being swallowed.
      errorCapture: BrowserErrorCaptureEnum.disabled,
      // Clamp long UI feedback timers (e.g., 1800ms "Copied!" reset) so settle() stays fast.
      timer: { maxTimeout: 10 },
      fetch: {
        interceptor: {
          async beforeAsyncRequest({ request, window: w }) {
            const { status, contentType, body } = respond(request.url);
            return new w.Response(body, { status, headers: { 'Content-Type': contentType } });
          },
          beforeSyncRequest({ request, window: w }) {
            const { status, contentType, body } = respond(request.url);
            return {
              status,
              statusText: status === 200 ? 'OK' : 'Not Found',
              ok: status === 200,
              url: request.url,
              redirected: false,
              headers: new w.Headers({ 'Content-Type': contentType }),
              body: Buffer.from(body),
            };
          },
        },
      },
    },
  });
  const run = (code, filename) => new vm.Script(code, { filename }).runInContext(window);
  try {
    // A happy-dom upgrade could change this (e.g. version 20 needs settings.enableJavaScriptEvaluation).
    if (!vm.isContext(window)) {
      throw new Error('The happy-dom Window is not a vm context');
    }
    installSameDocumentHistory(window);

    const html = fs.readFileSync(path.join(rendererDir, 'index.html'), 'utf8');
    const scriptSrcs = [];
    const strippedHtml = html.replace(SCRIPT_SRC_TAG, (_tag, doubleQuoted, singleQuoted) => {
      scriptSrcs.push(doubleQuoted ?? singleQuoted);
      return '';
    });
    for (const generated of Object.keys(generatedScripts)) {
      if (!scriptSrcs.includes(generated)) {
        throw new Error(`index.html does not load expected generated script: ${generated}`);
      }
    }

    window.document.write(strippedHtml);
    for (const src of scriptSrcs) {
      const code = Object.prototype.hasOwnProperty.call(generatedScripts, src)
        ? generatedScripts[src]
        : fs.readFileSync(path.join(rendererDir, src), 'utf8');
      run(code, src);
    }
    // document.write() has parsed the whole page already, so start the app like a browser would.
    window.document.dispatchEvent(new window.Event('DOMContentLoaded', { bubbles: true }));
    await window.happyDOM.waitUntilComplete();
  } catch (err) {
    await window.happyDOM.close();
    throw err;
  }

  return {
    window,
    document: window.document,
    /** Paths that the page requested, relative to index.html (or full URLs if cross-origin). */
    requested,
    /** Returns a top-level binding of the page's scripts, e.g. global('CoverageReportApp'). */
    global: name => run(name, `<test: ${name}>`),
    /** Returns what the page logged with console.warn() and console.error(). */
    consoleProblems: () =>
      window.happyDOM.virtualConsolePrinter
        .read()
        .filter(entry => entry.level >= VirtualConsoleLogLevelEnum.warn)
        .map(entry => entry.message.map(String).join(' ')),
    /** Lets pending timers, animation frames, promise jobs and fetches run. */
    settle: () => window.happyDOM.waitUntilComplete(),
    close: () => window.happyDOM.close(),
  };
}

const COVERAGE_RENDERER_DIR = path.join(RENDERERS_DIR, 'coverage/renderer');

/**
 * Loads the code coverage report.
 *
 * @param {object} options
 * @param {object} options.fullReport What data/report-data.js defines (a CoverageReport).
 * @param {Object<string, object>} [options.sourceFiles] What the sourcefiles/<path>.json.js files define (a
 *     SourceFileCoverageReport each), by path.
 */
function loadCoverageReport({ fullReport, sourceFiles = {} }) {
  return loadReport({
    rendererDir: COVERAGE_RENDERER_DIR,
    generatedScripts: {
      // The same text as CodeCoverageReportOrchestrator writes.
      'data/report-data.js': `const fullReport = ${JSON.stringify(fullReport)};`,
    },
    serve: relativePath => {
      const sourceFilePath = /^sourcefiles\/(.+)\.json\.js$/.exec(relativePath)?.[1];
      if (sourceFilePath === undefined || !Object.prototype.hasOwnProperty.call(sourceFiles, sourceFilePath)) {
        return undefined;
      }
      // The same text as SourceFileReportOrchestrator writes.
      return (
        'window.coverageData = window.coverageData || {};\n' +
        `window.coverageData[${JSON.stringify(sourceFilePath)}] = ${JSON.stringify(sourceFiles[sourceFilePath])};`
      );
    },
  });
}

const TEST_RENDERER_DIR = path.join(RENDERERS_DIR, 'test/report/renderer');

/**
 * Loads the HTML test report.
 *
 * @param {object} options
 * @param {object} options.testDataSource What data.js defines (the aggregated RootReport).
 * @param {Object<string, object>} [options.lazyDetails] What details/<id>.js files define, by detail ID.
 */
function loadTestReport({ testDataSource, lazyDetails = {} }) {
  return loadReport({
    rendererDir: TEST_RENDERER_DIR,
    generatedScripts: {
      // The same text as XMLReportAggregator writes.
      'data.js': `const TEST_DATA_SOURCE = ${JSON.stringify(testDataSource)};`,
    },
    serve: relativePath => {
      const encodedId = /^details\/([^/]+)\.js$/.exec(relativePath)?.[1];
      if (encodedId === undefined) {
        return undefined;
      }
      const detailId = decodeURIComponent(encodedId);
      if (!Object.prototype.hasOwnProperty.call(lazyDetails, detailId)) {
        return undefined;
      }
      // The same text as XMLReportAggregator writes.
      return (
        'window.__AGP_TEST_DETAILS = window.__AGP_TEST_DETAILS || {};\n' +
        `window.__AGP_TEST_DETAILS[${JSON.stringify(detailId)}] = ${JSON.stringify(lazyDetails[detailId])};`
      );
    },
  });
}

module.exports = { loadCoverageReport, loadReport, loadTestReport, workspaceRoot };
