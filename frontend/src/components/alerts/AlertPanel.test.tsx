import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '../../services/apiClient';
import * as alertService from '../../services/alertService';
import type { Alert, AuthUser, ZoneDefinition } from '../../types/api';
import { AlertPanel } from './AlertPanel';

const SAMPLE_ZONES: ZoneDefinition[] = [
  {
    zoneId: 'Z-01',
    name: 'Alpha Range',
    zoneClass: 'RESTRICTED',
    geometry: {
      type: 'Polygon',
      coordinates: [[[168, 38], [169, 38], [169, 39], [168, 39], [168, 38]]],
    },
  },
];

const SAMPLE_ALERTS: Alert[] = [
  {
    alertId: 'ALT-1',
    assetId: 'AST-00001',
    zoneId: 'Z-01',
    status: 'OPEN',
    openedAt: '2026-11-02T06:00:05.000Z',
    triggerReportId: 'rep-1',
  },
  {
    alertId: 'ALT-2',
    assetId: 'AST-00002',
    zoneId: 'Z-01',
    status: 'CLAIMED',
    openedAt: '2026-11-02T06:01:05.000Z',
    triggerReportId: 'rep-2',
    claimedBy: 'op02',
    claimedAt: '2026-11-02T06:01:30.000Z',
  },
  {
    alertId: 'ALT-3',
    assetId: 'AST-00003',
    zoneId: 'Z-01',
    status: 'CLAIMED',
    openedAt: '2026-11-02T06:02:05.000Z',
    triggerReportId: 'rep-3',
    claimedBy: 'op01',
    claimedAt: '2026-11-02T06:02:30.000Z',
  },
];

function renderAlertPanel(user: AuthUser) {
  const queryClient = new QueryClient({
    defaultOptions: {
      queries: { retry: false },
      mutations: { retry: false },
    },
  });
  const invalidateSpy = vi.spyOn(queryClient, 'invalidateQueries');
  const onFocusAsset = vi.fn();

  const renderResult = render(
    <QueryClientProvider client={queryClient}>
      <AlertPanel
        zones={SAMPLE_ZONES}
        user={user}
        selectedAssetId={null}
        onFocusAsset={onFocusAsset}
      />
    </QueryClientProvider>,
  );

  return { ...renderResult, queryClient, invalidateSpy, onFocusAsset };
}

