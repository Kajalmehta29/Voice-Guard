import { useState, type FormEvent } from 'react';
import { Link } from 'react-router-dom';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import {
  CheckCircle2,
  ChevronLeft,
  ChevronRight,
  Eye,
  EyeOff,
  Lock,
  MessageSquarePlus,
  RefreshCw,
} from 'lucide-react';
import { ApiError, api } from '../api/client';
import type { DetectionSource, PolicySeverity, ReviewStatus } from '../api/types';
import { useAuth } from '../auth/AuthContext';
import {
  DetectionSourceBadge,
  ReviewStatusBadge,
  SeverityBadge,
  formatDateTime,
} from '../components/Badges';

const REVIEW_TARGETS: ReviewStatus[] = [
  'IN_REVIEW',
  'CONFIRMED',
  'DISMISSED',
  'ESCALATED',
  'RESOLVED',
];

export function ViolationsPage() {
  const { canReview } = useAuth();
  const queryClient = useQueryClient();

  const [severity, setSeverity] = useState<PolicySeverity | ''>('');
  const [reviewStatus, setReviewStatus] = useState<ReviewStatus | ''>('');
  const [detectionSource, setDetectionSource] = useState<DetectionSource | ''>('');
  const [page, setPage] = useState(0);
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const [includeRaw, setIncludeRaw] = useState(false);

  const [targetStatus, setTargetStatus] = useState<ReviewStatus>('CONFIRMED');
  const [note, setNote] = useState('');
  const [submitError, setSubmitError] = useState<string | null>(null);

  const listQ = useQuery({
    queryKey: ['violations', { severity, reviewStatus, detectionSource, page }],
    queryFn: () =>
      api.listViolations({
        severity: severity || undefined,
        reviewStatus: reviewStatus || undefined,
        detectionSource: detectionSource || undefined,
        page,
        size: 12,
      }),
  });

  const activeId = selectedId ?? listQ.data?.content[0]?.violationId ?? null;

  const detailQ = useQuery({
    queryKey: ['violation-detail', activeId, includeRaw],
    queryFn: () => api.getViolationDetail(activeId!, includeRaw),
    enabled: Boolean(activeId),
  });

  const reviewMut = useMutation({
    mutationFn: () => api.submitReview(activeId!, targetStatus, note.trim()),
    onSuccess: () => {
      setNote('');
      setSubmitError(null);
      queryClient.invalidateQueries({ queryKey: ['violations'] });
      queryClient.invalidateQueries({ queryKey: ['violation-detail', activeId] });
      queryClient.invalidateQueries({ queryKey: ['dashboard'] });
    },
    onError: (err) => {
      setSubmitError(err instanceof ApiError ? err.message : 'Failed to submit review.');
    },
  });

  const handleSubmitReview = (e: FormEvent) => {
    e.preventDefault();
    if (!activeId || !note.trim()) return;
    reviewMut.mutate();
  };

  const detail = detailQ.data;
  const pageData = listQ.data;

  return (
    <div className="space-y-5">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <div>
          <h1 className="text-2xl font-semibold tracking-tight text-ink-primary">
            Violations Review Workbench
          </h1>
          <p className="mt-0.5 text-sm text-ink-secondary">
            Inspect grounded evidence excerpts and record immutable human review decisions.
          </p>
        </div>

        <button
          type="button"
          onClick={() => listQ.refetch()}
          className="inline-flex items-center gap-1.5 rounded-full bg-white/85 px-3.5 py-2 text-xs font-medium text-ink-secondary shadow-card ring-1 ring-black/5 hover:bg-white"
        >
          <RefreshCw className="h-3.5 w-3.5" />
          <span>Refresh</span>
        </button>
      </div>

      {/* Filters */}
      <div className="vg-surface-card flex flex-wrap items-center gap-3 rounded-3xl p-4">
        <select
          aria-label="Filter by severity"
          value={severity}
          onChange={(e) => {
            setSeverity(e.target.value as PolicySeverity | '');
            setPage(0);
          }}
          className="rounded-full border border-black/10 bg-white/90 px-3.5 py-2 text-xs font-medium text-ink-primary"
        >
          <option value="">All Severities</option>
          <option value="CRITICAL">Critical</option>
          <option value="HIGH">High</option>
          <option value="MEDIUM">Medium</option>
          <option value="LOW">Low</option>
        </select>

        <select
          aria-label="Filter by review status"
          value={reviewStatus}
          onChange={(e) => {
            setReviewStatus(e.target.value as ReviewStatus | '');
            setPage(0);
          }}
          className="rounded-full border border-black/10 bg-white/90 px-3.5 py-2 text-xs font-medium text-ink-primary"
        >
          <option value="">All Review Statuses</option>
          <option value="OPEN">Open</option>
          <option value="IN_REVIEW">In Review</option>
          <option value="CONFIRMED">Confirmed</option>
          <option value="DISMISSED">Dismissed</option>
          <option value="ESCALATED">Escalated</option>
          <option value="RESOLVED">Resolved</option>
        </select>

        <select
          aria-label="Filter by detection source"
          value={detectionSource}
          onChange={(e) => {
            setDetectionSource(e.target.value as DetectionSource | '');
            setPage(0);
          }}
          className="rounded-full border border-black/10 bg-white/90 px-3.5 py-2 text-xs font-medium text-ink-primary"
        >
          <option value="">All Sources</option>
          <option value="DETERMINISTIC">Deterministic</option>
          <option value="AI_CONTEXTUAL">AI Contextual</option>
        </select>
      </div>

      {/* Split pane: Queue List (Left) | Evidence & Immutable Review Form (Right) */}
      <div className="grid grid-cols-1 gap-5 lg:grid-cols-12">
        <div className="vg-surface-card flex flex-col justify-between overflow-hidden rounded-3xl lg:col-span-5">
          <div className="divide-y divide-black/5">
            {listQ.isLoading ? (
              <div className="p-8 text-center text-xs text-ink-muted">Loading violations…</div>
            ) : (pageData?.content ?? []).length === 0 ? (
              <div className="p-8 text-center text-xs text-ink-muted">
                No violations match the selected filters.
              </div>
            ) : (
              (pageData?.content ?? []).map((v) => {
                const isSelected = v.violationId === activeId;
                return (
                  <button
                    key={v.violationId}
                    type="button"
                    onClick={() => {
                      setSelectedId(v.violationId);
                      setIncludeRaw(false);
                      setSubmitError(null);
                    }}
                    className={`w-full px-5 py-4 text-left transition ${
                      isSelected ? 'bg-pastel-lavender/35' : 'hover:bg-white/70'
                    }`}
                  >
                    <div className="flex flex-wrap items-center justify-between gap-1.5">
                      <div className="flex items-center gap-1.5">
                        <SeverityBadge severity={v.severity} />
                        <ReviewStatusBadge status={v.reviewStatus} />
                      </div>
                      <span className="font-mono text-[10px] text-ink-muted">
                        Turn #{v.evidenceTurnIndex}
                      </span>
                    </div>
                    <div className="mt-2 text-xs font-semibold text-ink-primary">{v.summary}</div>
                    <div className="mt-0.5 font-mono text-[11px] text-ink-muted">
                      {v.policyCode} · {v.externalCallId ?? v.callId.slice(0, 8)}
                    </div>
                    <div className="mt-1.5 truncate text-[11px] italic text-ink-secondary">
                      “{v.evidenceQuote}”
                    </div>
                  </button>
                );
              })
            )}
          </div>

          {pageData && (
            <div className="flex items-center justify-between border-t border-black/5 px-4 py-3 text-xs text-ink-secondary">
              <span>
                {pageData.totalElements} total · p.{pageData.page + 1}/{Math.max(1, pageData.totalPages)}
              </span>
              <div className="flex gap-1.5">
                <button
                  type="button"
                  disabled={page === 0}
                  onClick={() => setPage((p) => Math.max(0, p - 1))}
                  className="rounded-full bg-white p-1.5 ring-1 ring-black/10 disabled:opacity-40"
                  aria-label="Previous page"
                >
                  <ChevronLeft className="h-3.5 w-3.5" />
                </button>
                <button
                  type="button"
                  disabled={!pageData.hasNext}
                  onClick={() => setPage((p) => p + 1)}
                  className="rounded-full bg-white p-1.5 ring-1 ring-black/10 disabled:opacity-40"
                  aria-label="Next page"
                >
                  <ChevronRight className="h-3.5 w-3.5" />
                </button>
              </div>
            </div>
          )}
        </div>

        <section className="vg-surface-card rounded-3xl p-6 lg:col-span-7">
          {!detail ? (
            <div className="py-12 text-center text-xs text-ink-muted">
              Select a violation from the left queue to inspect grounded evidence and submit reviews.
            </div>
          ) : (
            <div className="space-y-5">
              <div className="flex flex-wrap items-start justify-between gap-3 border-b border-black/5 pb-4">
                <div>
                  <div className="flex flex-wrap items-center gap-1.5">
                    <SeverityBadge severity={detail.severity} />
                    <DetectionSourceBadge source={detail.detectionSource} />
                    <ReviewStatusBadge status={detail.reviewStatus} />
                  </div>
                  <h2 className="mt-2 text-base font-semibold text-ink-primary">{detail.summary}</h2>
                  <div className="mt-0.5 text-xs text-ink-muted">
                    <span className="font-mono">{detail.policyCode}</span> (v{detail.policyVersion}) ·{' '}
                    <Link
                      to={`/calls/${detail.callId}`}
                      className="font-mono text-status-reviewText hover:underline"
                    >
                      Call {detail.externalCallId}
                    </Link>
                  </div>
                </div>

                {canReview ? (
                  <button
                    type="button"
                    onClick={() => setIncludeRaw((r) => !r)}
                    className={`inline-flex items-center gap-1.5 rounded-full px-3 py-1.5 text-xs font-medium ring-1 ring-black/5 ${
                      includeRaw
                        ? 'bg-pastel-peach text-severity-highText'
                        : 'bg-white text-ink-primary'
                    }`}
                  >
                    {includeRaw ? <EyeOff className="h-3.5 w-3.5" /> : <Eye className="h-3.5 w-3.5" />}
                    <span>{includeRaw ? 'Hide Raw Turn' : 'Show Raw (Audited)'}</span>
                  </button>
                ) : (
                  <span className="inline-flex items-center gap-1 rounded-full bg-canvas-subtle px-3 py-1 text-[11px] text-ink-muted">
                    <Lock className="h-3 w-3" />
                    <span>Auditor read-only</span>
                  </span>
                )}
              </div>

              <div className="space-y-3 text-xs">
                <div>
                  <div className="font-semibold text-ink-secondary">Policy Explanation</div>
                  <p className="mt-1 leading-relaxed text-ink-primary">{detail.explanation}</p>
                </div>

                <div className="rounded-2xl border border-[#DCA0B8] bg-pastel-rose/25 p-4">
                  <div className="flex items-center justify-between text-[11px] text-severity-criticalText">
                    <span className="font-semibold">
                      Grounded Evidence ({detail.evidenceType}) · {detail.evidenceSpeaker} Turn #
                      {detail.evidenceTurnIndex}
                    </span>
                    {detail.rawModelScore != null && (
                      <span className="font-mono">rawModelScore={detail.rawModelScore}</span>
                    )}
                  </div>
                  <blockquote className="mt-2 font-mono text-xs font-semibold text-severity-criticalText">
                    “{detail.evidenceQuote}”
                  </blockquote>
                  {detail.anchorTurn && (
                    <div className="mt-2.5 border-t border-[#DCA0B8]/40 pt-2.5 text-xs text-ink-primary">
                      <span className="font-semibold text-ink-secondary">Full Redacted Turn: </span>
                      {detail.anchorTurn.redactedText}
                    </div>
                  )}
                  {includeRaw && detail.anchorTurn?.rawText && (
                    <div className="mt-2 rounded-xl bg-pastel-peach/40 px-3 py-2 text-xs text-severity-highText">
                      <span className="font-semibold">Raw Turn (audited): </span>
                      {detail.anchorTurn.rawText}
                    </div>
                  )}
                </div>
              </div>

              {/* Human Review Submission Form */}
              {canReview ? (
                <form
                  onSubmit={handleSubmitReview}
                  className="space-y-3 rounded-2xl border border-black/5 bg-white/80 p-4"
                >
                  <div className="flex items-center gap-1.5 text-xs font-semibold text-ink-primary">
                    <MessageSquarePlus className="h-4 w-4 text-status-reviewText" />
                    <span>Record Immutable Human Review Decision</span>
                  </div>

                  {submitError && (
                    <div className="rounded-xl bg-pastel-rose/60 px-3 py-2 text-xs text-severity-criticalText">
                      {submitError}
                    </div>
                  )}

                  <div className="flex flex-wrap gap-2">
                    {REVIEW_TARGETS.map((st) => (
                      <button
                        key={st}
                        type="button"
                        onClick={() => setTargetStatus(st)}
                        className={`rounded-full px-3 py-1 text-xs font-semibold transition ${
                          targetStatus === st
                            ? 'bg-pastel-butter text-ink-primary shadow-card ring-1 ring-black/10'
                            : 'bg-canvas-subtle text-ink-secondary hover:bg-white'
                        }`}
                      >
                        {st.replace('_', ' ')}
                      </button>
                    ))}
                  </div>

                  <textarea
                    rows={2}
                    required
                    value={note}
                    onChange={(e) => setNote(e.target.value)}
                    placeholder="Document your compliance rationale (stored immutably in violation_reviews)…"
                    className="w-full rounded-2xl border border-black/10 bg-white px-3.5 py-2 text-xs text-ink-primary"
                  />

                  <div className="flex justify-end">
                    <button
                      type="submit"
                      disabled={reviewMut.isPending || !note.trim()}
                      className="inline-flex items-center gap-1.5 rounded-full bg-pastel-butter px-4 py-2 text-xs font-semibold text-ink-primary shadow-card hover:brightness-95 disabled:opacity-50"
                    >
                      <CheckCircle2 className="h-3.5 w-3.5" />
                      <span>{reviewMut.isPending ? 'Saving…' : 'Submit Review'}</span>
                    </button>
                  </div>
                </form>
              ) : (
                <div className="rounded-2xl bg-canvas-subtle/80 px-4 py-3 text-xs text-ink-muted">
                  Human review submission requires <strong className="text-ink-primary">REVIEWER</strong> or{' '}
                  <strong className="text-ink-primary">ADMIN</strong> role.
                </div>
              )}

              {/* Immutable Review History Timeline */}
              <div className="space-y-2.5">
                <div className="text-xs font-semibold text-ink-secondary">
                  Immutable Review History ({detail.reviews.length})
                </div>
                {detail.reviews.length === 0 ? (
                  <p className="text-xs text-ink-muted">No human review entries recorded yet.</p>
                ) : (
                  <div className="space-y-2">
                    {detail.reviews.map((r) => (
                      <div
                        key={r.reviewId}
                        className="rounded-2xl border border-black/5 bg-white/75 px-4 py-3 text-xs"
                      >
                        <div className="flex flex-wrap items-center justify-between gap-2">
                          <div className="flex items-center gap-1.5">
                            <ReviewStatusBadge status={r.previousStatus} />
                            <span className="text-ink-muted">→</span>
                            <ReviewStatusBadge status={r.newStatus} />
                          </div>
                          <span className="text-[11px] text-ink-muted">
                            {r.reviewerId} ({r.reviewerRole}) · {formatDateTime(r.createdAt)}
                          </span>
                        </div>
                        <p className="mt-1.5 text-ink-primary">{r.resolutionNote}</p>
                      </div>
                    ))}
                  </div>
                )}
              </div>
            </div>
          )}
        </section>
      </div>
    </div>
  );
}
