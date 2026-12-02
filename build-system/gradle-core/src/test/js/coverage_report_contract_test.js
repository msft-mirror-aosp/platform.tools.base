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

// Loads the data that CoverageReportContractTest generates with the report task's own code, and pins in golden files, into
// the real coverage report. A change to that data that the report can't handle fails here.

const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const assert = require('node:assert/strict');
const { loadCoverageReport, workspaceRoot } = require('./report_harness');

const GOLDEN_DIR = path.join(
  workspaceRoot(),
  'tools/base/build-system/gradle-core/src/test/data/coverage-report-contract/golden',
);

const readJson = file => JSON.parse(fs.readFileSync(file, 'utf8'));

/** Reads golden/sourcefiles/<path>.json files by path. */
function readSourceFiles(dir, prefix = '') {
  const sourceFiles = {};
  for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
    const file = path.join(dir, entry.name);
    if (entry.isDirectory()) {
      Object.assign(sourceFiles, readSourceFiles(file, `${prefix}${entry.name}/`));
    } else if (entry.name.endsWith('.json')) {
      sourceFiles[prefix + entry.name.slice(0, -'.json'.length)] = readJson(file);
    }
  }
  return sourceFiles;
}

const fullReport = readJson(path.join(GOLDEN_DIR, 'report-data.json'));
const sourceFiles = readSourceFiles(path.join(GOLDEN_DIR, 'sourcefiles'));
const classes = fullReport.modules.flatMap(module =>
  module.packages.flatMap(pkg => pkg.classes.map(cls => ({ moduleName: module.name, packageName: pkg.name, cls }))),
);

/**
 * The source file reports of a class. They're found by the file names, which end with <package>/<source file name>,
 * rather than by the paths in the report data, so that a change of how the report data refers to them fails in the
 * report, rather than in this test.
 */
const sourceFilesOf = (packageName, cls) =>
  Object.entries(sourceFiles)
    .filter(([sourceFilePath]) => sourceFilePath.endsWith(`/${packageName}/${cls.sourceFileName}`))
    .map(([, sourceFile]) => sourceFile);

const normalizeSpace = text => text.replace(/\s+/g, ' ').trim();

const rowFor = (report, name) =>
  [...report.document.querySelectorAll('#coverage-data tr')].find(row => row.textContent.includes(name));

function selectTestSuite(report, suiteLabel) {
  const option = [...report.document.querySelectorAll('#testsuite-filter-dropdown .popover-item, #testsuite-filter-dropdown button')].find(
    el => el.textContent.trim() === suiteLabel,
  );
  assert.ok(option, `test suite option "${suiteLabel}" should be listed`);
  option.click();
}

function expectedCoverageClass(instruction) {
  if (!instruction || instruction.total === 0) return '';
  if (instruction.covered === 0) return 'cell-uncovered';
  if (instruction.covered === instruction.total) return 'cell-covered';
  return 'cell-partial';
}

function expectedBranchDiamond(branch) {
  if (!branch || branch.total === 0) return null;
  const color = branch.covered === branch.total ? 'green' : branch.covered > 0 ? 'yellow' : 'red';
  const missed = branch.total - branch.covered;
  return { color, tooltip: `${missed} of ${branch.total} branch${branch.total > 1 ? 'es' : ''} missed` };
}

async function withGoldenReport(body) {
  const report = await loadCoverageReport({ fullReport, sourceFiles });
  try {
    await body(report);
  } finally {
    await report.close();
  }
}

test('the golden data covers several modules, test suites, classes and source files', () => {
  assert.ok(fullReport.modules.length >= 2);
  const nonAggregatedSuites = fullReport.testSuiteCoverages.map(s => s.name).filter(name => name !== 'Aggregated');
  assert.ok(nonAggregatedSuites.length >= 2, `expected >= 2 non-Aggregated suites, got: ${nonAggregatedSuites}`);
  assert.ok(classes.length >= 4);
  assert.ok(
    classes.some(({ packageName, cls }) => sourceFilesOf(packageName, cls).length === 0),
    'expected at least one class without a source file to test the "No Source Data" fallback',
  );
  assert.ok(Object.keys(sourceFiles).length >= 3);
  for (const sourceFilePath of Object.keys(sourceFiles)) {
    assert.ok(
      classes.some(({ packageName, cls }) => sourceFilePath.endsWith(`/${packageName}/${cls.sourceFileName}`)),
      `no class for ${sourceFilePath}`,
    );
  }
});

