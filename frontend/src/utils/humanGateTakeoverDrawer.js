const TAKEOVER_PANEL_CONFIG = {
  start: {
    drawerTitle: 'Human Takeover',
    kicker: 'Current action',
    title: 'You are starting human takeover for this gate.',
    description: 'Runtime will freeze this gate, snapshot and push the current work branch, then hand control to you.',
    followUp: 'Next: make manual changes in Git, commit and push them, then come back and use End Takeover.',
    submitText: 'Start takeover',
    submitAction: 'takeover-start',
    showExpectedRemoteHeadSha: false,
  },
  continue: {
    drawerTitle: 'End Human Takeover',
    kicker: 'Current action',
    title: 'You are ending human takeover for this gate.',
    description: 'When you finish your changes, commit and push them to remote, verify them in the gate, then press End Takeover.',
    followUp: null,
    submitText: 'End Takeover',
    submitAction: 'takeover-continue',
    showExpectedRemoteHeadSha: true,
  },
};

export function getTakeoverPanelConfig(mode) {
  return TAKEOVER_PANEL_CONFIG[mode] || null;
}