describe('AlertPanel workflow, role gating, validation, and 409 conflict handling', () => {
  afterEach(() => {
    vi.restoreAllMocks();
  });

  it('enforces OPERATOR vs SUPERVISOR vs INGEST role gating on action buttons', async () => {
    vi.spyOn(alertService, 'getAlerts').mockResolvedValue({
      items: SAMPLE_ALERTS,
      nextCursor: null,
    });

    const { unmount } = renderAlertPanel({ username: 'op01', role: 'OPERATOR' });
    await screen.findByTestId('alert-card-ALT-1');

    const alt1 = screen.getByTestId('alert-card-ALT-1');
    const alt2 = screen.getByTestId('alert-card-ALT-2');
    const alt3 = screen.getByTestId('alert-card-ALT-3');

    // OPEN alert: OPERATOR can claim
    expect(alt1.querySelector('button')?.textContent).toContain('AST-00001');
    expect(alt1).toHaveTextContent('Claim');

    // CLAIMED by op02: op01 (OPERATOR) cannot release or resolve
    expect(alt2).not.toHaveTextContent('Release');
    expect(alt2).not.toHaveTextContent('Resolve');

    // CLAIMED by op01: op01 can release and resolve
    expect(alt3).toHaveTextContent('Release');
    expect(alt3).toHaveTextContent('Resolve');

    unmount();

    // SUPERVISOR can release/resolve alerts claimed by op02
    const supView = renderAlertPanel({ username: 'sup01', role: 'SUPERVISOR' });
    await screen.findByTestId('alert-card-ALT-2');
    const supAlt2 = screen.getByTestId('alert-card-ALT-2');
    expect(supAlt2).toHaveTextContent('Release');
    expect(supAlt2).toHaveTextContent('Resolve');
    supView.unmount();
    supView.queryClient.clear();

    // INGEST cannot claim, release, or resolve any alert
    renderAlertPanel({ username: 'feed', role: 'INGEST' });
    await screen.findByTestId('alert-card-ALT-1');
    expect(screen.queryByRole('button', { name: 'Claim' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Release' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Resolve' })).not.toBeInTheDocument();
  });

  it('shows human-readable 409 ALERT_ALREADY_CLAIMED conflict banner and invalidates alerts query', async () => {
    const getAlertsSpy = vi
      .spyOn(alertService, 'getAlerts')
      .mockResolvedValueOnce({
        items: [SAMPLE_ALERTS[0]!],
        nextCursor: null,
      })
      .mockResolvedValueOnce({
        items: [
          {
            ...SAMPLE_ALERTS[0]!,
            status: 'CLAIMED',
            claimedBy: 'op02',
            claimedAt: '2026-11-02T06:00:10.000Z',
          },
        ],
        nextCursor: null,
      });

    vi.spyOn(alertService, 'claimAlert').mockRejectedValueOnce(
      new ApiError({
        type: 'about:blank',
        title: 'Conflict',
        status: 409,
        code: 'ALERT_ALREADY_CLAIMED',
        detail: 'Alert ALT-1 is already claimed by op02',
      }),
    );

    const { invalidateSpy } = renderAlertPanel({ username: 'op01', role: 'OPERATOR' });
    await screen.findByTestId('alert-card-ALT-1');

    fireEvent.click(screen.getByRole('button', { name: 'Claim' }));

    const banner = await screen.findByTestId('alert-conflict-banner');
    expect(banner).toHaveTextContent('ALERT_ALREADY_CLAIMED');
    expect(banner).toHaveTextContent('Alert ALT-1 is already claimed by op02');

    expect(invalidateSpy).toHaveBeenCalledWith({ queryKey: ['alerts'] });
    await waitFor(() => {
      expect(getAlertsSpy).toHaveBeenCalledTimes(2);
    });
    expect(screen.getByTestId('alert-card-ALT-1')).toHaveTextContent('op02');
  });

  it('validates resolution note length (1..500 non-blank chars) before calling resolveAlert', async () => {
    vi.spyOn(alertService, 'getAlerts').mockResolvedValue({
      items: [SAMPLE_ALERTS[2]!],
      nextCursor: null,
    });
    const resolveSpy = vi.spyOn(alertService, 'resolveAlert').mockResolvedValue({
      ...SAMPLE_ALERTS[2]!,
      status: 'RESOLVED',
      resolvedBy: 'op01',
      resolutionNote: 'Cleared after radio check',
    });

    renderAlertPanel({ username: 'op01', role: 'OPERATOR' });
    await screen.findByTestId('alert-card-ALT-3');

    fireEvent.click(screen.getByRole('button', { name: 'Resolve' }));
    const textarea = screen.getByLabelText('Resolution note (1–500 chars)');

    // Blank note rejected
    fireEvent.change(textarea, { target: { value: '   ' } });
    fireEvent.click(screen.getByRole('button', { name: 'Confirm Resolve' }));
    expect(
      screen.getByText('Resolution note is required (1–500 non-blank characters).'),
    ).toBeInTheDocument();
    expect(resolveSpy).not.toHaveBeenCalled();

    // > 500 chars rejected
    fireEvent.change(textarea, { target: { value: 'x'.repeat(501) } });
    fireEvent.click(screen.getByRole('button', { name: 'Confirm Resolve' }));
    expect(
      screen.getByText('Resolution note must be 500 characters or fewer (currently 501).'),
    ).toBeInTheDocument();
    expect(resolveSpy).not.toHaveBeenCalled();

    // Valid note submits trimmed text
    fireEvent.change(textarea, { target: { value: '  Cleared after radio check  ' } });
    fireEvent.click(screen.getByRole('button', { name: 'Confirm Resolve' }));

    await waitFor(() => {
      expect(resolveSpy).toHaveBeenCalledWith('ALT-3', 'Cleared after radio check');
    });
  });
});
