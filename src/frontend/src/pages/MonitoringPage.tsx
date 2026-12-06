import { useState } from 'react';
import { Link } from 'react-router-dom';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import {
  Activity,
  Cpu,
  Database,
  RefreshCw,
  RotateCcw,
  Trash2,
} from 'lucide-react';
import { ApiError, api } from '../api/client';
import { useAuth } from '../auth/AuthContext';
import { formatDateTime } from '../components/Badges';

export function MonitoringPage() {
  const { isAdmin, canReview } = useAuth();
  const queryClient = useQueryClient();

  const [retentionDays, setRetentionDays] = useState(30);
  const [opsBanner, setOpsBanner] = useState<string | null>(null);

  const queueQ = useQuery({
    queryKey: ['monitoring', 'queue'],
    queryFn: api.getQueueMetrics,
    refetchInterval: 5_000,
  });
  const workersQ = useQuery({
    queryKey: ['monitoring', 'workers'],
    queryFn: api.getWorkers,
    refetchInterval: 5_000,
  });
  const latencyQ = useQuery({
    queryKey: ['monitoring', 'latency'],
    queryFn: api.getLatencyMetrics,
    refetchInterval: 10_000,
  });
  const dlqQ = useQuery({
    queryKey: ['monitoring', 'dlq'],
    queryFn: () => api.listDlqJobs({ page: 0, size: 20 }),
    enabled: canReview,
    refetchInterval: 10_000,
  });

  const requeueMut = useMutation({
    mutationFn: (jobId: string) => api.requeueDlqJob(jobId),
    onSuccess: (job) => {
      setOpsBanner(`Requeued DLQ job ${job.id.slice(0, 8)}… for call ${job.callId.slice(0, 8)}…`);
      queryClient.invalidateQueries({ queryKey: ['monitoring'] });
    },
    onError: (err) => {
      setOpsBanner(err instanceof ApiError ? err.message : 'Failed to requeue DLQ job.');
    },
  });

  const purgeMut = useMutation({
    mutationFn: () => api.purgeRawTranscripts(retentionDays),
    onSuccess: (res) => {
      setOpsBanner(
        `Retention purge complete: cleared ${res.purgedTurns} raw turn(s) across ${res.purgedCalls} call(s) older than ${res.retentionDays} days.`
      );
      queryClient.invalidateQueries({ queryKey: ['audit-logs'] });
    },
    onError: (err) => {
      setOpsBanner(err instanceof ApiError ? err.message : 'Retention purge failed.');
    },
  });

  const queue = queueQ.data;
  const workers = workersQ.data ?? [];
  const latency = latencyQ.data;
  const dlqJobs = dlqQ.data?.content ?? [];

  return (
    <div className="space-y-5">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <div>
          <h1 className="text-2xl font-semibold tracking-tight text-ink-primary">
            System Monitoring &amp; DLQ Operations
          </h1>
          <p className="mt-0.5 text-sm text-ink-secondary">
            Live Redis Streams backlog, transactional outbox health, worker liveness, latency percentiles, and dead-letter recovery.
          </p>
        </div>

        <button
          type="button"
          onClick={() => {
            queueQ.refetch();
            workersQ.refetch();
            latencyQ.refetch();
            if (canReview) dlqQ.refetch();
          }}
          className="inline-flex items-center gap-1.5 rounded-full bg-white/85 px-3.5 py-2 text-xs font-medium text-ink-secondary shadow-card ring-1 ring-black/5 hover:bg-white"
        >
          <RefreshCw className="h-3.5 w-3.5" />
          <span>Refresh</span>
        </button>
      </div>

      {opsBanner && (
        <div className="rounded-2xl bg-pastel-mint/70 px-4 py-3 text-xs font-medium text-status-compliantText">
          {opsBanner}
        </div>
      )}

      {/* Top Queue & Latency KPI Cards */}
      <div className="grid grid-cols-1 gap-4 sm:grid-cols-2 lg:grid-cols-4">
        <div className="vg-surface-card rounded-3xl p-5">
          <div className="flex items-center justify-between text-xs font-medium text-ink-secondary">
            <span>Redis Stream Backlog</span>
            <Activity className="h-4 w-4 text-ink-muted" />
          </div>
          <div className="mt-2 flex items-baseline gap-2">
            <span className="text-3xl font-bold text-ink-primary">
              {queue?.consumerGroupPending ?? 0}
            </span>
            <span
              className={`rounded-full px-2 py-0.5 text-[11px] font-semibold ${
                queue?.redisReachable
                  ? 'bg-pastel-mint text-status-compliantText'
                  : 'bg-pastel-rose text-severity-criticalText'
              }`}
            >
              {queue?.redisReachable ? 'Redis UP' : 'Redis DOWN'}
            </span>
          </div>
          <p className="mt-2 text-xs text-ink-muted">
            Stream length: {queue?.streamLength ?? 0} · DLQ stream: {queue?.redisDlqStreamLength ?? 0}
          </p>
        </div>

        <div className="vg-surface-card rounded-3xl p-5">
          <div className="flex items-center justify-between text-xs font-medium text-ink-secondary">
            <span>Transactional Outbox</span>
            <Database className="h-4 w-4 text-ink-muted" />
          </div>
          <div className="mt-2 flex items-baseline gap-2">
            <span className="text-3xl font-bold text-ink-primary">{queue?.outboxPending ?? 0}</span>
            <span className="rounded-full bg-pastel-powder px-2 py-0.5 text-[11px] font-semibold text-severity-lowText">
              pending
            </span>
          </div>
          <p className="mt-2 text-xs text-ink-muted">
            Published: {queue?.outboxPublished ?? 0} · Failed: {queue?.outboxFailed ?? 0}
          </p>
        </div>

        <div className="vg-surface-card rounded-3xl p-5">
          <div className="flex items-center justify-between text-xs font-medium text-ink-secondary">
            <span>Latency Percentiles</span>
            <Cpu className="h-4 w-4 text-ink-muted" />
          </div>
          <div className="mt-2 flex items-baseline gap-2">
            <span className="text-3xl font-bold text-ink-primary">
              {latency?.p95TotalLatencyMs != null ? `${Math.round(latency.p95TotalLatencyMs)}ms` : '—'}
            </span>
            <span className="rounded-full bg-pastel-butter px-2 py-0.5 text-[11px] font-semibold text-severity-mediumText">
              P95
            </span>
          </div>
          <p className="mt-2 text-xs text-ink-muted">
            P50: {latency?.p50TotalLatencyMs != null ? `${Math.round(latency.p50TotalLatencyMs)}ms` : '—'} · P99:{' '}
            {latency?.p99TotalLatencyMs != null ? `${Math.round(latency.p99TotalLatencyMs)}ms` : '—'}
          </p>
        </div>

        <div className="vg-surface-card rounded-3xl p-5">
          <div className="flex items-center justify-between text-xs font-medium text-ink-secondary">
            <span>Dead Letter Jobs</span>
            <RotateCcw className="h-4 w-4 text-severity-criticalText" />
          </div>
          <div className="mt-2 flex items-baseline gap-2">
            <span className="text-3xl font-bold text-ink-primary">{queue?.dlqOpenJobs ?? 0}</span>
            <span className="rounded-full bg-pastel-rose px-2 py-0.5 text-[11px] font-semibold text-severity-criticalText">
              open
            </span>
          </div>
          <p className="mt-2 text-xs text-ink-muted">Requeued: {queue?.dlqRequeuedJobs ?? 0}</p>
        </div>
      </div>

      {/* Workers & AI Status Breakdown */}
      <div className="grid grid-cols-1 gap-5 lg:grid-cols-12">
        <section className="vg-surface-card rounded-3xl p-6 lg:col-span-8">
          <h2 className="text-base font-semibold text-ink-primary">Worker Heartbeats</h2>
          <div className="mt-3 overflow-x-auto">
            <table className="w-full text-left text-xs">
              <thead className="border-b border-black/5 text-[11px] uppercase tracking-wide text-ink-muted">
                <tr>
                  <th className="pb-2.5">Worker ID</th>
                  <th className="pb-2.5">Status</th>
                  <th className="pb-2.5">Active</th>
                  <th className="pb-2.5">Processed</th>
                  <th className="pb-2.5">Failed</th>
                  <th className="pb-2.5 text-right">Last Heartbeat</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-black/5">
                {workers.length === 0 ? (
                  <tr>
                    <td colSpan={6} className="py-8 text-center text-ink-muted">
                      No worker heartbeats recorded yet.
                    </td>
                  </tr>
                ) : (
                  workers.map((w) => (
                    <tr key={w.workerId}>
                      <td className="py-2.5 font-mono font-medium text-ink-primary">
                        {w.workerId}
                        <div className="text-[10px] text-ink-muted">{w.hostname}</div>
                      </td>
                      <td className="py-2.5">
                        <span
                          className={`rounded-full px-2.5 py-0.5 text-[11px] font-semibold ${
                            w.stale
                              ? 'bg-pastel-peach text-severity-highText'
                              : w.status === 'ACTIVE'
                                ? 'bg-pastel-mint text-status-compliantText'
                                : 'bg-canvas-subtle text-ink-muted'
                          }`}
                        >
                          {w.stale ? 'STALE' : w.status}
                        </span>
                      </td>
                      <td className="py-2.5 font-mono">{w.activeJobs}</td>
                      <td className="py-2.5 font-mono">{w.processedCount}</td>
                      <td className="py-2.5 font-mono">{w.failedCount}</td>
                      <td className="py-2.5 text-right text-ink-secondary">
                        {formatDateTime(w.lastHeartbeatAt)}
                      </td>
                    </tr>
                  ))
                )}
              </tbody>
            </table>
          </div>
        </section>

        <section className="vg-surface-card flex flex-col justify-between rounded-3xl p-6 lg:col-span-4">
          <div>
            <h2 className="text-base font-semibold text-ink-primary">AI Evaluation Outcomes</h2>
            <p className="mt-0.5 text-xs text-ink-muted">
              Breakdown across {latency?.executionCount ?? 0} total executions
            </p>
            <div className="mt-4 space-y-2">
              {Object.entries(latency?.aiStatusBreakdown ?? {}).length === 0 ? (
                <p className="text-xs text-ink-muted">No executions recorded yet.</p>
              ) : (
                Object.entries(latency?.aiStatusBreakdown ?? {}).map(([k, v]) => (
                  <div
                    key={k}
                    className="flex items-center justify-between rounded-2xl bg-white/80 px-3.5 py-2 text-xs ring-1 ring-black/5"
                  >
                    <span className="font-mono font-medium text-ink-primary">{k}</span>
                    <span className="font-mono font-semibold text-status-reviewText">{v}</span>
                  </div>
                ))
              )}
            </div>
          </div>

          {isAdmin && (
            <div className="mt-5 border-t border-black/5 pt-4">
              <div className="text-xs font-semibold text-ink-primary">
                Raw-Transcript Retention Purge
              </div>
              <p className="mt-0.5 text-[11px] text-ink-muted">
                Nulls <code className="font-mono">call_turns.raw_text</code> while preserving redacted
                text and violations.
              </p>
              <div className="mt-2.5 flex items-center gap-2">
                <input
                  type="number"
                  min={0}
                  max={3650}
                  value={retentionDays}
                  onChange={(e) => setRetentionDays(Number(e.target.value))}
                  aria-label="Retention days"
                  className="w-20 rounded-full border border-black/10 bg-white px-3 py-1.5 text-xs font-mono"
                />
                <span className="text-xs text-ink-muted">days</span>
                <button
                  type="button"
                  disabled={purgeMut.isPending}
                  onClick={() => purgeMut.mutate()}
                  className="ml-auto inline-flex items-center gap-1 rounded-full bg-pastel-peach px-3.5 py-1.5 text-xs font-semibold text-severity-highText hover:brightness-95"
                >
                  <Trash2 className="h-3.5 w-3.5" />
                  <span>{purgeMut.isPending ? 'Purging…' : 'Run Purge'}</span>
                </button>
              </div>
            </div>
          )}
        </section>
      </div>

      {/* Dead Letter Queue Table (ADMIN & REVIEWER) */}
      {canReview && (
        <section className="vg-surface-card rounded-3xl p-6">
          <h2 className="text-base font-semibold text-ink-primary">Dead Letter Queue (DLQ)</h2>
          <p className="mt-0.5 text-xs text-ink-muted">
            Failure reasons are strictly sanitized before storage and display.
          </p>

          <div className="mt-4 overflow-x-auto">
            <table className="w-full text-left text-xs">
              <thead className="border-b border-black/5 text-[11px] uppercase tracking-wide text-ink-muted">
                <tr>
                  <th className="pb-2.5">Call</th>
                  <th className="pb-2.5">Category</th>
                  <th className="pb-2.5">Sanitized Reason</th>
                  <th className="pb-2.5">Attempts</th>
                  <th className="pb-2.5">Status</th>
                  <th className="pb-2.5 text-right">Action</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-black/5">
                {dlqJobs.length === 0 ? (
                  <tr>
                    <td colSpan={6} className="py-8 text-center text-ink-muted">
                      Dead letter queue is empty.
                    </td>
                  </tr>
                ) : (
                  dlqJobs.map((job) => (
                    <tr key={job.id}>
                      <td className="py-3 pr-2 font-mono">
                        <Link
                          to={`/calls/${job.callId}`}
                          className="text-status-reviewText hover:underline"
                        >
                          {job.callId.slice(0, 8)}…
                        </Link>
                      </td>
                      <td className="py-3 pr-2 font-mono text-ink-primary">{job.errorCategory}</td>
                      <td className="py-3 pr-2 text-ink-secondary">{job.failureReason}</td>
                      <td className="py-3 pr-2 font-mono">{job.attemptCount}</td>
                      <td className="py-3 pr-2">
                        <span
                          className={`rounded-full px-2.5 py-0.5 text-[11px] font-semibold ${
                            job.status === 'OPEN'
                              ? 'bg-pastel-rose text-severity-criticalText'
                              : 'bg-pastel-mint text-status-compliantText'
                          }`}
                        >
                          {job.status}
                        </span>
                      </td>
                      <td className="py-3 text-right">
                        {isAdmin && job.status === 'OPEN' ? (
                          <button
                            type="button"
                            disabled={requeueMut.isPending}
                            onClick={() => requeueMut.mutate(job.id)}
                            className="rounded-full bg-pastel-butter px-3 py-1 text-xs font-semibold text-ink-primary shadow-card hover:brightness-95"
                          >
                            Requeue
                          </button>
                        ) : (
                          <span className="text-ink-muted">—</span>
                        )}
                      </td>
                    </tr>
                  ))
                )}
              </tbody>
            </table>
          </div>
        </section>
      )}
    </div>
  );
}
