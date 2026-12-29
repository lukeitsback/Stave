#!/usr/bin/env node
/**
 * Sonora Web Player — Standalone Automated Test Runner & Master Orchestrator
 * File: website/tests/run_all_tests.js
 * CLI runner executable via `node website/tests/run_all_tests.js`.
 * 
 * Orchestrates:
 * 1. In-process execution of core Tiers 1 through 8 (TestFramework)
 * 2. Process-isolated execution of specialized stress, adversarial, UI, and audit suites
 *    via child_process.fork() to prevent global/in-memory state pollution.
 * 
 * Exits with code 0 on 100% PASS across all suites, or code 1 on any failure.
 */

'use strict';

const path = require('path');
const { fork } = require('child_process');

// 1. Initialize Mock Environment in Node.js for In-Process Tiers
const { setupMockEnvironment } = require('./mock_env.js');
setupMockEnvironment(globalThis);

// 2. Load Test Framework
const { framework } = require('./test_framework.js');

// 3. Load Modules & Contract Resolver
require('./loader.js');

// ANSI Color Helpers
const colors = {
  reset: '\x1b[0m',
  bold: '\x1b[1m',
  dim: '\x1b[2m',
  green: '\x1b[32m',
  red: '\x1b[31m',
  yellow: '\x1b[33m',
  cyan: '\x1b[36m',
  magenta: '\x1b[35m',
  gray: '\x1b[90m',
  white: '\x1b[37m'
};

// Hook console reporter for in-process test tiers
let currentSuiteName = '';
framework.on('suiteStart', (suite) => {
  if (suite.name !== currentSuiteName) {
    currentSuiteName = suite.name;
    console.log(`\n${colors.bold}${colors.cyan}▶ ${suite.name}${colors.reset}`);
  }
});

framework.on('testPass', (test) => {
  console.log(`  ${colors.green}✔${colors.reset} ${test.name} ${colors.dim}(${test.durationMs}ms)${colors.reset}`);
});

framework.on('testFail', (test) => {
  console.log(`  ${colors.red}✖ ${test.name}${colors.reset} ${colors.dim}(${test.durationMs}ms)${colors.reset}`);
  if (test.error) {
    console.log(`    ${colors.red}${test.error.message}${colors.reset}`);
    if (test.error.stack) {
      const stackLines = test.error.stack.split('\n').slice(1, 4).join('\n    ');
      console.log(`    ${colors.gray}${stackLines}${colors.reset}`);
    }
  }
});

/**
 * Executes a specialized test suite in a completely isolated child process.
 * Prevents mock IndexedDB, Web Audio context, and globalThis pollution.
 */
function runIsolatedSuite(scriptName, title) {
  const scriptPath = path.resolve(__dirname, scriptName);
  return new Promise((resolve) => {
    const startTime = Date.now();
    let stdout = '';
    let stderr = '';

    const child = fork(scriptPath, [], {
      stdio: ['ignore', 'pipe', 'pipe', 'ipc'],
      env: { ...process.env, FORCE_COLOR: '1' }
    });

    child.stdout.on('data', (d) => { stdout += d.toString(); });
    child.stderr.on('data', (d) => { stderr += d.toString(); });

    child.on('close', (code) => {
      const durationMs = Date.now() - startTime;
      const passed = code === 0;

      // Extract test counts from stdout via regex patterns
      let total = 0;
      let passCount = 0;
      let failCount = 0;

      // Pattern 1: PASSED (9/9) or Results: 44/44 tests passed
      const matchSlash = stdout.match(/(?:PASSED|passed)\s*\(([0-9]+)\/([0-9]+)\)/i) ||
                         stdout.match(/Results:\s*([0-9]+)\/([0-9]+)\s*tests\s*passed/i);
      // Pattern 2: Total Scenarios: 26 / Total Stress Tests: 11
      const matchScenarios = stdout.match(/Total\s*(?:Scenarios|Stress Tests):\s*([0-9]+)/i);
      const matchPassed = stdout.match(/Passed:\s*([0-9]+)/i);
      const matchFailed = stdout.match(/Failed:\s*([0-9]+)/i);

      if (matchSlash) {
        passCount = parseInt(matchSlash[1], 10);
        total = parseInt(matchSlash[2], 10);
        failCount = total - passCount;
      } else if (matchScenarios && matchPassed) {
        total = parseInt(matchScenarios[1], 10);
        passCount = parseInt(matchPassed[1], 10);
        failCount = matchFailed ? parseInt(matchFailed[1], 10) : (total - passCount);
      } else {
        // Fallback: count checkmarks ✔
        const checkmarks = (stdout.match(/✔/g) || []).length;
        if (checkmarks > 0) {
          passCount = checkmarks;
          total = checkmarks;
          failCount = passed ? 0 : 1;
        } else {
          total = 1;
          passCount = passed ? 1 : 0;
          failCount = passed ? 0 : 1;
        }
      }

      resolve({
        title,
        scriptName,
        exitCode: code,
        passed,
        durationMs,
        total,
        passCount,
        failCount,
        stdout,
        stderr
      });
    });
  });
}

