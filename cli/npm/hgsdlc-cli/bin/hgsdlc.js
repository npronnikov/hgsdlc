#!/usr/bin/env node
'use strict';

const { main } = require('../lib/main');
const { die } = require('../lib/output');

main(process.argv, {
  embeddedBaseUrl: '__DISTRIBUTION_BASE_URL__',
}).catch((error) => die(error.message));
