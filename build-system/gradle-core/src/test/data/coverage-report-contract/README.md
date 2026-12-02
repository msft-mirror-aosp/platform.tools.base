# Coverage report contract

The data that the code coverage report task writes for the report's JavaScript, for a small project:

- `input/`: JaCoCo XML reports of a `:app` and a `:lib` module, as the report task gets them.
- `project/`: the sources that the XML reports refer to.
- `golden/`: what the report task writes for them, as formatted JSON: `report-data.json` is the `fullReport` of
  `data/report-data.js`, and `sourcefiles/<path>.json` the `window.coverageData[<path>]` of
  `sourcefiles/<path>.json.js`. Only the time stamp is replaced, as it depends on the time and on the machine.

Two tests use these files:

- `CoverageReportContractTest` generates the data with the report task's code and compares it with `golden/`.
- `src/test/js/coverage_report_contract_test.js` loads `golden/` into the real report, and opens every class.

So a change to the data either fails the first test, or, once the golden files are updated, shows whether the
report can still handle it. See `CoverageReportContractTest` for how to update the golden files.
