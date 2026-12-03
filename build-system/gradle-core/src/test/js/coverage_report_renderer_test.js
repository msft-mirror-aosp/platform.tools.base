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

const test = require('node:test');
const assert = require('node:assert/strict');
const { loadCoverageReport } = require('./report_harness');

// Fixtures in the shape of CoverageReportModel.kt and SourceFileReportModel.kt.

function coverage(variant, covered, total, branchCovered = 0, branchTotal = 0) {
  const info = (c, t) => ({ percent: t > 0 ? Math.floor((c * 100) / t) : null, covered: c, total: t });
  return { name: variant, instruction: info(covered, total), branch: info(branchCovered, branchTotal) };
}

const aggregated = (...variantCoverages) => [{ name: 'Aggregated', variantCoverages }];

const MAIN_ACTIVITY_PATH = 'com_example_app_MainActivity';

function mainActivity(name = 'MainActivity') {
  return {
    name,
    packageName: 'com.example.app',
    sourceFileName: `${name}.kt`,
    testSuiteCoverages: aggregated(coverage('debug', 8, 10, 1, 2)),
    variantSourceFilePaths: [{ variantName: 'debug', path: MAIN_ACTIVITY_PATH }],
    methods: [{ name: 'onCreate', variantLineNumbers: [{ variantName: 'debug', lineNumber: 2 }] }],
  };
}

function fullReport({ packageName = 'com.example.app', classes = [mainActivity()] } = {}) {
  return {
    name: 'MyApplication',
    timeStamp: 'Dec 2, 2026, 3:00 PM',
    modules: [
      {
        name: ':app',
        testSuiteCoverages: aggregated(coverage('debug', 8, 10, 1, 2)),
        packages: [
          {
            name: packageName,
            moduleName: ':app',
            testSuiteCoverages: aggregated(coverage('debug', 8, 10, 1, 2)),
            classes,
          },
        ],
      },
      { name: ':empty', testSuiteCoverages: aggregated(coverage('debug', 0, 0)), packages: [] },
    ],
    testSuiteCoverages: aggregated(coverage('debug', 8, 10, 1, 2)),
    numberOfTestsSuites: 1,
    numberOfModules: 2,
    numberOfPackages: 1,
    numberOfClasses: classes.length,
  };
}

function lineCoverage(covered) {
  return [
    {
      variantName: 'debug',
      testSuiteCoverages: [{ testSuiteName: 'Aggregated', variantCoverage: coverage('debug', covered, 1) }],
    },
  ];
}

const MAIN_ACTIVITY_SOURCE = {
  variantCoverageSummary: lineCoverage(1),
  linesCoverages: [
    { lineNumber: 1, lineText: 'class MainActivity : Activity() {', variantCoverageDetails: lineCoverage(1) },
    { lineNumber: 2, lineText: '  override fun onCreate() = showGreeting()', variantCoverageDetails: lineCoverage(0) },
    { lineNumber: 3, lineText: '}', variantCoverageDetails: lineCoverage(1) },
  ],
};

const tableRows = report => [...report.document.querySelectorAll('#coverage-data tr')];
const rowFor = (report, name) => tableRows(report).find(row => row.textContent.includes(name));

async function groupByClasses(report) {
  report.document.querySelector('#group-by-dropdown [data-value="classes"]').click();
  await report.settle();
}

/** Runs a test body with a freshly loaded report, and closes it afterwards. */
async function withReport(options, body) {
  const report = await loadCoverageReport(options);
  try {
    await body(report);
  } finally {
    await report.close();
  }
}

test('lists one row per module', () =>
  withReport({ fullReport: fullReport() }, report => {
    assert.equal(tableRows(report).length, 2);
    assert.match(rowFor(report, ':app').textContent, /80%/);
    assert.deepEqual(report.consoleProblems(), []);
  }));

test('shows -- rather than 0% for a module without instructions', () =>
  withReport({ fullReport: fullReport() }, report => {
    const text = rowFor(report, ':empty').textContent;
    assert.match(text, /--/);
    assert.doesNotMatch(text, /\b0%/);
  }));

test('loads every report into its own realm, where the scripts share their top-level bindings', () =>
  // A second load into the same realm would fail with "Identifier 'fullReport' has already been declared".
  withReport({ fullReport: fullReport() }, first =>
    withReport({ fullReport: fullReport() }, second => {
      // Declared by sourceviewscript.js and used by codecoveragescript.js, and the other way around.
      assert.equal(first.global('typeof SourceViewApp'), 'object');
      assert.equal(first.global('typeof CoverageReportApp'), 'object');
      // Top-level const bindings aren't properties of the window.
      assert.equal(first.window.CoverageReportApp, undefined);
      assert.notEqual(first.global('CoverageReportApp'), second.global('CoverageReportApp'));
    }),
  ));

test('rejects cross-origin requests even when the path matches a local file', () =>
  withReport({ fullReport: fullReport() }, async report => {
    const external = await report.window.fetch('https://example.com/css/style.css');
    assert.equal(external.status, 404);
    const local = await report.window.fetch('https://report.test/css/style.css');
    assert.equal(local.status, 200);
  }));

test('opens the source of a class, which it loads lazily', () =>
  withReport(
    { fullReport: fullReport(), sourceFiles: { [MAIN_ACTIVITY_PATH]: MAIN_ACTIVITY_SOURCE } },
    async report => {
      await groupByClasses(report);
      report.document.querySelector('#coverage-data .class-link[data-class-name="MainActivity"]').click();
      await report.settle();

      const { document } = report;
      assert.ok(report.requested.includes(`sourcefiles/${MAIN_ACTIVITY_PATH}.json.js`));
      assert.equal(document.getElementById('source-view').classList.contains('hidden-view'), false);
      assert.equal(document.getElementById('report-view').classList.contains('hidden-view'), true);
      assert.match(document.title, /^Source: MainActivity/);
      assert.match(document.getElementById('source-view').textContent, /showGreeting\(\)/);
      assert.equal(document.getElementById('source-load-error'), null);
      assert.deepEqual(report.consoleProblems(), []);
    },
  ));

test('explains that the source of a class is missing', () =>
  withReport({ fullReport: fullReport(), sourceFiles: {} }, async report => {
    await groupByClasses(report);
    report.document.querySelector('#coverage-data .class-link[data-class-name="MainActivity"]').click();
    await report.settle();

    const error = report.document.getElementById('source-load-error');
    assert.ok(error, 'the error message should be shown');
    assert.match(error.textContent, /Could not load coverage data for MainActivity\.kt/);
    assert.match(report.consoleProblems().join('\n'), /Failed to load source files/);
  }));

test('renders HTML in names as text', () =>
  withReport(
    {
      fullReport: fullReport({
        packageName: '<img src=x id=injected-package>',
        classes: [mainActivity('<img src=x id=injected-class>')],
      }),
    },
    async report => {
      report.document.querySelector('#group-by-dropdown [data-value="packages"]').click();
      await report.settle();
      assert.ok(rowFor(report, '<img src=x id=injected-package>'));

      await groupByClasses(report);
      assert.ok(rowFor(report, '<img src=x id=injected-class>'));
      assert.equal(report.document.querySelector('#injected-package, #injected-class'), null);
    },
  ));
