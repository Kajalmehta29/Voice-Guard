import { useState, type ReactNode } from 'react';
import { Link, useParams } from 'react-router-dom';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import {
  AlertTriangle,
  ArrowLeft,
  Cpu,
  Eye,
  EyeOff,
  Lock,
  RotateCcw,
  ShieldAlert,
} from 'lucide-react';
import { ApiError, api } from '../api/client';
import type { CallViolation } from '../api/types';
import { useAuth } from '../auth/AuthContext';
import {
  CallStatusBadge,
  DetectionSourceBadge,
  OutcomeBadge,
  ReviewStatusBadge,
  SeverityBadge,
  formatDateTime,
} from '../components/Badges';

function renderHighlightedText(text: string, quotes: string[]): ReactNode {
  const cleanQuotes = quotes.filter((q) => q && q.trim().length > 0);
  if (cleanQuotes.length === 0) return text;

  const lower = text.toLowerCase();
  const ranges: Array<{ start: number; end: number }> = [];
  for (const quote of cleanQuotes) {
    const idx = lower.indexOf(quote.trim().toLowerCase());
    if (idx >= 0) {
      ranges.push({ start: idx, end: idx + quote.trim().length });
    }
  }
  if (ranges.length === 0) return text;

  ranges.sort((a, b) => a.start - b.start);
  const merged: Array<{ start: number; end: number }> = [];
  for (const r of ranges) {
    const prev = merged[merged.length - 1];
    if (prev && r.start <= prev.end) {
      prev.end = Math.max(prev.end, r.end);
    } else {
      merged.push({ ...r });
    }
  }

  const parts: ReactNode[] = [];
  let cursor = 0;
  merged.forEach((r, idx) => {
    if (r.start > cursor) {
      parts.push(text.slice(cursor, r.start));
    }
    parts.push(
      <mark
        key={`${r.start}-${idx}`}
        className="rounded bg-pastel-rose/85 px-1 py-0.5 font-medium text-severity-criticalText"
      >
        {text.slice(r.start, r.end)}
      </mark>
    );
    cursor = r.end;
  });
  if (cursor < text.length) {
    parts.push(text.slice(cursor));
  }
  return parts;
}

