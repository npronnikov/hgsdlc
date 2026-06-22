function createFlow(name, nodes, humanGates, current, previous) {
  return {
    id: name.toLowerCase().replace(/\s+/g, '-'),
    name,
    nodes,
    humanGates,
    current,
    previous,
  };
}

function createProjectPeriod(key, label, compareLabel, flows) {
  return {
    key,
    label,
    compareLabel,
    project: {
      id: 'sdd-autonomy',
      name: 'SDD Autonomy Program',
      flows,
    },
  };
}

const baseFlows = {
  discovery: createFlow('Discovery and Scope', 9, 2, {
    successfulRuns: 58,
    failedRuns: 6,
    humanGateMinutes: 260,
    reworks: 4,
  }, {
    successfulRuns: 46,
    failedRuns: 8,
    humanGateMinutes: 300,
    reworks: 6,
  }),
  implementation: createFlow('Implementation Loop', 11, 3, {
    successfulRuns: 81,
    failedRuns: 13,
    humanGateMinutes: 540,
    reworks: 10,
  }, {
    successfulRuns: 72,
    failedRuns: 15,
    humanGateMinutes: 615,
    reworks: 13,
  }),
  verification: createFlow('Verification and QA', 7, 2, {
    successfulRuns: 67,
    failedRuns: 10,
    humanGateMinutes: 345,
    reworks: 8,
  }, {
    successfulRuns: 60,
    failedRuns: 14,
    humanGateMinutes: 390,
    reworks: 11,
  }),
  release: createFlow('Release and Rollout', 6, 1, {
    successfulRuns: 74,
    failedRuns: 5,
    humanGateMinutes: 165,
    reworks: 2,
  }, {
    successfulRuns: 55,
    failedRuns: 9,
    humanGateMinutes: 210,
    reworks: 4,
  }),
  incident: createFlow('Incident Recovery', 8, 2, {
    successfulRuns: 29,
    failedRuns: 7,
    humanGateMinutes: 205,
    reworks: 5,
  }, {
    successfulRuns: 24,
    failedRuns: 10,
    humanGateMinutes: 240,
    reworks: 7,
  }),
};

export const autonomyPeriods = [
  createProjectPeriod('7d', '7 days', 'vs previous 7 days', [
    baseFlows.discovery,
    baseFlows.implementation,
    baseFlows.verification,
    baseFlows.release,
    baseFlows.incident,
  ]),
  createProjectPeriod('30d', '30 days', 'vs previous 30 days', [
    createFlow('Discovery and Scope', 9, 2, {
      successfulRuns: 224,
      failedRuns: 28,
      humanGateMinutes: 1020,
      reworks: 16,
    }, {
      successfulRuns: 194,
      failedRuns: 34,
      humanGateMinutes: 1180,
      reworks: 21,
    }),
    createFlow('Implementation Loop', 11, 3, {
      successfulRuns: 331,
      failedRuns: 54,
      humanGateMinutes: 2210,
      reworks: 39,
    }, {
      successfulRuns: 298,
      failedRuns: 67,
      humanGateMinutes: 2520,
      reworks: 48,
    }),
    createFlow('Verification and QA', 7, 2, {
      successfulRuns: 268,
      failedRuns: 38,
      humanGateMinutes: 1360,
      reworks: 31,
    }, {
      successfulRuns: 245,
      failedRuns: 49,
      humanGateMinutes: 1560,
      reworks: 40,
    }),
    createFlow('Release and Rollout', 6, 1, {
      successfulRuns: 302,
      failedRuns: 19,
      humanGateMinutes: 690,
      reworks: 9,
    }, {
      successfulRuns: 249,
      failedRuns: 29,
      humanGateMinutes: 880,
      reworks: 15,
    }),
    createFlow('Incident Recovery', 8, 2, {
      successfulRuns: 116,
      failedRuns: 25,
      humanGateMinutes: 790,
      reworks: 19,
    }, {
      successfulRuns: 103,
      failedRuns: 31,
      humanGateMinutes: 940,
      reworks: 24,
    }),
  ]),
  createProjectPeriod('90d', '90 days', 'vs previous 90 days', [
    createFlow('Discovery and Scope', 9, 2, {
      successfulRuns: 668,
      failedRuns: 88,
      humanGateMinutes: 3080,
      reworks: 45,
    }, {
      successfulRuns: 620,
      failedRuns: 102,
      humanGateMinutes: 3480,
      reworks: 55,
    }),
    createFlow('Implementation Loop', 11, 3, {
      successfulRuns: 1016,
      failedRuns: 164,
      humanGateMinutes: 6940,
      reworks: 111,
    }, {
      successfulRuns: 948,
      failedRuns: 203,
      humanGateMinutes: 7560,
      reworks: 132,
    }),
    createFlow('Verification and QA', 7, 2, {
      successfulRuns: 812,
      failedRuns: 129,
      humanGateMinutes: 4220,
      reworks: 86,
    }, {
      successfulRuns: 751,
      failedRuns: 151,
      humanGateMinutes: 4710,
      reworks: 104,
    }),
    createFlow('Release and Rollout', 6, 1, {
      successfulRuns: 928,
      failedRuns: 61,
      humanGateMinutes: 1960,
      reworks: 24,
    }, {
      successfulRuns: 844,
      failedRuns: 85,
      humanGateMinutes: 2480,
      reworks: 37,
    }),
    createFlow('Incident Recovery', 8, 2, {
      successfulRuns: 352,
      failedRuns: 80,
      humanGateMinutes: 2380,
      reworks: 52,
    }, {
      successfulRuns: 320,
      failedRuns: 95,
      humanGateMinutes: 2790,
      reworks: 65,
    }),
  ]),
];
