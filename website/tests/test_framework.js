/**
 * Sonora Web Player — Minimal Zero-Dependency Test Framework
 * File: website/tests/test_framework.js
 * Compatible with Node.js and Browser environments.
 */

(function (global) {
  'use strict';

  class TestFramework {
    constructor() {
      this.suites = [];
      this.currentSuite = null;
      this.currentTest = null;
      this.hooks = {
        beforeAll: [],
        afterAll: [],
        beforeEach: [],
        afterEach: []
      };
      this.listeners = {
        testStart: [],
        testPass: [],
        testFail: [],
        suiteStart: [],
        suiteEnd: [],
        complete: []
      };
      this.stats = {
        total: 0,
        passed: 0,
        failed: 0,
        durationMs: 0,
        failures: []
      };
    }

    on(event, callback) {
      if (this.listeners[event]) {
        this.listeners[event].push(callback);
      }
    }

    emit(event, data) {
      if (this.listeners[event]) {
        for (const cb of this.listeners[event]) {
          try {
            cb(data);
          } catch (err) {
            console.error(`Error in listener for ${event}:`, err);
          }
        }
      }
    }

    describe(name, fn) {
      const suite = {
        name,
        tests: [],
        beforeAll: [],
        afterAll: [],
        beforeEach: [],
        afterEach: [],
        parent: this.currentSuite
      };

      if (this.currentSuite) {
        this.currentSuite.suites = this.currentSuite.suites || [];
        this.currentSuite.suites.push(suite);
      } else {
        this.suites.push(suite);
      }

      const prevSuite = this.currentSuite;
      this.currentSuite = suite;

      try {
        fn();
      } catch (err) {
        console.error(`Error defining suite "${name}":`, err);
      } finally {
        this.currentSuite = prevSuite;
      }
    }

    it(name, fn) {
      if (!this.currentSuite) {
        this.describe('Default Suite', () => {
          this.it(name, fn);
        });
        return;
      }

      this.currentSuite.tests.push({
        name,
        fn,
        suite: this.currentSuite,
        status: 'pending',
        durationMs: 0,
        error: null
      });
    }

    beforeAll(fn) {
      if (this.currentSuite) {
        this.currentSuite.beforeAll.push(fn);
      } else {
        this.hooks.beforeAll.push(fn);
      }
    }

    afterAll(fn) {
      if (this.currentSuite) {
        this.currentSuite.afterAll.push(fn);
      } else {
        this.hooks.afterAll.push(fn);
      }
    }

    beforeEach(fn) {
      if (this.currentSuite) {
        this.currentSuite.beforeEach.push(fn);
      } else {
        this.hooks.beforeEach.push(fn);
      }
    }

    afterEach(fn) {
      if (this.currentSuite) {
        this.currentSuite.afterEach.push(fn);
      } else {
        this.hooks.afterEach.push(fn);
      }
    }

    deepEqual(a, b) {
      if (a === b) return true;
      if (a === null || typeof a !== 'object' || b === null || typeof b !== 'object') {
        return false;
      }
      if (Array.isArray(a) !== Array.isArray(b)) return false;

      const keysA = Object.keys(a);
      const keysB = Object.keys(b);
      if (keysA.length !== keysB.length) return false;

      for (const key of keysA) {
        if (!keysB.includes(key)) return false;
        if (!this.deepEqual(a[key], b[key])) return false;
      }

      return true;
    }

    expect(actual) {
      const self = this;

      function createAssertion(isNot = false) {
        return {
          toBe(expected) {
            const pass = actual === expected;
            if (isNot ? pass : !pass) {
              throw new Error(`Expected ${JSON.stringify(actual)} ${isNot ? 'NOT to be' : 'to be'} ${JSON.stringify(expected)}`);
            }
          },
          toEqual(expected) {
            const pass = self.deepEqual(actual, expected);
            if (isNot ? pass : !pass) {
              throw new Error(`Expected ${JSON.stringify(actual)} ${isNot ? 'NOT to deeply equal' : 'to deeply equal'} ${JSON.stringify(expected)}`);
            }
          },
          toBeTruthy() {
            const pass = Boolean(actual);
            if (isNot ? pass : !pass) {
              throw new Error(`Expected ${JSON.stringify(actual)} ${isNot ? 'NOT to be truthy' : 'to be truthy'}`);
            }
          },
          toBeFalsy() {
            const pass = !actual;
            if (isNot ? pass : !pass) {
              throw new Error(`Expected ${JSON.stringify(actual)} ${isNot ? 'NOT to be falsy' : 'to be falsy'}`);
            }
          },
          toBeNull() {
            const pass = actual === null;
            if (isNot ? pass : !pass) {
              throw new Error(`Expected ${JSON.stringify(actual)} ${isNot ? 'NOT to be null' : 'to be null'}`);
            }
          },
          toBeUndefined() {
            const pass = actual === undefined;
            if (isNot ? pass : !pass) {
              throw new Error(`Expected ${JSON.stringify(actual)} ${isNot ? 'NOT to be undefined' : 'to be undefined'}`);
            }
          },
          toBeDefined() {
            const pass = actual !== undefined;
            if (isNot ? pass : !pass) {
              throw new Error(`Expected value ${isNot ? 'NOT to be defined' : 'to be defined'}`);
            }
          },
          toBeCloseTo(expected, delta = 0.001) {
            const diff = Math.abs(Number(actual) - Number(expected));
            const pass = diff <= delta;
            if (isNot ? pass : !pass) {
              throw new Error(`Expected ${actual} ${isNot ? 'NOT to be close to' : 'to be close to'} ${expected} within delta ${delta} (actual diff: ${diff})`);
            }
          },
          toBeGreaterThan(expected) {
            const pass = actual > expected;
            if (isNot ? pass : !pass) {
              throw new Error(`Expected ${actual} ${isNot ? 'NOT to be >' : 'to be >'} ${expected}`);
            }
          },
          toBeGreaterThanOrEqual(expected) {
            const pass = actual >= expected;
            if (isNot ? pass : !pass) {
              throw new Error(`Expected ${actual} ${isNot ? 'NOT to be >=' : 'to be >='} ${expected}`);
            }
          },
          toBeLessThan(expected) {
            const pass = actual < expected;
            if (isNot ? pass : !pass) {
              throw new Error(`Expected ${actual} ${isNot ? 'NOT to be <' : 'to be <'} ${expected}`);
            }
          },
          toBeLessThanOrEqual(expected) {
            const pass = actual <= expected;
            if (isNot ? pass : !pass) {
              throw new Error(`Expected ${actual} ${isNot ? 'NOT to be <=' : 'to be <='} ${expected}`);
            }
          },
          toContain(expected) {
            let pass = false;
            if (typeof actual === 'string') {
              pass = actual.includes(expected);
            } else if (Array.isArray(actual)) {
              pass = actual.some(item => self.deepEqual(item, expected));
            } else if (actual && typeof actual === 'object') {
              pass = Object.prototype.hasOwnProperty.call(actual, expected) || Object.values(actual).includes(expected);
            }
            if (isNot ? pass : !pass) {
              throw new Error(`Expected ${JSON.stringify(actual)} ${isNot ? 'NOT to contain' : 'to contain'} ${JSON.stringify(expected)}`);
            }
          },
          toMatch(pattern) {
            const regex = pattern instanceof RegExp ? pattern : new RegExp(pattern);
            const pass = regex.test(String(actual));
            if (isNot ? pass : !pass) {
              throw new Error(`Expected "${actual}" ${isNot ? 'NOT to match' : 'to match'} pattern ${pattern}`);
            }
          },
          toThrow(expected) {
            if (typeof actual !== 'function') {
              throw new Error(`expect(fn).toThrow() requires a function, got ${typeof actual}`);
            }
            let threw = false;
            let caughtError = null;
            try {
              actual();
            } catch (err) {
              threw = true;
              caughtError = err;
            }

            if (!threw) {
              if (!isNot) {
                throw new Error(`Expected function to throw an error, but it returned successfully`);
              }
              return;
            }

            if (isNot) {
              throw new Error(`Expected function NOT to throw, but it threw: ${caughtError.message}`);
            }

            if (expected) {
              if (expected instanceof RegExp) {
                if (!expected.test(caughtError.message)) {
                  throw new Error(`Expected error message "${caughtError.message}" to match ${expected}`);
                }
              } else if (typeof expected === 'string') {
                if (!caughtError.message.includes(expected)) {
                  throw new Error(`Expected error message "${caughtError.message}" to include "${expected}"`);
                }
              } else if (typeof expected === 'function') {
                if (!(caughtError instanceof expected)) {
                  throw new Error(`Expected error to be instance of ${expected.name}`);
                }
              }
            }
          }
        };
      }

      const assertion = createAssertion(false);
      assertion.not = createAssertion(true);
      return assertion;
    }

    assert(condition, message = 'Assertion failed') {
      if (!condition) {
        throw new Error(message);
      }
    }

    async runSuite(suite) {
      this.emit('suiteStart', suite);

      // Run suite-level beforeAll
      for (const fn of suite.beforeAll) {
        await fn();
      }

      for (const test of suite.tests) {
        this.currentTest = test;
        test.status = 'running';
        this.emit('testStart', test);

        const startTime = Date.now();

        // Run global and suite beforeEach hooks
        try {
          for (const fn of this.hooks.beforeEach) {
            await fn();
          }
          for (const fn of suite.beforeEach) {
            await fn();
          }

          // Execute test
          await test.fn();

          test.status = 'passed';
          test.durationMs = Date.now() - startTime;
          this.stats.passed++;
          this.emit('testPass', test);
        } catch (err) {
          test.status = 'failed';
          test.error = err;
          test.durationMs = Date.now() - startTime;
          this.stats.failed++;
          this.stats.failures.push({
            suiteName: suite.name,
            testName: test.name,
            error: err,
            durationMs: test.durationMs
          });
          this.emit('testFail', test);
        } finally {
          // Run afterEach hooks
          try {
            for (const fn of suite.afterEach) {
              await fn();
            }
            for (const fn of this.hooks.afterEach) {
              await fn();
            }
          } catch (hookErr) {
            console.error('Error in afterEach hook:', hookErr);
          }
        }
      }

      // Run nested suites if any
      if (suite.suites && suite.suites.length > 0) {
        for (const childSuite of suite.suites) {
          await this.runSuite(childSuite);
        }
      }

      // Run suite-level afterAll
      for (const fn of suite.afterAll) {
        await fn();
      }

      this.emit('suiteEnd', suite);
    }

    async run() {
      const overallStart = Date.now();
      this.stats = {
        total: 0,
        passed: 0,
        failed: 0,
        durationMs: 0,
        failures: []
      };

      // Count total tests
      const countTests = (suites) => {
        let count = 0;
        for (const s of suites) {
          count += s.tests.length;
          if (s.suites) count += countTests(s.suites);
        }
        return count;
      };
      this.stats.total = countTests(this.suites);

      // Run global beforeAll
      for (const fn of this.hooks.beforeAll) {
        await fn();
      }

      for (const suite of this.suites) {
        await this.runSuite(suite);
      }

      // Run global afterAll
      for (const fn of this.hooks.afterAll) {
        await fn();
      }

      this.stats.durationMs = Date.now() - overallStart;
      this.emit('complete', this.stats);
      return this.stats;
    }
  }

  const defaultFramework = new TestFramework();

  const api = {
    TestFramework,
    framework: defaultFramework,
    describe: defaultFramework.describe.bind(defaultFramework),
    it: defaultFramework.it.bind(defaultFramework),
    test: defaultFramework.it.bind(defaultFramework),
    beforeAll: defaultFramework.beforeAll.bind(defaultFramework),
    afterAll: defaultFramework.afterAll.bind(defaultFramework),
    beforeEach: defaultFramework.beforeEach.bind(defaultFramework),
    afterEach: defaultFramework.afterEach.bind(defaultFramework),
    expect: defaultFramework.expect.bind(defaultFramework),
    assert: defaultFramework.assert.bind(defaultFramework)
  };

  if (typeof module !== 'undefined' && module.exports) {
    module.exports = api;
  }
  if (typeof global !== 'undefined') {
    global.TestFramework = api;
  }
})(typeof window !== 'undefined' ? window : globalThis);