test('renders Aggregated module metrics by default and updates them when switching test suites', () =>
  withGoldenReport(async report => {
    const app = report.global('CoverageReportApp');
    assert.equal(app.state.filters.testSuite, 'Aggregated');

    // Default Aggregated view shows both :app (62% / 50%) and :lib (84% / 50%).
    const appAgg = normalizeSpace(rowFor(report, ':app').textContent);
    const libAgg = normalizeSpace(rowFor(report, ':lib').textContent);
    assert.match(appAgg, /\b62%\b/);
    assert.match(appAgg, /\b50%\b/);
    assert.match(libAgg, /\b84%\b/);
    assert.match(libAgg, /\b50%\b/);

    // Switching to unitTest updates :app (44% / 0%) and hides :lib behind --.
    selectTestSuite(report, 'unitTest');
    await report.settle();
    const appUnit = normalizeSpace(rowFor(report, ':app').textContent);
    const libUnit = normalizeSpace(rowFor(report, ':lib').textContent);
    assert.match(appUnit, /\b44%\b/);
    assert.match(appUnit, /\b0%\b/);
    assert.match(libUnit, /--/);
    assert.doesNotMatch(libUnit, /\b84%\b/);

    // Switching to androidTest updates :app (29% / 50%).
    selectTestSuite(report, 'androidTest');
    await report.settle();
    const appAndroid = normalizeSpace(rowFor(report, ':app').textContent);
    assert.match(appAndroid, /\b29%\b/);
    assert.match(appAndroid, /\b50%\b/);

    assert.deepEqual(report.consoleProblems(), []);
  }));

for (const { moduleName, packageName, cls } of classes) {
  test(`opens the source of ${packageName}.${cls.name} in ${moduleName}`, () =>
    withGoldenReport(async report => {
      report.document.querySelector('#group-by-dropdown [data-value="classes"]').click();
      await report.settle();
      const link = [...report.document.querySelectorAll('#coverage-data .class-link')].find(
        element =>
          element.dataset.className === cls.name &&
          element.dataset.packageName === packageName &&
          element.dataset.moduleName === moduleName,
      );
      assert.ok(link, 'the class should be listed');
      link.click();
      await report.settle();

      assert.equal(report.document.getElementById('source-load-error'), null);
      const sourceViewEl = report.document.getElementById('source-view');
      const sourceView = normalizeSpace(sourceViewEl.textContent);
      const clsSourceFiles = sourceFilesOf(packageName, cls);

      if (clsSourceFiles.length === 0) {
        const expectedPath = `${packageName.replace(/\./g, '/')}/${cls.sourceFileName}`;
        assert.match(sourceView, /No Source Data/);
        assert.ok(
          sourceView.includes(`Source file "${expectedPath}" was not found during generation of report`),
          `expected missing-source message for ${expectedPath}, got: ${sourceView}`,
        );
      } else {
        const seenClasses = new Set();
        let seenBranchDiamonds = 0;
        for (const sourceFile of clsSourceFiles) {
          for (const { lineNumber, lineText, variantCoverageDetails } of sourceFile.linesCoverages) {
            assert.ok(sourceView.includes(normalizeSpace(lineText)), `line not shown: ${lineText}`);
            const row = sourceViewEl.querySelector(`tr[data-line-number="${lineNumber}"]`);
            assert.ok(row, `row missing for line ${lineNumber}`);

            const aggStats = variantCoverageDetails[0]?.testSuiteCoverages.find(
              s => s.testSuiteName === 'Aggregated',
            )?.variantCoverage;
            const expectedCls = expectedCoverageClass(aggStats?.instruction);
            const codeCell = row.querySelector('td.code-cell');
            if (expectedCls) {
              assert.ok(
                codeCell.classList.contains(expectedCls),
                `line ${lineNumber} should have class ${expectedCls}, got: ${codeCell.className}`,
              );
              seenClasses.add(expectedCls);
            }
            const expectedBranch = expectedBranchDiamond(aggStats?.branch);
            if (expectedBranch) {
              const diamond = row.querySelector(`.branch-diamond.${expectedBranch.color}`);
              assert.ok(diamond, `line ${lineNumber} should render .branch-diamond.${expectedBranch.color}`);
              assert.equal(normalizeSpace(diamond.querySelector('.branch-tooltip').textContent), expectedBranch.tooltip);
              seenBranchDiamonds++;
            }
          }
        }
        if (cls.name === 'MainActivity' || cls.name === 'Formatter') {
          assert.ok(seenClasses.has('cell-covered'), `${cls.name} should exercise cell-covered`);
          assert.ok(seenClasses.has('cell-partial'), `${cls.name} should exercise cell-partial`);
          assert.ok(seenBranchDiamonds > 0, `${cls.name} should exercise branch diamonds`);
        } else if (cls.name === 'Untested') {
          assert.ok(seenClasses.has('cell-uncovered'), 'Untested should exercise cell-uncovered');
        }
      }
      assert.deepEqual(report.consoleProblems(), []);
    }));
}
