import { useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { ChevronLeft, ChevronRight, RefreshCw } from 'lucide-react';
import { api } from '../api/client';
import { formatDateTime } from '../components/Badges';

export function AuditLogsPage() {
  const [entityType, setEntityType] = useState('');
  const [action, setAction] = useState('');
  const [actorRole, setActorRole] = useState('');
  const [page, setPage] = useState(0);

  const logsQ = useQuery({
    queryKey: ['audit-logs', { entityType, action, actorRole, page }],
    queryFn: () =>
      api.listAuditLogs({
        entityType: entityType || undefined,
        action: action.trim() || undefined,
        actorRole: actorRole || undefined,
        page,
        size: 20,
      }),
  });

  const data = logsQ.data;

  return (
    <div className="space-y-5">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <div>
          <h1 className="text-2xl font-semibold tracking-tight text-ink-primary">
            Immutable System Audit Logs
          </h1>
          <p className="mt-0.5 text-sm text-ink-secondary">
            Append-only governance trail protected by PostgreSQL triggers (no raw transcripts or credentials stored).
          </p>
        </div>

        <button
          type="button"
          onClick={() => logsQ.refetch()}
          className="inline-flex items-center gap-1.5 rounded-full bg-white/85 px-3.5 py-2 text-xs font-medium text-ink-secondary shadow-card ring-1 ring-black/5 hover:bg-white"
        >
          <RefreshCw className="h-3.5 w-3.5" />
          <span>Refresh</span>
        </button>
      </div>

      {/* Filters */}
      <div className="vg-surface-card flex flex-wrap items-center gap-3 rounded-3xl p-4">
        <select
          aria-label="Filter by entity type"
          value={entityType}
          onChange={(e) => {
            setEntityType(e.target.value);
            setPage(0);
          }}
          className="rounded-full border border-black/10 bg-white/90 px-3.5 py-2 text-xs font-medium text-ink-primary"
        >
          <option value="">All Entities</option>
          <option value="AUDIT_CALL">AUDIT_CALL</option>
          <option value="VIOLATION">VIOLATION</option>
          <option value="POLICY">POLICY</option>
          <option value="DEAD_LETTER_JOB">DEAD_LETTER_JOB</option>
          <option value="RETENTION_POLICY">RETENTION_POLICY</option>
        </select>

        <select
          aria-label="Filter by actor role"
          value={actorRole}
          onChange={(e) => {
            setActorRole(e.target.value);
            setPage(0);
          }}
          className="rounded-full border border-black/10 bg-white/90 px-3.5 py-2 text-xs font-medium text-ink-primary"
        >
          <option value="">All Actor Roles</option>
          <option value="ADMIN">ADMIN</option>
          <option value="REVIEWER">REVIEWER</option>
          <option value="AUDITOR">AUDITOR</option>
          <option value="INGESTION_CLIENT">INGESTION_CLIENT</option>
          <option value="SYSTEM_WORKER">SYSTEM_WORKER</option>
          <option value="SYSTEM_SEED">SYSTEM_SEED</option>
        </select>

        <input
          type="text"
          value={action}
          onChange={(e) => {
            setAction(e.target.value);
            setPage(0);
          }}
          placeholder="Exact action (e.g. VIOLATION_REVIEWED)"
          className="min-w-[240px] rounded-full border border-black/10 bg-white/90 px-4 py-2 text-xs font-mono text-ink-primary"
        />
      </div>

      {/* Table */}
      <div className="vg-surface-card overflow-hidden rounded-3xl">
        <div className="overflow-x-auto">
          <table className="w-full text-left text-xs">
            <thead className="border-b border-black/5 bg-white/60 text-[11px] font-semibold uppercase tracking-wide text-ink-muted">
              <tr>
                <th className="px-5 py-3.5">Timestamp</th>
                <th className="px-4 py-3.5">Action</th>
                <th className="px-4 py-3.5">Entity</th>
                <th className="px-4 py-3.5">Actor</th>
                <th className="px-5 py-3.5">State Delta</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-black/5">
              {logsQ.isLoading ? (
                <tr>
                  <td colSpan={5} className="px-5 py-10 text-center text-ink-muted">
                    Loading audit logs…
                  </td>
                </tr>
              ) : (data?.content ?? []).length === 0 ? (
                <tr>
                  <td colSpan={5} className="px-5 py-10 text-center text-ink-muted">
                    No audit logs match the selected filters.
                  </td>
                </tr>
              ) : (
                (data?.content ?? []).map((log) => (
                  <tr key={log.id} className="hover:bg-white/65">
                    <td className="whitespace-nowrap px-5 py-3 text-ink-secondary">
                      {formatDateTime(log.createdAt)}
                    </td>
                    <td className="px-4 py-3">
                      <span className="rounded-full bg-pastel-lavender/70 px-2.5 py-0.5 font-mono text-[11px] font-semibold text-status-reviewText">
                        {log.action}
                      </span>
                    </td>
                    <td className="px-4 py-3 font-mono text-[11px] text-ink-primary">
                      <div>{log.entityType}</div>
                      <div className="text-ink-muted">{log.entityId.slice(0, 18)}</div>
                    </td>
                    <td className="px-4 py-3">
                      <div className="font-medium text-ink-primary">{log.actorId}</div>
                      <div className="text-[11px] text-ink-muted">{log.actorRole}</div>
                    </td>
                    <td className="max-w-sm px-5 py-3 font-mono text-[11px] text-ink-secondary">
                      {log.afterState ? JSON.stringify(log.afterState) : '—'}
                    </td>
                  </tr>
                ))
              )}
            </tbody>
          </table>
        </div>

        {data && (
          <div className="flex items-center justify-between border-t border-black/5 px-5 py-3 text-xs text-ink-secondary">
            <span>
              Page <strong>{data.page + 1}</strong> of <strong>{Math.max(1, data.totalPages)}</strong>{' '}
              ({data.totalElements} entries)
            </span>
            <div className="flex items-center gap-2">
              <button
                type="button"
                disabled={page === 0}
                onClick={() => setPage((p) => Math.max(0, p - 1))}
                className="inline-flex items-center gap-1 rounded-full bg-white px-3 py-1 ring-1 ring-black/10 disabled:opacity-40"
              >
                <ChevronLeft className="h-3.5 w-3.5" />
                <span>Prev</span>
              </button>
              <button
                type="button"
                disabled={!data.hasNext}
                onClick={() => setPage((p) => p + 1)}
                className="inline-flex items-center gap-1 rounded-full bg-white px-3 py-1 ring-1 ring-black/10 disabled:opacity-40"
              >
                <span>Next</span>
                <ChevronRight className="h-3.5 w-3.5" />
              </button>
            </div>
          </div>
        )}
      </div>
    </div>
  );
}
