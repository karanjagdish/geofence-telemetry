import { useState } from 'react';
import type { FormEvent } from 'react';
import { CheckCircle2, ChevronDown, ChevronUp, Crosshair, Hand, RotateCcw } from 'lucide-react';
import {
  MAX_RESOLUTION_NOTE_LENGTH,
  useAlertAudit,
  validateResolutionNote,
} from '../../hooks/useAlerts';
import type { Alert, AuthUser } from '../../types/api';
import styles from './AlertCard.module.css';

export interface AlertCardProps {
  alert: Alert;
  zoneName?: string;
  user: AuthUser | null;
  isSelectedAsset: boolean;
  isBusy: boolean;
  onFocusAsset: (alert: Alert) => void;
  onClaim: (alertId: string) => void;
  onRelease: (alertId: string) => void;
  onResolve: (alertId: string, note: string) => Promise<void>;
}

function formatTimestamp(iso: string | null | undefined): string {
  if (!iso) return '—';
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) return iso;
  return date.toISOString().replace('T', ' ').slice(0, 19) + 'Z';
}

export function AlertCard({
  alert,
  zoneName,
  user,
  isSelectedAsset,
  isBusy,
  onFocusAsset,
  onClaim,
  onRelease,
  onResolve,
}: AlertCardProps) {
  const [resolveOpen, setResolveOpen] = useState(false);
  const [note, setNote] = useState('');
  const [validationError, setValidationError] = useState<string | null>(null);
  const [auditOpen, setAuditOpen] = useState(false);

  const auditQuery = useAlertAudit(alert.alertId, auditOpen);

  const canOperate = user?.role === 'OPERATOR' || user?.role === 'SUPERVISOR';
  const canClaim = canOperate && alert.status === 'OPEN';
  const canManageClaimed =
    canOperate &&
    alert.status === 'CLAIMED' &&
    (user?.role === 'SUPERVISOR' || alert.claimedBy === user?.username);

  const statusClass =
    alert.status === 'OPEN'
      ? styles.statusOpen
      : alert.status === 'CLAIMED'
        ? styles.statusClaimed
        : styles.statusResolved;

  const noteInputId = `resolve-note-${alert.alertId}`;
  const noteErrorId = `resolve-error-${alert.alertId}`;

  async function handleResolveSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const error = validateResolutionNote(note);
    if (error) {
      setValidationError(error);
      return;
    }
    setValidationError(null);
    try {
      await onResolve(alert.alertId, note.trim());
      setNote('');
      setResolveOpen(false);
    } catch {
      // Conflict / API errors are surfaced inline by AlertPanel.
    }
  }

  return (
    <article
      className={`${styles.card} ${isSelectedAsset ? styles.cardSelected : ''}`}
      data-testid={`alert-card-${alert.alertId}`}
      aria-label={`Alert ${alert.alertId} for ${alert.assetId}`}
    >
      <div className={styles.headerRow}>
        <button
          type="button"
          className={styles.focusBtn}
          onClick={() => onFocusAsset(alert)}
          aria-label={`Focus asset ${alert.assetId} on map for alert ${alert.alertId}`}
        >
          <Crosshair size={14} aria-hidden="true" />
          <span className={styles.assetId}>{alert.assetId}</span>
          <span className={styles.alertId}>{alert.alertId}</span>
        </button>

        <span className={`${styles.statusBadge} ${statusClass}`}>{alert.status}</span>
      </div>

      <dl className={styles.meta}>
        <div className={styles.metaItem}>
          <dt>Zone</dt>
          <dd>
            {alert.zoneId}
            {zoneName ? ` · ${zoneName}` : ''}
          </dd>
        </div>
        <div className={styles.metaItem}>
          <dt>Opened</dt>
          <dd className={styles.mono}>{formatTimestamp(alert.openedAt)}</dd>
        </div>
        {alert.claimedBy && (
          <div className={styles.metaItem}>
            <dt>Owner</dt>
            <dd>{alert.claimedBy}</dd>
          </div>
        )}
        {alert.resolvedBy && (
          <div className={styles.metaItem}>
            <dt>Resolved By</dt>
            <dd>{alert.resolvedBy}</dd>
          </div>
        )}
      </dl>

      {alert.resolutionNote && (
        <p className={styles.resolutionNote}>
          <strong>Note:</strong> {alert.resolutionNote}
        </p>
      )}

      <div className={styles.actions}>
        {canClaim && (
          <button
            type="button"
            className={`${styles.actionBtn} ${styles.claimBtn}`}
            disabled={isBusy}
            onClick={() => onClaim(alert.alertId)}
          >
            <Hand size={14} aria-hidden="true" />
            <span>Claim</span>
          </button>
        )}

        {canManageClaimed && (
          <>
            <button
              type="button"
              className={styles.actionBtn}
              disabled={isBusy}
              onClick={() => onRelease(alert.alertId)}
            >
              <RotateCcw size={14} aria-hidden="true" />
              <span>Release</span>
            </button>
            <button
              type="button"
              className={`${styles.actionBtn} ${styles.resolveBtn}`}
              disabled={isBusy}
              aria-expanded={resolveOpen}
              onClick={() => {
                setResolveOpen((prev) => !prev);
                setValidationError(null);
              }}
            >
              <CheckCircle2 size={14} aria-hidden="true" />
              <span>Resolve</span>
            </button>
          </>
        )}

        <button
          type="button"
          className={styles.auditToggleBtn}
          aria-expanded={auditOpen}
          onClick={() => setAuditOpen((prev) => !prev)}
        >
          {auditOpen ? (
            <ChevronUp size={14} aria-hidden="true" />
          ) : (
            <ChevronDown size={14} aria-hidden="true" />
          )}
          <span>Audit</span>
        </button>
      </div>

      {resolveOpen && canManageClaimed && (
        <form className={styles.resolveForm} onSubmit={handleResolveSubmit} noValidate>
          <div className={styles.resolveHeader}>
            <label htmlFor={noteInputId} className={styles.resolveLabel}>
              Resolution note (1–500 chars)
            </label>
            <span className={styles.charCount}>
              {note.length}/{MAX_RESOLUTION_NOTE_LENGTH}
            </span>
          </div>
          <textarea
            id={noteInputId}
            rows={2}
            value={note}
            onChange={(e) => {
              setNote(e.target.value);
              if (validationError) {
                setValidationError(validateResolutionNote(e.target.value));
              }
            }}
            className={styles.noteInput}
            placeholder="Describe verification or clearance action..."
            aria-invalid={validationError !== null}
            aria-describedby={validationError ? noteErrorId : undefined}
            disabled={isBusy}
          />
          {validationError && (
            <p id={noteErrorId} className={styles.validationError} role="alert">
              {validationError}
            </p>
          )}
          <div className={styles.resolveActions}>
            <button
              type="submit"
              className={`${styles.actionBtn} ${styles.resolveBtn}`}
              disabled={isBusy}
            >
              Confirm Resolve
            </button>
            <button
              type="button"
              className={styles.actionBtn}
              disabled={isBusy}
              onClick={() => {
                setResolveOpen(false);
                setValidationError(null);
              }}
            >
              Cancel
            </button>
          </div>
        </form>
      )}

      {auditOpen && (
        <div className={styles.auditPanel} aria-label={`Audit trail for ${alert.alertId}`}>
          {auditQuery.isLoading && <p className={styles.auditHint}>Loading audit trail…</p>}
          {auditQuery.isError && (
            <p className={styles.auditError}>Unable to load audit entries.</p>
          )}
          {auditQuery.data && (
            <ol className={styles.auditList}>
              {auditQuery.data.items.map((entry, idx) => (
                <li key={`${entry.at}-${entry.action}-${idx}`} className={styles.auditRow}>
                  <span className={styles.auditAction}>{entry.action}</span>
                  <span className={styles.auditActor}>{entry.actor}</span>
                  <span className={styles.auditTime}>{formatTimestamp(entry.at)}</span>
                </li>
              ))}
            </ol>
          )}
        </div>
      )}
    </article>
  );
}
