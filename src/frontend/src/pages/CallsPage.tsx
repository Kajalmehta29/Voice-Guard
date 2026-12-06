import { useState } from 'react';
import { Link } from 'react-router-dom';
import { useQuery } from '@tanstack/react-query';
import { ChevronLeft, ChevronRight, Plus, RefreshCw, Search } from 'lucide-react';
import { api } from '../api/client';
import type { CallStatus, ComplianceOutcome } from '../api/types';
import { CallStatusBadge, OutcomeBadge, formatDateTime } from '../components/Badges';
import { IngestCallModal } from '../components/IngestCallModal';

export function CallsPage() {
  const [status, setStatus] = useState<CallStatus | ''>('');
  const [outcome, setOutcome] = useState<ComplianceOutcome | ''>('');
  const [search, setSearch] = useState('');
  const [page, setPage] = useState(0);
  const [ingestOpen, setIngestOpen] = useState(false);

  const callsQ = useQuery({
    queryKey: ['calls', { status, outcome, search, page }],
    queryFn: () =>
      api.listCalls({
        status: status || undefined,
        outcome: outcome || undefined,
        search: search.trim() || undefined,
        page,
        size: 15,
      }),
    refetchInterval: 8_000,
  });

  const data = callsQ.data;

  return (
    <div className="space-y-5">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <div>
          <h1 className="text-2xl font-semibold tracking-tight text-ink-primary">Audited Calls</h1>
          <p className="mt-0.5 text-sm text-ink-secondary">
            Inspect ingested voice transcripts, evaluation status, and compliance outcomes.
          </p>
        </div>

        <div className="flex items-center gap-2">
          <button
            type="button"
            onClick={() => callsQ.refetch()}
            className="inline-flex items-center gap-1.5 rounded-full bg-white/85 px-3.5 py-2 text-xs font-medium text-ink-secondary shadow-card ring-1 ring-black/5 hover:bg-white"
          >
            <RefreshCw className="h-3.5 w-3.5" />
            <span>Refresh</span>
          </button>
          <button
            type="button"
            onClick={() => setIngestOpen(true)}
            className="inline-flex items-center gap-1.5 rounded-full bg-pastel-butter px-4 py-2 text-xs font-semibold text-ink-primary shadow-card hover:brightness-95"
          >
            <Plus className="h-3.5 w-3.5" />
            <span>Ingest Call</span>
          </button>
        </div>
      </div>

      {/* Filter bar */}
      <div className="vg-surface-card flex flex-wrap items-center gap-3 rounded-3xl p-4">
        <div className="relative min-w-[220px] flex-1">
          <Search className="pointer-events-none absolute left-3.5 top-1/2 h-4 w-4 -translate-y-1/2 text-ink-muted" />
          <input
            type="text"
            value={search}
            onChange={(e) => {
              setSearch(e.target.value);
              setPage(0);
            }}
            placeholder="Search external call ID…"
            className="w-full rounded-full border border-black/10 bg-white/90 py-2 pl-9 pr-4 text-xs text-ink-primary"
          />
        </div>

        <select
          aria-label="Filter by processing status"
          value={status}
          onChange={(e) => {
            setStatus(e.target.value as CallStatus | '');
            setPage(0);
          }}
          className="rounded-full border border-black/10 bg-white/90 px-3.5 py-2 text-xs font-medium text-ink-primary"
        >
          <option value="">All Statuses</option>
          <option value="COMPLETED">Completed</option>
          <option value="NEEDS_HUMAN_REVIEW">Needs Human Review</option>
          <option value="PROCESSING">Processing</option>
          <option value="QUEUED">Queued</option>
          <option value="RETRY_SCHEDULED">Retry Scheduled</option>
          <option value="DEAD_LETTERED">Dead Lettered</option>
          <option value="INGESTED">Ingested</option>
        </select>

        <select
          aria-label="Filter by compliance outcome"
          value={outcome}
          onChange={(e) => {
            setOutcome(e.target.value as ComplianceOutcome | '');
            setPage(0);
          }}
          className="rounded-full border border-black/10 bg-white/90 px-3.5 py-2 text-xs font-medium text-ink-primary"
        >
          <option value="">All Outcomes</option>
          <option value="COMPLIANT">Compliant</option>
          <option value="NON_COMPLIANT">Non-Compliant</option>
          <option value="INDETERMINATE">Indeterminate</option>
          <option value="PENDING">Pending</option>
        </select>
      </div>

      {/* Calls Table */}
      <div className="vg-surface-card overflow-hidden rounded-3xl">
        <div className="overflow-x-auto">
          <table className="w-full text-left text-xs">
            <thead className="border-b border-black/5 bg-white/60 text-[11px] font-semibold uppercase tracking-wide text-ink-muted">
              <tr>
                <th className="px-5 py-3.5">External Call ID</th>
                <th className="px-4 py-3.5">Channel / Source</th>
                <th className="px-4 py-3.5">Status</th>
                <th className="px-4 py-3.5">Outcome</th>
                <th className="px-4 py-3.5">Gen / Attempts</th>
                <th className="px-4 py-3.5">Ingested At</th>
                <th className="px-5 py-3.5 text-right">Action</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-black/5">
              {callsQ.isLoading ? (
                <tr>
                  <td colSpan={7} className="px-5 py-10 text-center text-ink-muted">
                    Loading audited calls…
                  </td>
                </tr>
              ) : (data?.content ?? []).length === 0 ? (
                <tr>
                  <td colSpan={7} className="px-5 py-10 text-center text-ink-muted">
                    No calls match the selected filters.
                  </td>
                </tr>
              ) : (
                (data?.content ?? []).map((call) => (
                  <tr key={call.callId} className="transition hover:bg-white/70">
                    <td className="px-5 py-3.5">
                      <Link
                        to={`/calls/${call.callId}`}
                        className="font-mono text-xs font-semibold text-ink-primary hover:text-status-reviewText hover:underline"
                      >
                        {call.externalCallId}
                      </Link>
                      <div className="text-[11px] text-ink-muted">{call.tenantId}</div>
                    </td>
                    <td className="px-4 py-3.5 text-ink-secondary">
                      <div>{call.channel || 'VOICE'}</div>
                      <div className="text-[11px] text-ink-muted">{call.sourceSystem}</div>
                    </td>
                    <td className="px-4 py-3.5">
                      <CallStatusBadge status={call.status} />
                    </td>
                    <td className="px-4 py-3.5">
                      <OutcomeBadge outcome={call.complianceOutcome} />
                    </td>
                    <td className="px-4 py-3.5 font-mono text-ink-secondary">
                      gen {call.processingGeneration} · #{call.attemptCount}
                    </td>
                    <td className="px-4 py-3.5 text-ink-secondary">
                      {formatDateTime(call.ingestedAt)}
                    </td>
                    <td className="px-5 py-3.5 text-right">
                      <Link
                        to={`/calls/${call.callId}`}
                        className="rounded-full bg-pastel-lavender/70 px-3 py-1 text-xs font-medium text-status-reviewText hover:bg-pastel-lavender"
                      >
                        Inspect
                      </Link>
                    </td>
                  </tr>
                ))
              )}
            </tbody>
          </table>
        </div>

        {/* Pagination */}
        {data && (
          <div className="flex items-center justify-between border-t border-black/5 px-5 py-3 text-xs text-ink-secondary">
            <span>
              Page <strong>{data.page + 1}</strong> of <strong>{Math.max(1, data.totalPages)}</strong>{' '}
              ({data.totalElements} total calls)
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

      <IngestCallModal open={ingestOpen} onClose={() => setIngestOpen(false)} />
    </div>
  );
}
