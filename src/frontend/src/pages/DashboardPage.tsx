import { useState } from 'react';
import { Link } from 'react-router-dom';
import { useQuery } from '@tanstack/react-query';
import { motion } from 'framer-motion';
import {
  Activity,
  ArrowUpRight,
  CheckCircle2,
  Circle,
  Clock,
  FileSearch,
  Plus,
  RefreshCw,
  ShieldAlert,
} from 'lucide-react';
import {
  Bar,
  BarChart,
  Cell,
  ResponsiveContainer,
  Tooltip,
  XAxis,
  YAxis,
} from 'recharts';
import { api } from '../api/client';
import { useAuth } from '../auth/AuthContext';
import {
  CallStatusBadge,
  OutcomeBadge,
  formatPercent,
  formatRelativeTime,
} from '../components/Badges';
import { IngestCallModal } from '../components/IngestCallModal';
import { CHART_SERIES_COLORS, PASTEL_PALETTE } from '../theme/tokens';

function CompliancePulseGauge({
  complianceRate,
  completedCalls,
  policies,
}: {
  complianceRate: number | null;
  completedCalls: number;
  policies: Array<{ code: string; name: string; active: boolean; violationCount: number }>;
}) {
  const pct = complianceRate !== null ? Math.round(complianceRate * 100) : null;
  const clamped = complianceRate !== null ? Math.max(0, Math.min(1, complianceRate)) : 0;
  // Semi-circle arc length (radius 76, PI * 76 ≈ 238.76)
  const arcLen = Math.PI * 76;
  const filledLen = arcLen * clamped;

  return (
    <div className="vg-surface-card flex flex-col justify-between rounded-3xl p-6">
      <div className="flex items-center justify-between">
        <div>
          <h2 className="text-base font-semibold text-ink-primary">Compliance Pulse</h2>
          <p className="text-xs text-ink-muted">Completed audits only ({completedCalls} evaluated)</p>
        </div>
        <span className="rounded-full bg-pastel-mint/70 px-2.5 py-0.5 text-[11px] font-semibold text-status-compliantText">
          Live
        </span>
      </div>

      <div className="relative mx-auto my-3 flex h-[130px] w-[210px] items-end justify-center">
        <svg viewBox="0 0 200 115" className="h-full w-full overflow-visible" aria-hidden="true">
          {/* Background track */}
          <path
            d="M 24 100 A 76 76 0 0 1 176 100"
            fill="none"
            stroke="#EAE7DF"
            strokeWidth="16"
            strokeLinecap="round"
          />
          {/* Filled compliance arc */}
          {pct !== null && (
            <path
              d="M 24 100 A 76 76 0 0 1 176 100"
              fill="none"
              stroke={clamped >= 0.8 ? '#5BB98B' : clamped >= 0.5 ? '#E7A95A' : '#D97294'}
              strokeWidth="16"
              strokeLinecap="round"
              strokeDasharray={`${filledLen} ${arcLen}`}
            />
          )}
        </svg>
        <div className="absolute bottom-2 text-center">
          <div className="text-[11px] font-medium text-ink-muted">Compliance Rate</div>
          <div className="text-3xl font-bold tracking-tight text-ink-primary">
            {pct !== null ? `${pct}%` : '—'}
          </div>
        </div>
      </div>

      <div className="mt-2 space-y-2 border-t border-black/5 pt-3">
        {policies.slice(0, 3).map((p) => (
          <div key={p.code} className="flex items-center justify-between gap-2 text-xs">
            <span className="truncate font-medium text-ink-secondary">{p.name}</span>
            <span
              className="shrink-0 rounded-full px-2 py-0.5 text-[11px] font-semibold"
              style={{
                backgroundColor: p.violationCount > 0 ? PASTEL_PALETTE.peach : PASTEL_PALETTE.mint,
                color: p.violationCount > 0 ? '#7C3210' : '#145331',
              }}
            >
              {p.violationCount > 0 ? `${p.violationCount} hits` : 'Clean'}
            </span>
          </div>
        ))}
      </div>
    </div>
  );
}

