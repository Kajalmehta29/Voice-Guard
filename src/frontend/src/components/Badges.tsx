import type {
  CallStatus,
  ComplianceOutcome,
  DetectionSource,
  PolicySeverity,
  ReviewStatus,
} from '../api/types';
import { SEVERITY_STYLES } from '../theme/tokens';

export function SeverityBadge({ severity }: { severity: PolicySeverity }) {
  const s = SEVERITY_STYLES[severity];
  return (
    <span
      className="inline-flex items-center rounded-full px-2.5 py-0.5 text-xs font-semibold tracking-tight"
      style={{ backgroundColor: s.bg, color: s.text, border: `1px solid ${s.border}` }}
    >
      {s.label}
    </span>
  );
}

export function OutcomeBadge({ outcome }: { outcome: ComplianceOutcome }) {
  const styles: Record<ComplianceOutcome, { bg: string; text: string; label: string }> = {
    COMPLIANT: { bg: '#BCE4CB', text: '#145331', label: 'Compliant' },
    NON_COMPLIANT: { bg: '#EABFD0', text: '#7A1637', label: 'Non-Compliant' },
    INDETERMINATE: { bg: '#DCD0FF', text: '#3F2483', label: 'Indeterminate' },
    PENDING: { bg: '#B8D8F2', text: '#164268', label: 'Pending' },
  };
  const s = styles[outcome];
  return (
    <span
      className="inline-flex items-center rounded-full px-2.5 py-0.5 text-xs font-semibold"
      style={{ backgroundColor: s.bg, color: s.text }}
    >
      {s.label}
    </span>
  );
}

export function CallStatusBadge({ status }: { status: CallStatus }) {
  const styles: Record<CallStatus, { bg: string; text: string; label: string }> = {
    COMPLETED: { bg: '#BCE4CB', text: '#145331', label: 'Completed' },
    NEEDS_HUMAN_REVIEW: { bg: '#DCD0FF', text: '#3F2483', label: 'Human Review' },
    DEAD_LETTERED: { bg: '#EABFD0', text: '#7A1637', label: 'Dead Lettered' },
    RETRY_SCHEDULED: { bg: '#FFCBAF', text: '#7C3210', label: 'Retry Scheduled' },
    PROCESSING: { bg: '#F4D98D', text: '#5F4605', label: 'Processing' },
    QUEUED: { bg: '#B8D8F2', text: '#164268', label: 'Queued' },
    INGESTED: { bg: '#E8E6DF', text: '#374151', label: 'Ingested' },
  };
  const s = styles[status];
  return (
    <span
      className="inline-flex items-center rounded-full px-2.5 py-0.5 text-xs font-medium"
      style={{ backgroundColor: s.bg, color: s.text }}
    >
      {s.label}
    </span>
  );
}

export function ReviewStatusBadge({ status }: { status: ReviewStatus }) {
  const styles: Record<ReviewStatus, { bg: string; text: string; label: string }> = {
    OPEN: { bg: '#FFCBAF', text: '#7C3210', label: 'Open' },
    IN_REVIEW: { bg: '#DCD0FF', text: '#3F2483', label: 'In Review' },
    CONFIRMED: { bg: '#EABFD0', text: '#7A1637', label: 'Confirmed' },
    DISMISSED: { bg: '#E8E6DF', text: '#4B5565', label: 'Dismissed' },
    ESCALATED: { bg: '#F4D98D', text: '#5F4605', label: 'Escalated' },
    RESOLVED: { bg: '#BCE4CB', text: '#145331', label: 'Resolved' },
  };
  const s = styles[status];
  return (
    <span
      className="inline-flex items-center rounded-full px-2.5 py-0.5 text-xs font-semibold"
      style={{ backgroundColor: s.bg, color: s.text }}
    >
      {s.label}
    </span>
  );
}

export function DetectionSourceBadge({ source }: { source: DetectionSource }) {
  const isDet = source === 'DETERMINISTIC';
  return (
    <span
      className="inline-flex items-center rounded-full px-2.5 py-0.5 text-xs font-medium"
      style={{
        backgroundColor: isDet ? '#B8D8F2' : '#DCD0FF',
        color: isDet ? '#164268' : '#3F2483',
      }}
    >
      {isDet ? 'Deterministic' : 'AI Contextual'}
    </span>
  );
}

export function formatRelativeTime(iso: string | null | undefined): string {
  if (!iso) return '—';
  const ts = new Date(iso).getTime();
  if (Number.isNaN(ts)) return '—';
  const diffSec = Math.floor((Date.now() - ts) / 1000);
  if (diffSec < 60) return `${Math.max(0, diffSec)}s ago`;
  if (diffSec < 3600) return `${Math.floor(diffSec / 60)}m ago`;
  if (diffSec < 86400) return `${Math.floor(diffSec / 3600)}h ago`;
  return new Date(iso).toLocaleDateString();
}

export function formatDateTime(iso: string | null | undefined): string {
  if (!iso) return '—';
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return '—';
  return d.toLocaleString(undefined, {
    month: 'short',
    day: 'numeric',
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit',
  });
}

export function formatPercent(ratio: number | null | undefined): string {
  if (ratio === null || ratio === undefined) return 'N/A';
  return `${(ratio * 100).toFixed(1)}%`;
}