async function main() {
  console.log(`${colors.bold}${colors.green}`);
  console.log('╔════════════════════════════════════════════════════════════════════════════╗');
  console.log('║               SONORA WEB PLAYER — UNIFIED MASTER TEST SUITE                ║');
  console.log('║       M1 (Data & Networking) + M2 (Audio DSP) + M3 (Party & Parity)        ║');
  console.log('║               Comprehensive In-Process & Isolated Verification             ║');
  console.log('╚════════════════════════════════════════════════════════════════════════════╝');
  console.log(`${colors.reset}`);

  // -------------------------------------------------------------------------
  // PHASE 1: IN-PROCESS EXECUTION OF TIERS 1 THROUGH 10
  // -------------------------------------------------------------------------
  console.log(`${colors.bold}${colors.white}=== PHASE 1: CORE TIER TEST SUITES (IN-PROCESS) ===${colors.reset}`);
  console.log(`${colors.gray}Loading Tier 1 through Tier 10 specifications...${colors.reset}`);
  require('./tier1_features.test.js');
  require('./tier2_boundaries.test.js');
  require('./tier3_party_lyrics.test.js');
  require('./tier4_youtube_engine.test.js');
  require('./tier5_search_details.test.js');
  require('./tier6_queue_autoplay_timer.test.js');
  require('./tier7_auth_playlist_parity.test.js');
  require('./tier8_party_wrapped_parity.test.js');
  require('./tier9_delta_sync.test.js');
  require('./tier10_tab_sync.test.js');
  require('./tier11_party_seek_wrapped.test.js');
  require('./tier12_pwa_eq_mediasession.test.js');
  require('./tier13_daily_mix_and_playlist_order.test.js');
  require('./tier14_web_parity_final.test.js');
  require('./tier15_auth_charts_fixes.test.js');
  require('./tier16_mobile_parity_complete.test.js');
  require('./tier17_categories_wrapped_pro_import.test.js');

  console.log(`${colors.gray}Executing in-process test framework...${colors.reset}`);
  const startTime = Date.now();
  const tierStats = await framework.run();
  const tierDuration = Date.now() - startTime;

  // -------------------------------------------------------------------------
  // PHASE 2: PROCESS-ISOLATED EXECUTION OF SPECIALIZED SUITES
  // -------------------------------------------------------------------------
  console.log(`\n${colors.bold}${colors.white}=== PHASE 2: SPECIALIZED ADVERSARIAL & AUDIT SUITES (PROCESS ISOLATION) ===${colors.reset}`);
  console.log(`${colors.gray}Executing child process test runners to prevent state pollution...${colors.reset}\n`);

  const isolatedSuitesToRun = [
    { script: 'audit_verification_test.js', title: 'Audit Verification (Audio Graph, Monomix, HMAC, Party Sync)' },
    { script: 'test_ui_enhancements.js', title: 'UI/UX Enhancements & Modern Architecture Parity' },
    { script: 'adversarial_challenge.js', title: 'Adversarial Challenger (Anti-Zombie, Importers, Seek Immunity)' },
    { script: 'stress_challenger_m1_1.js', title: 'Stress Challenger M1.1 (Concurrency, 401 Refresh Mutex, SonoraDB)' },
    { script: 'stress_challenger_m1_iter2.js', title: 'Stress Challenger M1.Iter2 (Cloud Sync Race Probe & 600MB+ LRU)' }
  ];

  const isolatedResults = [];
  for (const item of isolatedSuitesToRun) {
    process.stdout.write(`  ${colors.cyan}▶${colors.reset} ${colors.bold}${item.title}${colors.reset} (${item.script})... `);
    const res = await runIsolatedSuite(item.script, item.title);
    isolatedResults.push(res);

    if (res.passed) {
      console.log(`${colors.green}${colors.bold}✔ PASSED${colors.reset} ${colors.dim}(${res.passCount}/${res.total} tests in ${res.durationMs}ms)${colors.reset}`);
    } else {
      console.log(`${colors.red}${colors.bold}✖ FAILED (exit code ${res.exitCode})${colors.reset}`);
      if (res.stderr) console.error(`    ${colors.red}${res.stderr.trim()}${colors.reset}`);
      if (res.stdout) console.log(`    ${colors.gray}${res.stdout.split('\n').slice(-10).join('\n    ')}${colors.reset}`);
    }
  }

  // Calculate Aggregated Metrics
  let totalIsolatedTests = 0;
  let totalIsolatedPassed = 0;
  let totalIsolatedFailed = 0;
  let totalIsolatedDuration = 0;

  for (const r of isolatedResults) {
    totalIsolatedTests += r.total;
    totalIsolatedPassed += r.passCount;
    totalIsolatedFailed += r.failCount;
    totalIsolatedDuration += r.durationMs;
  }

  const grandTotalTests = tierStats.total + totalIsolatedTests;
  const grandPassed = tierStats.passed + totalIsolatedPassed;
  const grandFailed = tierStats.failed + totalIsolatedFailed;
  const grandDuration = tierDuration + totalIsolatedDuration;
  const allIsolatedPassed = isolatedResults.every(r => r.passed);
  const overallSuccess = (tierStats.failed === 0) && allIsolatedPassed;

  // -------------------------------------------------------------------------
  // PHASE 3: MASTER CONSOLIDATED DASHBOARD
  // -------------------------------------------------------------------------
  console.log(`\n${colors.bold}════════════════════════════════════════════════════════════════════════════${colors.reset}`);
  console.log(`${colors.bold}                  SONORA WEB PLAYER — MASTER TEST DASHBOARD                 ${colors.reset}`);
  console.log(`════════════════════════════════════════════════════════════════════════════`);
  console.log(`  ${colors.bold}SECTION 1: CORE TIERS (1 through 8)${colors.reset}`);
  console.log(`    Suites Executed:       ${framework.suites.length}`);
  console.log(`    Tests Evaluated:       ${tierStats.total}`);
  console.log(`    Passed:                ${colors.green}${colors.bold}${tierStats.passed}${colors.reset}`);
  console.log(`    Failed:                ${tierStats.failed > 0 ? colors.red + colors.bold + tierStats.failed : colors.green + '0'}${colors.reset}`);
  console.log(`    Duration:              ${tierDuration}ms`);
  console.log(`    Section Status:        ${tierStats.failed === 0 ? colors.green + colors.bold + '100% PASS' : colors.red + colors.bold + 'FAIL'}${colors.reset}`);
  console.log(`────────────────────────────────────────────────────────────────────────────`);
  console.log(`  ${colors.bold}SECTION 2: ISOLATED PROCESS SUITES${colors.reset}`);
  console.log(`    Suites Executed:       ${isolatedResults.length} (child processes)`);
  console.log(`    Tests Evaluated:       ${totalIsolatedTests}`);
  console.log(`    Passed:                ${colors.green}${colors.bold}${totalIsolatedPassed}${colors.reset}`);
  console.log(`    Failed:                ${totalIsolatedFailed > 0 ? colors.red + colors.bold + totalIsolatedFailed : colors.green + '0'}${colors.reset}`);
  console.log(`    Duration:              ${totalIsolatedDuration}ms`);
  console.log(`    Section Status:        ${allIsolatedPassed ? colors.green + colors.bold + '100% PASS' : colors.red + colors.bold + 'FAIL'}${colors.reset}`);
  console.log(`════════════════════════════════════════════════════════════════════════════`);
  console.log(`  ${colors.bold}GRAND AGGREGATED TOTALS${colors.reset}`);
  console.log(`    Total Test Suites:     ${framework.suites.length + isolatedResults.length}`);
  console.log(`    Total Tests:           ${colors.bold}${grandTotalTests}${colors.reset}`);
  console.log(`    Total Passed:          ${colors.green}${colors.bold}${grandPassed}${colors.reset}`);
  console.log(`    Total Failed:          ${grandFailed > 0 ? colors.red + colors.bold + grandFailed : colors.green + '0'}${colors.reset}`);
  console.log(`    Total Execution Time:  ${grandDuration}ms`);
  console.log(`    Overall Verdict:       ${overallSuccess ? colors.green + colors.bold + '100% PASS — ALL SUITES VERIFIED ✨' : colors.red + colors.bold + 'FAILURES DETECTED'}${colors.reset}`);
  console.log(`════════════════════════════════════════════════════════════════════════════\n`);

  if (!overallSuccess) {
    console.error(`${colors.red}${colors.bold}Execution finished with failures.${colors.reset}`);
    process.exit(1);
  } else {
    console.log(`${colors.green}${colors.bold}All core tiers and isolated stress/audit suites passed successfully!${colors.reset}\n`);
    process.exit(0);
  }
}

main().catch((err) => {
  console.error(`${colors.red}Fatal runner error:${colors.reset}`, err);
  process.exit(1);
});
