import { render, screen } from '@testing-library/react';
import { describe, expect, it } from 'vitest';

import { AdapterSummary } from './AdapterSummary';
import type { StepSummary } from './ExternalGatePanel';

/**
 * Сводка ответа адаптера в панели узла: результат билда, тесты и упавшие
 * кейсы, console-выдержка, ссылки и сырой JSON под <details>.
 */
describe('AdapterSummary', () => {
  const summary: StepSummary = {
    step_id: 'e2e-gate',
    status: 'done',
    route: 'on_rework',
    actions: ['Jenkins build #1924 completed with FAILURE', '3 of 128 tests failed'],
    reason: {
      code: 'JENKINS_TEST_FAILURE',
      message: '3 of 128 tests failed',
      resolution_source: 'POLL',
      jenkins_result: 'FAILURE',
      build_number: 1924,
      build_url: 'https://jenkins.local/job/1924/',
      report_url: 'https://jenkins.local/job/1924/testReport/',
      tests: {
        passed: 125,
        failed: 3,
        skipped: 0,
        failures: [
          { class_name: 'CheckoutContractTest', test_name: 'rejectsExpiredCard', message: 'expected 422 but was 500' },
        ],
        failures_truncated: true,
      },
      console_excerpt: '[ERROR] 3 tests failed',
      console_truncated: true,
    },
  };

  it('renders failure reason with tests, build link and console', () => {
    render(<AdapterSummary reason={summary.reason!} tests={summary.reason!.tests!} summary={summary} />);
    expect(screen.getByTestId('external-gate-summary')).toBeInTheDocument();
    expect(screen.getAllByText('JENKINS_TEST_FAILURE').length).toBeGreaterThan(0);
    expect(screen.getAllByText('3 of 128 tests failed').length).toBeGreaterThan(0);
    expect(screen.getAllByText('FAILURE').length).toBeGreaterThan(0);
    expect(screen.getByText((_, el) => el?.tagName === 'B' && el.textContent === '#1924')).toBeInTheDocument();
    expect(screen.getAllByText('passed: 125').length).toBeGreaterThan(0);
    expect(screen.getAllByText('failed: 3').length).toBeGreaterThan(0);
    expect(screen.getAllByText('CheckoutContractTest').length).toBeGreaterThan(0);
    expect(screen.getAllByText('rejectsExpiredCard').length).toBeGreaterThan(0);
    expect(screen.getAllByText(/expected 422 but was 500/).length).toBeGreaterThan(0);
    expect(screen.getAllByText('[ERROR] 3 tests failed').length).toBeGreaterThan(0);
    expect(screen.getByText('open build')).toHaveAttribute('href', 'https://jenkins.local/job/1924/');
  });

  it('success summary has no test failures block', () => {
    render(
      <AdapterSummary
        reason={{ code: 'JENKINS_SUCCESS', message: 'Jenkins build succeeded', resolution_source: 'CALLBACK', build_number: 7 }}
        tests={null}
        summary={{ reason: { code: 'JENKINS_SUCCESS' } }}
      />,
    );
    expect(screen.getByText('JENKINS_SUCCESS')).toBeInTheDocument();
    expect(screen.getByText('callback')).toBeInTheDocument();
    expect(screen.queryByText(/passed:/)).not.toBeInTheDocument();
  });

  it('renders non-http build/report urls as plain text, never as href', () => {
    // build_url приходит из внешней системы: javascript:-схема не должна
    // становиться href даже при ошибке на бэкенде (defense in depth)
    render(
      <AdapterSummary
        reason={{
          code: 'JENKINS_BUILD_FAILED',
          message: 'build failed',
          build_number: 9,
          build_url: 'javascript:alert(document.domain)',
          report_url: 'data:text/html,boom',
        }}
        tests={null}
        summary={null}
      />,
    );
    expect(screen.queryByRole('link')).not.toBeInTheDocument();
    expect(screen.getByText(/javascript:alert/)).toBeInTheDocument();
  });
});
