import { useState, type FormEvent } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { AlertCircle, Edit3, Lock, Plus, Power, ShieldCheck, X } from 'lucide-react';
import { ApiError, api } from '../api/client';
import type { EvaluationMode, PolicyItem, PolicySeverity, TargetSpeaker } from '../api/types';
import { useAuth } from '../auth/AuthContext';
import { SeverityBadge, formatDateTime } from '../components/Badges';

interface PolicyDraft {
  id?: string;
  code: string;
  name: string;
  category: string;
  severity: PolicySeverity;
  targetSpeaker: TargetSpeaker;
  evaluationMode: EvaluationMode;
  ruleConfigText: string;
}

const DEFAULT_DRAFT: PolicyDraft = {
  code: 'BFSI_CUSTOM_RULE',
  name: 'Custom BFSI Safety Rule',
  category: 'SALES_COMPLIANCE',
  severity: 'HIGH',
  targetSpeaker: 'AGENT',
  evaluationMode: 'DETERMINISTIC',
  ruleConfigText: JSON.stringify(
    {
      ruleType: 'PROHIBITED_PATTERNS',
      patterns: ['\\bguaranteed\\s+returns\\b'],
      summary: 'Agent promised guaranteed investment returns',
      explanation: 'Voice agents must not guarantee returns on market-linked products.',
    },
    null,
    2
  ),
};