export function CallDetailPage() {
  const { callId = '' } = useParams();
  const { canReview } = useAuth();
  const queryClient = useQueryClient();

  const [includeRaw, setIncludeRaw] = useState(false);
  const [focusedTurn, setFocusedTurn] = useState<number | null>(null);
  const [actionError, setActionError] = useState<string | null>(null);

  const detailQ = useQuery({
    queryKey: ['call', callId, includeRaw],
    queryFn: () => api.getCallDetail(callId, includeRaw),
    enabled: Boolean(callId),
    refetchInterval: (q) => {
      const s = q.state.data?.status;
      return s && ['INGESTED', 'QUEUED', 'PROCESSING', 'RETRY_SCHEDULED'].includes(s) ? 2000 : false;
    },
  });

  const reprocessMut = useMutation({
    mutationFn: () => api.reprocessCall(callId),
    onSuccess: () => {
      setActionError(null);
      queryClient.invalidateQueries({ queryKey: ['call', callId] });
      queryClient.invalidateQueries({ queryKey: ['calls'] });
    },
    onError: (err) => {
      setActionError(err instanceof ApiError ? err.message : 'Failed to queue call reprocessing.');
    },
  });

  const call = detailQ.data;

  const jumpToTurn = (turnIdx: number) => {
    setFocusedTurn(turnIdx);
    const el = document.getElementById(`turn-${turnIdx}`);
    if (el) {
      el.scrollIntoView({ behavior: 'smooth', block: 'center' });
    }
  };

  if (detailQ.isLoading) {
    return (
      <div className="vg-surface-card rounded-3xl p-10 text-center text-sm text-ink-muted">
        Loading call transcript and audit executions…
      </div>
    );
  }

  if (detailQ.isError || !call) {
    return (
      <div className="vg-surface-card rounded-3xl p-8 text-center">
        <p className="text-sm font-medium text-severity-criticalText">
          Unable to load call details.
        </p>
        <Link to="/calls" className="mt-3 inline-block text-xs text-status-reviewText underline">
          Back to Calls
        </Link>
      </div>
    );
  }

  const violationsByTurn = new Map<number, CallViolation[]>();
  for (const v of call.violations) {
    const list = violationsByTurn.get(v.evidenceTurnIndex) ?? [];
    list.push(v);
    violationsByTurn.set(v.evidenceTurnIndex, list);
  }

  return (
    <div className="space-y-5">
      {/* Header */}
      <div className="flex flex-wrap items-start justify-between gap-4">
        <div className="space-y-1.5">
          <Link
            to="/calls"
            className="inline-flex items-center gap-1 text-xs font-medium text-ink-secondary hover:text-ink-primary"
          >
            <ArrowLeft className="h-3.5 w-3.5" />
            <span>Back to Calls</span>
          </Link>
          <div className="flex flex-wrap items-center gap-2.5">
            <h1 className="font-mono text-xl font-semibold text-ink-primary">
              {call.externalCallId}
            </h1>
            <CallStatusBadge status={call.status} />
            <OutcomeBadge outcome={call.complianceOutcome} />
          </div>
          <p className="text-xs text-ink-muted">
            Call ID: <span className="font-mono">{call.callId}</span> · Generation{' '}
            {call.processingGeneration} · Attempt {call.attemptCount} · Ingested{' '}
            {formatDateTime(call.ingestedAt)}
          </p>
        </div>

        <div className="flex flex-wrap items-center gap-2">
          {canReview ? (
            <button
              type="button"
              onClick={() => setIncludeRaw((prev) => !prev)}
              className={`inline-flex items-center gap-1.5 rounded-full px-3.5 py-2 text-xs font-medium shadow-card ring-1 ring-black/5 transition ${
                includeRaw
                  ? 'bg-pastel-peach text-severity-highText'
                  : 'bg-white/90 text-ink-primary hover:bg-white'
              }`}
            >
              {includeRaw ? <EyeOff className="h-3.5 w-3.5" /> : <Eye className="h-3.5 w-3.5" />}
              <span>{includeRaw ? 'Hide Raw Transcript' : 'Show Raw (Audited)'}</span>
            </button>
          ) : (
            <span className="inline-flex items-center gap-1.5 rounded-full bg-canvas-subtle px-3 py-1.5 text-xs text-ink-muted">
              <Lock className="h-3.5 w-3.5" />
              <span>Redacted view (Auditor RBAC)</span>
            </span>
          )}

          {canReview && ['COMPLETED', 'NEEDS_HUMAN_REVIEW'].includes(call.status) && (
            <button
              type="button"
              disabled={reprocessMut.isPending}
              onClick={() => reprocessMut.mutate()}
              className="inline-flex items-center gap-1.5 rounded-full bg-pastel-butter px-4 py-2 text-xs font-semibold text-ink-primary shadow-card hover:brightness-95 disabled:opacity-60"
            >
              <RotateCcw className="h-3.5 w-3.5" />
              <span>{reprocessMut.isPending ? 'Requeuing…' : 'Reprocess Call'}</span>
            </button>
          )}
        </div>
      </div>

      {actionError && (
        <div className="rounded-2xl bg-pastel-rose/60 px-4 py-3 text-xs text-severity-criticalText">
          {actionError}
        </div>
      )}

      {call.lastErrorCode && (
        <div className="flex items-start gap-2.5 rounded-2xl bg-pastel-peach/65 px-4 py-3 text-xs text-severity-highText">
          <AlertTriangle className="mt-0.5 h-4 w-4 shrink-0" />
          <div>
            <span className="font-semibold">{call.lastErrorCode}:</span>{' '}
            {call.lastErrorMessage || 'Routed for operational inspection.'}
          </div>
        </div>
      )}

      {call.rawPurgedAt && (
        <div className="rounded-2xl bg-pastel-powder/55 px-4 py-2.5 text-xs text-severity-lowText">
          Raw transcript text was purged per retention policy on {formatDateTime(call.rawPurgedAt)}.
          Redacted text and grounded evidence remain preserved.
        </div>
      )}

      {/* Main 2-column grid: Transcript + Evidence Highlighter (Left) | Violations & Executions (Right) */}
      <div className="grid grid-cols-1 gap-5 lg:grid-cols-12">
        <section className="vg-surface-card rounded-3xl p-6 lg:col-span-7">
          <div className="flex items-center justify-between border-b border-black/5 pb-3">
            <div>
              <h2 className="text-base font-semibold text-ink-primary">
                Conversation Transcript ({call.turns.length} turns)
              </h2>
              <p className="text-xs text-ink-muted">
                {includeRaw && !call.rawPurgedAt
                  ? 'Showing audited raw text alongside redacted evidence highlights.'
                  : 'Showing PII-redacted text with verbatim violation evidence highlighted.'}
              </p>
            </div>
          </div>

          <div className="mt-4 space-y-3">
            {call.turns.map((turn) => {
              const turnViolations = violationsByTurn.get(turn.turnIndex) ?? [];
              const quotes = turnViolations.map((v) => v.evidenceQuote);
              const isAgent = turn.speaker === 'AGENT';
              const isFocused = focusedTurn === turn.turnIndex;

              return (
                <div
                  key={turn.turnIndex}
                  id={`turn-${turn.turnIndex}`}
                  className={`rounded-2xl border p-4 transition ${
                    isFocused
                      ? 'border-status-reviewText bg-pastel-lavender/25 ring-2 ring-pastel-lavender'
                      : turnViolations.length > 0
                        ? 'border-[#DCA0B8] bg-pastel-rose/20'
                        : 'border-black/5 bg-white/80'
                  }`}
                >
                  <div className="flex flex-wrap items-center justify-between gap-2 text-[11px]">
                    <div className="flex items-center gap-2">
                      <span
                        className={`rounded-full px-2.5 py-0.5 font-semibold ${
                          isAgent
                            ? 'bg-pastel-powder text-severity-lowText'
                            : 'bg-canvas-subtle text-ink-secondary'
                        }`}
                      >
                        {turn.speaker}
                      </span>
                      <span className="font-mono text-ink-muted">Turn #{turn.turnIndex}</span>
                      {turn.timestampMs != null && (
                        <span className="font-mono text-ink-muted">
                          {(turn.timestampMs / 1000).toFixed(1)}s
                        </span>
                      )}
                    </div>
                    {turnViolations.length > 0 && (
                      <div className="flex flex-wrap gap-1">
                        {turnViolations.map((v) => (
                          <SeverityBadge key={v.violationId} severity={v.severity} />
                        ))}
                      </div>
                    )}
                  </div>

                  <p className="mt-2 text-sm leading-relaxed text-ink-primary">
                    {renderHighlightedText(turn.redactedText, quotes)}
                  </p>

                  {includeRaw && turn.rawText && turn.rawText !== turn.redactedText && (
                    <div className="mt-2.5 rounded-xl border border-dashed border-severity-highText/30 bg-pastel-peach/25 px-3 py-2 text-xs text-severity-highText">
                      <span className="font-semibold">Raw (audited):</span> {turn.rawText}
                    </div>
                  )}
                </div>
              );
            })}
          </div>
        </section>

        <div className="space-y-5 lg:col-span-5">
          {/* Grounded Violations */}
          <section className="vg-surface-card rounded-3xl p-6">
            <div className="flex items-center justify-between">
              <div className="flex items-center gap-2">
                <ShieldAlert className="h-4 w-4 text-severity-criticalText" />
                <h2 className="text-base font-semibold text-ink-primary">
                  Grounded Violations ({call.violations.length})
                </h2>
              </div>
              <Link
                to="/violations"
                className="text-xs font-medium text-status-reviewText hover:underline"
              >
                Workbench
              </Link>
            </div>

            {call.violations.length === 0 ? (
              <p className="mt-4 rounded-2xl bg-pastel-mint/45 px-4 py-3 text-xs text-status-compliantText">
                No policy violations detected for this conversation.
              </p>
            ) : (
              <div className="mt-4 space-y-3">
                {call.violations.map((v) => (
                  <div
                    key={v.violationId}
                    className="rounded-2xl border border-black/5 bg-white/85 p-4 text-xs"
                  >
                    <div className="flex flex-wrap items-center justify-between gap-2">
                      <div className="flex flex-wrap items-center gap-1.5">
                        <SeverityBadge severity={v.severity} />
                        <DetectionSourceBadge source={v.detectionSource} />
                        <ReviewStatusBadge status={v.reviewStatus} />
                      </div>
                      <button
                        type="button"
                        onClick={() => jumpToTurn(v.evidenceTurnIndex)}
                        className="font-mono text-[11px] font-semibold text-status-reviewText hover:underline"
                      >
                        Jump to Turn #{v.evidenceTurnIndex}
                      </button>
                    </div>

                    <div className="mt-2 font-semibold text-ink-primary">{v.summary}</div>
                    <div className="mt-0.5 font-mono text-[11px] text-ink-muted">
                      {v.policyCode} · v{v.policyVersion} · {v.evidenceType}
                    </div>
                    <p className="mt-1.5 text-ink-secondary">{v.explanation}</p>

                    <blockquote className="mt-2 rounded-xl bg-pastel-rose/35 px-3 py-2 font-mono text-[11px] text-severity-criticalText">
                      “{v.evidenceQuote}”
                    </blockquote>
                  </div>
                ))}
              </div>
            )}
          </section>

          {/* Reproducible Execution Snapshots */}
          <section className="vg-surface-card rounded-3xl p-6">
            <div className="flex items-center gap-2">
              <Cpu className="h-4 w-4 text-status-reviewText" />
              <h2 className="text-base font-semibold text-ink-primary">
                Audit Execution Snapshots ({call.executions.length})
              </h2>
            </div>

            <div className="mt-3 space-y-3">
              {call.executions.length === 0 ? (
                <p className="text-xs text-ink-muted">Awaiting worker execution…</p>
              ) : (
                call.executions.map((ex) => (
                  <div
                    key={ex.executionId}
                    className="rounded-2xl border border-black/5 bg-white/80 p-3.5 text-xs"
                  >
                    <div className="flex items-center justify-between font-mono text-[11px]">
                      <span className="font-semibold text-ink-primary">
                        Gen {ex.processingGeneration} · Attempt {ex.attemptNumber}
                      </span>
                      <span className="text-ink-muted">{ex.totalLatencyMs}ms</span>
                    </div>
                    <div className="mt-2 grid grid-cols-2 gap-1.5 text-[11px] text-ink-secondary">
                      <div>
                        Deterministic: <strong>{ex.deterministicStatus}</strong>
                      </div>
                      <div>
                        AI Stage: <strong>{ex.aiStatus}</strong>
                      </div>
                      <div>
                        Provider: <span className="font-mono">{ex.aiProvider}</span>
                      </div>
                      <div>
                        Model: <span className="font-mono">{ex.aiModelId}</span>
                      </div>
                      <div className="col-span-2 truncate">
                        Policy Bundle SHA:{' '}
                        <span className="font-mono">{ex.policyBundleSha256.slice(0, 16)}…</span> (
                        {ex.policyBundleSnapshot.length} rules)
                      </div>
                      <div className="col-span-2 text-ink-muted">
                        Evaluated {formatDateTime(ex.evaluatedAt)} · {ex.evaluatorVersion}
                      </div>
                    </div>
                    {ex.validationErrors.length > 0 && (
                      <div className="mt-2 rounded-xl bg-pastel-peach/50 px-2.5 py-2 text-[11px] text-severity-highText">
                        <div className="font-semibold">Validation Errors:</div>
                        <ul className="mt-1 list-disc pl-4">
                          {ex.validationErrors.map((err, i) => (
                            <li key={i}>{err}</li>
                          ))}
                        </ul>
                      </div>
                    )}
                  </div>
                ))
              )}
            </div>
          </section>
        </div>
      </div>
    </div>
  );
}
