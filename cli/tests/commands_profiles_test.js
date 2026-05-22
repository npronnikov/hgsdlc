'use strict';

const assert = require('assert');
const path = require('path');

const repoRoot = path.resolve(__dirname, '..', '..');
const { runtimeProfiles } = require(path.join(repoRoot, 'cli/npm/hgsdlc-cli/lib/commands'));

assert.strictEqual(runtimeProfiles(false), 'local');
assert.strictEqual(runtimeProfiles(true), 'local,postgres');

console.log('hgsdlc CLI runtime profile tests passed');