export function PoliciesPage() {
  const { isAdmin } = useAuth();
  const queryClient = useQueryClient();

  const [modalDraft, setModalDraft] = useState<PolicyDraft | null>(null);
  const [formError, setFormError] = useState<string | null>(null);

  const policiesQ = useQuery({
    queryKey: ['policies'],
    queryFn: () => api.listPolicies(false),
  });

  const toggleStatusMut = useMutation({
    mutationFn: ({ id, active }: { id: string; active: boolean }) =>
      api.updatePolicyStatus(id, active),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: ['policies'] });
      queryClient.invalidateQueries({ queryKey: ['dashboard'] });
    },
  });

  const savePolicyMut = useMutation({
    mutationFn: async (draft: PolicyDraft) => {
      let parsedConfig: Record<string, unknown>;
      try {
        parsedConfig = JSON.parse(draft.ruleConfigText) as Record<string, unknown>;
      } catch {
        throw new Error('Rule Config must be valid JSON.');
      }
      if (draft.id) {
        return api.updatePolicy(draft.id, {
          name: draft.name.trim(),
          category: draft.category.trim(),
          severity: draft.severity,
          targetSpeaker: draft.targetSpeaker,
          evaluationMode: draft.evaluationMode,
          ruleConfig: parsedConfig,
        });
      }
      return api.createPolicy({
        code: draft.code.trim().toUpperCase(),
        name: draft.name.trim(),
        category: draft.category.trim(),
        severity: draft.severity,
        targetSpeaker: draft.targetSpeaker,
        evaluationMode: draft.evaluationMode,
        ruleConfig: parsedConfig,
      });
    },
    onSuccess: () => {
      setModalDraft(null);
      setFormError(null);
      queryClient.invalidateQueries({ queryKey: ['policies'] });
      queryClient.invalidateQueries({ queryKey: ['dashboard'] });
    },
    onError: (err) => {
      setFormError(err instanceof ApiError || err instanceof Error ? err.message : 'Save failed.');
    },
  });

  const openEdit = (p: PolicyItem) => {
    setFormError(null);
    setModalDraft({
      id: p.id,
      code: p.code,
      name: p.name,
      category: p.category,
      severity: p.severity,
      targetSpeaker: p.targetSpeaker,
      evaluationMode: p.evaluationMode,
      ruleConfigText: JSON.stringify(p.ruleConfig, null, 2),
    });
  };

  const handleSave = (e: FormEvent) => {
    e.preventDefault();
    if (!modalDraft) return;
    savePolicyMut.mutate(modalDraft);
  };

  const policies = policiesQ.data ?? [];

  return (
    <div className="space-y-5">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <div>
          <h1 className="text-2xl font-semibold tracking-tight text-ink-primary">
            Versioned Policy Registry
          </h1>
          <p className="mt-0.5 text-sm text-ink-secondary">
            Every edit appends an immutable <code className="font-mono text-xs">policy_versions</code>{' '}
            snapshot so historical audits remain strictly reproducible.
          </p>
        </div>

        {isAdmin ? (
          <button
            type="button"
            onClick={() => {
              setFormError(null);
              setModalDraft({ ...DEFAULT_DRAFT });
            }}
            className="inline-flex items-center gap-1.5 rounded-full bg-pastel-butter px-4 py-2 text-xs font-semibold text-ink-primary shadow-card hover:brightness-95"
          >
            <Plus className="h-3.5 w-3.5" />
            <span>Create Policy</span>
          </button>
        ) : (
          <span className="inline-flex items-center gap-1.5 rounded-full bg-canvas-subtle px-3.5 py-1.5 text-xs text-ink-muted">
            <Lock className="h-3.5 w-3.5" />
            <span>Read-only (Admin required for mutations)</span>
          </span>
        )}
      </div>

      <div className="grid grid-cols-1 gap-4 md:grid-cols-2">
        {policies.map((p) => (
          <article key={p.id} className="vg-surface-card flex flex-col justify-between rounded-3xl p-5">
            <div>
              <div className="flex flex-wrap items-start justify-between gap-2">
                <div className="flex flex-wrap items-center gap-1.5">
                  <SeverityBadge severity={p.severity} />
                  <span className="rounded-full bg-pastel-lavender px-2.5 py-0.5 font-mono text-[11px] font-semibold text-status-reviewText">
                    v{p.version}
                  </span>
                  <span
                    className={`rounded-full px-2.5 py-0.5 text-[11px] font-semibold ${
                      p.active
                        ? 'bg-pastel-mint text-status-compliantText'
                        : 'bg-canvas-subtle text-ink-muted'
                    }`}
                  >
                    {p.active ? 'Active' : 'Inactive'}
                  </span>
                </div>

                {isAdmin && (
                  <div className="flex items-center gap-1.5">
                    <button
                      type="button"
                      onClick={() => openEdit(p)}
                      className="inline-flex items-center gap-1 rounded-full bg-white px-2.5 py-1 text-[11px] font-medium text-ink-primary ring-1 ring-black/10 hover:bg-canvas-subtle"
                    >
                      <Edit3 className="h-3 w-3" />
                      <span>New Version</span>
                    </button>
                    <button
                      type="button"
                      onClick={() => toggleStatusMut.mutate({ id: p.id, active: !p.active })}
                      className="inline-flex items-center gap-1 rounded-full bg-white px-2.5 py-1 text-[11px] font-medium text-ink-secondary ring-1 ring-black/10 hover:bg-pastel-peach/40"
                    >
                      <Power className="h-3 w-3" />
                      <span>{p.active ? 'Disable' : 'Enable'}</span>
                    </button>
                  </div>
                )}
              </div>

              <h2 className="mt-3 text-base font-semibold text-ink-primary">{p.name}</h2>
              <div className="mt-0.5 font-mono text-xs text-ink-muted">{p.code}</div>

              <div className="mt-3 flex flex-wrap gap-2 text-[11px] text-ink-secondary">
                <span className="rounded-full bg-white/80 px-2.5 py-0.5 ring-1 ring-black/5">
                  Category: <strong>{p.category}</strong>
                </span>
                <span className="rounded-full bg-white/80 px-2.5 py-0.5 ring-1 ring-black/5">
                  Speaker: <strong>{p.targetSpeaker}</strong>
                </span>
                <span className="rounded-full bg-white/80 px-2.5 py-0.5 ring-1 ring-black/5">
                  Mode: <strong>{p.evaluationMode}</strong>
                </span>
              </div>
            </div>

            <div className="mt-4 flex items-center justify-between border-t border-black/5 pt-3 font-mono text-[10px] text-ink-muted">
              <span>SHA {p.configSha256.slice(0, 16)}…</span>
              <span>Updated {formatDateTime(p.updatedAt)}</span>
            </div>
          </article>
        ))}
      </div>

      {/* Create / Edit Version Modal */}
      {modalDraft && (
        <div
          role="dialog"
          aria-modal="true"
          className="fixed inset-0 z-50 flex items-center justify-center bg-black/25 p-4 backdrop-blur-sm"
        >
          <div className="vg-surface-card max-h-[90vh] w-full max-w-xl overflow-y-auto rounded-3xl p-6">
            <div className="flex items-center justify-between">
              <div className="flex items-center gap-2">
                <ShieldCheck className="h-5 w-5 text-status-reviewText" />
                <h2 className="text-base font-semibold text-ink-primary">
                  {modalDraft.id ? `Publish New Version (${modalDraft.code})` : 'Create Policy'}
                </h2>
              </div>
              <button
                type="button"
                onClick={() => setModalDraft(null)}
                className="rounded-full p-1 text-ink-muted hover:bg-black/5"
              >
                <X className="h-5 w-5" />
              </button>
            </div>

            {formError && (
              <div className="mt-3 flex items-start gap-2 rounded-2xl bg-pastel-rose/60 px-3.5 py-2.5 text-xs text-severity-criticalText">
                <AlertCircle className="mt-0.5 h-4 w-4 shrink-0" />
                <span>{formError}</span>
              </div>
            )}

            <form onSubmit={handleSave} className="mt-4 space-y-3 text-xs">
              <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
                <div>
                  <label className="block font-medium text-ink-secondary">Policy Code</label>
                  <input
                    type="text"
                    required
                    disabled={Boolean(modalDraft.id)}
                    value={modalDraft.code}
                    onChange={(e) => setModalDraft({ ...modalDraft, code: e.target.value })}
                    className="mt-1 w-full rounded-2xl border border-black/10 bg-white px-3 py-2 font-mono disabled:bg-canvas-subtle"
                  />
                </div>
                <div>
                  <label className="block font-medium text-ink-secondary">Category</label>
                  <input
                    type="text"
                    required
                    value={modalDraft.category}
                    onChange={(e) => setModalDraft({ ...modalDraft, category: e.target.value })}
                    className="mt-1 w-full rounded-2xl border border-black/10 bg-white px-3 py-2"
                  />
                </div>
              </div>

              <div>
                <label className="block font-medium text-ink-secondary">Policy Name</label>
                <input
                  type="text"
                  required
                  value={modalDraft.name}
                  onChange={(e) => setModalDraft({ ...modalDraft, name: e.target.value })}
                  className="mt-1 w-full rounded-2xl border border-black/10 bg-white px-3 py-2"
                />
              </div>

              <div className="grid grid-cols-3 gap-3">
                <div>
                  <label className="block font-medium text-ink-secondary">Severity Floor</label>
                  <select
                    value={modalDraft.severity}
                    onChange={(e) =>
                      setModalDraft({ ...modalDraft, severity: e.target.value as PolicySeverity })
                    }
                    className="mt-1 w-full rounded-2xl border border-black/10 bg-white px-2.5 py-2"
                  >
                    <option value="CRITICAL">CRITICAL</option>
                    <option value="HIGH">HIGH</option>
                    <option value="MEDIUM">MEDIUM</option>
                    <option value="LOW">LOW</option>
                  </select>
                </div>
                <div>
                  <label className="block font-medium text-ink-secondary">Target Speaker</label>
                  <select
                    value={modalDraft.targetSpeaker}
                    onChange={(e) =>
                      setModalDraft({
                        ...modalDraft,
                        targetSpeaker: e.target.value as TargetSpeaker,
                      })
                    }
                    className="mt-1 w-full rounded-2xl border border-black/10 bg-white px-2.5 py-2"
                  >
                    <option value="AGENT">AGENT</option>
                    <option value="CUSTOMER">CUSTOMER</option>
                    <option value="BOTH">BOTH</option>
                    <option value="SYSTEM">SYSTEM</option>
                  </select>
                </div>
                <div>
                  <label className="block font-medium text-ink-secondary">Evaluation Mode</label>
                  <select
                    value={modalDraft.evaluationMode}
                    onChange={(e) =>
                      setModalDraft({
                        ...modalDraft,
                        evaluationMode: e.target.value as EvaluationMode,
                      })
                    }
                    className="mt-1 w-full rounded-2xl border border-black/10 bg-white px-2.5 py-2"
                  >
                    <option value="DETERMINISTIC">DETERMINISTIC</option>
                    <option value="HYBRID">HYBRID</option>
                    <option value="AI_CONTEXTUAL">AI_CONTEXTUAL</option>
                  </select>
                </div>
              </div>

              <div>
                <label className="block font-medium text-ink-secondary">Rule Config (JSON)</label>
                <textarea
                  rows={8}
                  required
                  value={modalDraft.ruleConfigText}
                  onChange={(e) => setModalDraft({ ...modalDraft, ruleConfigText: e.target.value })}
                  className="mt-1 w-full rounded-2xl border border-black/10 bg-white px-3 py-2 font-mono text-[11px]"
                />
              </div>

              <div className="flex justify-end gap-2 pt-2">
                <button
                  type="button"
                  onClick={() => setModalDraft(null)}
                  className="rounded-full bg-white px-4 py-2 font-medium text-ink-secondary ring-1 ring-black/10"
                >
                  Cancel
                </button>
                <button
                  type="submit"
                  disabled={savePolicyMut.isPending}
                  className="rounded-full bg-pastel-butter px-5 py-2 font-semibold text-ink-primary shadow-card hover:brightness-95"
                >
                  {savePolicyMut.isPending ? 'Saving…' : 'Save Immutable Version'}
                </button>
              </div>
            </form>
          </div>
        </div>
      )}
    </div>
  );
}