export function DashboardPage() {
  const { user } = useAuth();
  const [ingestOpen, setIngestOpen] = useState(false);

  const summaryQ = useQuery({
    queryKey: ['dashboard', 'summary'],
    queryFn: api.getDashboardSummary,
    refetchInterval: 10_000,
  });
  const agentsQ = useQuery({
    queryKey: ['dashboard', 'agents'],
    queryFn: api.getAgentMetrics,
    refetchInterval: 15_000,
  });
  const policiesQ = useQuery({
    queryKey: ['dashboard', 'policies'],
    queryFn: api.getPolicyMetrics,
    refetchInterval: 15_000,
  });
  const trendsQ = useQuery({
    queryKey: ['dashboard', 'trends'],
    queryFn: () => api.getTrends(14),
    refetchInterval: 30_000,
  });
  const activityQ = useQuery({
    queryKey: ['dashboard', 'activity'],
    queryFn: () => api.getActivity(8),
    refetchInterval: 10_000,
  });
  const latencyQ = useQuery({
    queryKey: ['monitoring', 'latency'],
    queryFn: api.getLatencyMetrics,
    refetchInterval: 15_000,
  });
  const workersQ = useQuery({
    queryKey: ['monitoring', 'workers'],
    queryFn: api.getWorkers,
    refetchInterval: 15_000,
  });

  const summary = summaryQ.data;
  const policies = policiesQ.data ?? [];
  const agents = agentsQ.data ?? [];
  const trends = trendsQ.data ?? [];
  const activity = activityQ.data;
  const latency = latencyQ.data;
  const workers = workersQ.data ?? [];

  const activePoliciesCount = policies.filter((p) => p.active).length;
  const healthyWorkersCount = workers.filter((w) => w.status === 'ACTIVE' && !w.stale).length;
  const coveragePct = Math.round((summary?.evaluationCoverage ?? 0) * 100);

  const checklist = [
    { label: `${activePoliciesCount} active BFSI policy rules enforced`, done: activePoliciesCount > 0 },
    { label: `${healthyWorkersCount} active Redis Streams worker(s) online`, done: healthyWorkersCount > 0 },
    { label: `${summary?.completedCalls ?? 0} completed call audit(s) verified`, done: (summary?.completedCalls ?? 0) > 0 },
    {
      label:
        (summary?.openReviewViolations ?? 0) === 0
          ? 'Zero unreviewed violations in queue'
          : `${summary?.openReviewViolations} violation(s) awaiting human review`,
      done: (summary?.openReviewViolations ?? 0) === 0 && (summary?.totalCalls ?? 0) > 0,
    },
  ];

  const refreshAll = () => {
    summaryQ.refetch();
    agentsQ.refetch();
    policiesQ.refetch();
    trendsQ.refetch();
    activityQ.refetch();
    latencyQ.refetch();
    workersQ.refetch();
  };

  return (
    <div className="space-y-6">
      {/* Hero welcome & quick actions row */}
      <div className="flex flex-wrap items-center justify-between gap-4">
        <div>
          <h1 className="text-2xl font-semibold tracking-tight text-ink-primary sm:text-3xl">
            Welcome back, {user?.role ? user.role.charAt(0) + user.role.slice(1).toLowerCase() : 'Operator'}
          </h1>
          <p className="mt-1 text-sm text-ink-secondary">
            Your AI voice compliance control room — monitoring BFSI policies, evidence, and queue health.
          </p>
        </div>

        <div className="flex flex-wrap items-center gap-2.5">
          <Link
            to="/violations"
            className="inline-flex items-center gap-1.5 rounded-full bg-white/85 px-4 py-2 text-xs font-medium text-ink-primary shadow-card ring-1 ring-black/5 transition hover:bg-white"
          >
            <ShieldAlert className="h-3.5 w-3.5 text-severity-highText" aria-hidden="true" />
            <span>Review Queue</span>
          </Link>
          <Link
            to="/policies"
            className="inline-flex items-center gap-1.5 rounded-full bg-white/85 px-4 py-2 text-xs font-medium text-ink-primary shadow-card ring-1 ring-black/5 transition hover:bg-white"
          >
            <FileSearch className="h-3.5 w-3.5 text-status-reviewText" aria-hidden="true" />
            <span>Policies</span>
          </Link>
          <button
            type="button"
            onClick={refreshAll}
            className="inline-flex items-center gap-1.5 rounded-full bg-white/85 px-3.5 py-2 text-xs font-medium text-ink-secondary shadow-card ring-1 ring-black/5 transition hover:bg-white hover:text-ink-primary"
          >
            <RefreshCw className="h-3.5 w-3.5" aria-hidden="true" />
            <span>Refresh</span>
          </button>
          <button
            type="button"
            onClick={() => setIngestOpen(true)}
            className="inline-flex items-center gap-1.5 rounded-full bg-pastel-butter px-4 py-2 text-xs font-semibold text-ink-primary shadow-card transition hover:brightness-95"
          >
            <Plus className="h-3.5 w-3.5" aria-hidden="true" />
            <span>Ingest Call</span>
          </button>
        </div>
      </div>

      {/* Top row: Evaluation Readiness + Compliance Pulse */}
      <div className="grid grid-cols-1 gap-5 lg:grid-cols-12">
        <motion.section
          initial={{ opacity: 0, y: 8 }}
          animate={{ opacity: 1, y: 0 }}
          className="vg-surface-card flex flex-col justify-between rounded-3xl p-6 lg:col-span-7"
        >
          <div>
            <div className="flex items-center justify-between gap-2">
              <div>
                <h2 className="text-base font-semibold text-ink-primary">
                  Audit Pipeline Readiness &amp; Coverage
                </h2>
                <p className="mt-0.5 text-xs text-ink-muted">
                  Evaluation coverage is tracked separately from compliance rate so pending or failed
                  jobs never distort compliance metrics.
                </p>
              </div>
              <span className="rounded-full bg-pastel-powder px-3 py-1 text-xs font-semibold text-severity-lowText">
                {coveragePct}% Coverage
              </span>
            </div>

            <div className="mt-4 h-2.5 w-full overflow-hidden rounded-full bg-canvas-subtle">
              <div
                className="h-full rounded-full bg-[#5BB98B] transition-all duration-500"
                style={{ width: `${Math.min(100, Math.max(2, coveragePct))}%` }}
              />
            </div>

            <ul className="mt-5 grid grid-cols-1 gap-2.5 sm:grid-cols-2">
              {checklist.map((item) => (
                <li
                  key={item.label}
                  className="flex items-center gap-2.5 rounded-2xl bg-white/75 px-3.5 py-2.5 text-xs text-ink-primary ring-1 ring-black/5"
                >
                  {item.done ? (
                    <CheckCircle2 className="h-4 w-4 shrink-0 text-[#2E8B57]" aria-hidden="true" />
                  ) : (
                    <Circle className="h-4 w-4 shrink-0 text-ink-muted" aria-hidden="true" />
                  )}
                  <span>{item.label}</span>
                </li>
              ))}
            </ul>
          </div>

          <div className="mt-5 flex flex-wrap items-center gap-3 border-t border-black/5 pt-4 text-xs text-ink-secondary">
            <span>
              Pending: <strong className="text-ink-primary">{summary?.pendingCalls ?? 0}</strong>
            </span>
            <span>·</span>
            <span>
              Needs Human Review:{' '}
              <strong className="text-status-reviewText">{summary?.needsHumanReviewCalls ?? 0}</strong>
            </span>
            <span>·</span>
            <span>
              Dead Lettered:{' '}
              <strong className="text-severity-criticalText">{summary?.deadLetteredCalls ?? 0}</strong>
            </span>
            <span>·</span>
            <span>
              Indeterminate:{' '}
              <strong className="text-ink-primary">{summary?.indeterminateCalls ?? 0}</strong>
            </span>
          </div>
        </motion.section>

        <motion.div
          initial={{ opacity: 0, y: 8 }}
          animate={{ opacity: 1, y: 0 }}
          transition={{ delay: 0.04 }}
          className="lg:col-span-5"
        >
          <CompliancePulseGauge
            complianceRate={summary?.complianceRate ?? null}
            completedCalls={summary?.completedCalls ?? 0}
            policies={policies}
          />
        </motion.div>
      </div>

      {/* Middle 4 KPI metric cards with micro-visualizations */}
      <div className="grid grid-cols-1 gap-4 sm:grid-cols-2 xl:grid-cols-4">
        <div className="vg-surface-card rounded-3xl p-5">
          <div className="flex items-center justify-between text-xs font-medium text-ink-secondary">
            <span>Total Audited Calls</span>
            <Activity className="h-4 w-4 text-ink-muted" aria-hidden="true" />
          </div>
          <div className="mt-2 flex items-baseline gap-2">
            <span className="text-3xl font-bold tracking-tight text-ink-primary">
              {summary?.totalCalls ?? 0}
            </span>
            <span className="rounded-full bg-pastel-mint px-2 py-0.5 text-[11px] font-semibold text-status-compliantText">
              {summary?.completedCalls ?? 0} done
            </span>
          </div>
          <div className="mt-3 h-14">
            <ResponsiveContainer width="100%" height="100%">
              <BarChart data={trends.length > 0 ? trends : [{ date: 'Today', totalCalls: 0 }]}>
                <Bar dataKey="totalCalls" fill="#8CC6EA" radius={[4, 4, 0, 0]} />
              </BarChart>
            </ResponsiveContainer>
          </div>
        </div>

        <div className="vg-surface-card rounded-3xl p-5">
          <div className="flex items-center justify-between text-xs font-medium text-ink-secondary">
            <span>Open Violations</span>
            <ShieldAlert className="h-4 w-4 text-severity-criticalText" aria-hidden="true" />
          </div>
          <div className="mt-2 flex items-baseline gap-2">
            <span className="text-3xl font-bold tracking-tight text-ink-primary">
              {summary?.openReviewViolations ?? 0}
            </span>
            <span className="rounded-full bg-pastel-rose px-2 py-0.5 text-[11px] font-semibold text-severity-criticalText">
              {summary?.criticalViolations ?? 0} critical
            </span>
          </div>
          <div className="mt-3 h-14">
            <ResponsiveContainer width="100%" height="100%">
              <BarChart data={trends.length > 0 ? trends : [{ date: 'Today', violationCount: 0 }]}>
                <Bar dataKey="violationCount" fill="#E39BB6" radius={[4, 4, 0, 0]} />
              </BarChart>
            </ResponsiveContainer>
          </div>
        </div>

        <div className="vg-surface-card rounded-3xl p-5">
          <div className="flex items-center justify-between text-xs font-medium text-ink-secondary">
            <span>Completed Compliance</span>
            <CheckCircle2 className="h-4 w-4 text-[#2E8B57]" aria-hidden="true" />
          </div>
          <div className="mt-2 flex items-baseline gap-2">
            <span className="text-3xl font-bold tracking-tight text-ink-primary">
              {formatPercent(summary?.complianceRate)}
            </span>
            <span className="rounded-full bg-pastel-lavender px-2 py-0.5 text-[11px] font-semibold text-status-reviewText">
              {summary?.compliantCalls ?? 0}/{summary?.completedCalls ?? 0}
            </span>
          </div>
          <p className="mt-4 text-xs text-ink-muted">
            Non-compliant calls: <strong className="text-ink-primary">{summary?.nonCompliantCalls ?? 0}</strong>{' '}
            (includes review-flagged breaches)
          </p>
        </div>

        <div className="vg-surface-card rounded-3xl p-5">
          <div className="flex items-center justify-between text-xs font-medium text-ink-secondary">
            <span>P95 Audit Latency</span>
            <Clock className="h-4 w-4 text-ink-muted" aria-hidden="true" />
          </div>
          <div className="mt-2 flex items-baseline gap-2">
            <span className="text-3xl font-bold tracking-tight text-ink-primary">
              {latency?.p95TotalLatencyMs != null ? `${Math.round(latency.p95TotalLatencyMs)}ms` : '—'}
            </span>
            <span className="rounded-full bg-pastel-butter px-2 py-0.5 text-[11px] font-semibold text-severity-mediumText">
              {latency?.executionCount ?? 0} runs
            </span>
          </div>
          <p className="mt-4 text-xs text-ink-muted">
            P50: <strong className="text-ink-primary">{latency?.p50TotalLatencyMs != null ? `${Math.round(latency.p50TotalLatencyMs)}ms` : '—'}</strong>{' '}
            · P99: <strong className="text-ink-primary">{latency?.p99TotalLatencyMs != null ? `${Math.round(latency.p99TotalLatencyMs)}ms` : '—'}</strong>
          </p>
        </div>
      </div>

      {/* Bottom 2-column Bento row: Policy & Agent Breakdown + Live Audits Stream */}
      <div className="grid grid-cols-1 gap-5 lg:grid-cols-12">
        <section className="vg-surface-card rounded-3xl p-6 lg:col-span-6">
          <div className="flex items-center justify-between">
            <div>
              <h2 className="text-base font-semibold text-ink-primary">Policy Violation Breakdown</h2>
              <p className="text-xs text-ink-muted">Detected findings across active BFSI rules</p>
            </div>
            <Link
              to="/policies"
              className="inline-flex items-center gap-1 text-xs font-medium text-status-reviewText hover:underline"
            >
              <span>All policies</span>
              <ArrowUpRight className="h-3.5 w-3.5" aria-hidden="true" />
            </Link>
          </div>

          <div className="mt-4 h-56">
            {policies.length === 0 ? (
              <div className="flex h-full items-center justify-center text-xs text-ink-muted">
                No policy metrics available yet.
              </div>
            ) : (
              <ResponsiveContainer width="100%" height="100%">
                <BarChart
                  data={policies.map((p) => ({
                    shortCode: p.code.replace(/^BFSI_/, '').replace(/_/g, ' '),
                    violations: p.violationCount,
                  }))}
                  margin={{ top: 8, right: 8, bottom: 24, left: -12 }}
                >
                  <XAxis
                    dataKey="shortCode"
                    tick={{ fontSize: 10, fill: '#4B5565' }}
                    interval={0}
                    angle={-15}
                    textAnchor="end"
                  />
                  <YAxis allowDecimals={false} tick={{ fontSize: 11, fill: '#6B7280' }} />
                  <Tooltip
                    contentStyle={{
                      borderRadius: '14px',
                      border: '1px solid rgba(30,36,48,0.08)',
                      fontSize: '12px',
                    }}
                  />
                  <Bar dataKey="violations" radius={[8, 8, 0, 0]}>
                    {policies.map((p, idx) => (
                      <Cell
                        key={p.policyId}
                        fill={CHART_SERIES_COLORS[idx % CHART_SERIES_COLORS.length]}
                      />
                    ))}
                  </Bar>
                </BarChart>
              </ResponsiveContainer>
            )}
          </div>

          {agents.length > 0 && (
            <div className="mt-4 border-t border-black/5 pt-4">
              <div className="mb-2 text-xs font-semibold text-ink-secondary">Top Voice Agents</div>
              <div className="space-y-2">
                {agents.slice(0, 4).map((a) => (
                  <div
                    key={a.agentId}
                    className="flex items-center justify-between rounded-2xl bg-white/75 px-3 py-2 text-xs ring-1 ring-black/5"
                  >
                    <div className="min-w-0">
                      <span className="font-medium text-ink-primary">{a.agentName}</span>
                      <span className="ml-2 font-mono text-[11px] text-ink-muted">
                        {a.externalAgentId}
                      </span>
                    </div>
                    <div className="flex shrink-0 items-center gap-2">
                      <span className="text-ink-muted">{a.totalCalls} calls</span>
                      <span className="rounded-full bg-pastel-mint/70 px-2 py-0.5 text-[11px] font-semibold text-status-compliantText">
                        {formatPercent(a.complianceRate)}
                      </span>
                    </div>
                  </div>
                ))}
              </div>
            </div>
          )}
        </section>

        <section className="vg-surface-card rounded-3xl p-6 lg:col-span-6">
          <div className="flex items-center justify-between">
            <div className="flex items-center gap-2">
              <span className="h-2 w-2 rounded-full bg-[#2E8B57]" aria-hidden="true" />
              <h2 className="text-base font-semibold text-ink-primary">Live Audits Stream</h2>
            </div>
            <Link
              to="/calls"
              className="inline-flex items-center gap-1 rounded-full bg-pastel-lavender/60 px-3 py-1 text-xs font-medium text-status-reviewText hover:bg-pastel-lavender"
            >
              <span>View all calls</span>
              <ArrowUpRight className="h-3.5 w-3.5" aria-hidden="true" />
            </Link>
          </div>

          <div className="mt-4 overflow-x-auto">
            <table className="w-full text-left text-xs">
              <thead>
                <tr className="border-b border-black/5 text-[11px] font-semibold uppercase tracking-wide text-ink-muted">
                  <th className="pb-2.5">Call / Agent</th>
                  <th className="pb-2.5">Time</th>
                  <th className="pb-2.5">Findings</th>
                  <th className="pb-2.5 text-right">Status &amp; Outcome</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-black/5">
                {(activity?.recentCalls ?? []).length === 0 ? (
                  <tr>
                    <td colSpan={4} className="py-10 text-center text-ink-muted">
                      No calls audited yet. Click <strong>Ingest Call</strong> above to evaluate your
                      first synthetic BFSI transcript.
                    </td>
                  </tr>
                ) : (
                  (activity?.recentCalls ?? []).map((c) => (
                    <tr key={c.callId} className="transition hover:bg-white/60">
                      <td className="py-3 pr-2">
                        <Link
                          to={`/calls/${c.callId}`}
                          className="font-medium text-ink-primary hover:text-status-reviewText hover:underline"
                        >
                          {c.externalCallId}
                        </Link>
                        <div className="text-[11px] text-ink-muted">{c.agentName}</div>
                      </td>
                      <td className="py-3 pr-2 text-ink-secondary">
                        {formatRelativeTime(c.ingestedAt)}
                      </td>
                      <td className="py-3 pr-2">
                        <span
                          className={`rounded-full px-2 py-0.5 text-[11px] font-semibold ${
                            c.violationCount > 0
                              ? 'bg-pastel-rose text-severity-criticalText'
                              : 'bg-pastel-mint/70 text-status-compliantText'
                          }`}
                        >
                          {c.violationCount}
                        </span>
                      </td>
                      <td className="py-3 text-right">
                        <div className="flex flex-wrap items-center justify-end gap-1.5">
                          <CallStatusBadge status={c.status} />
                          <OutcomeBadge outcome={c.complianceOutcome} />
                        </div>
                      </td>
                    </tr>
                  ))
                )}
              </tbody>
            </table>
          </div>
        </section>
      </div>

      <IngestCallModal open={ingestOpen} onClose={() => setIngestOpen(false)} />
    </div>
  );
}
