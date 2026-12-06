import { useState, type FormEvent } from 'react';
import { useNavigate } from 'react-router-dom';
import { motion } from 'framer-motion';
import { AlertCircle, Lock, ShieldCheck } from 'lucide-react';
import { ApiError } from '../api/client';
import { useAuth } from '../auth/AuthContext';

export function LoginPage() {
  const { login } = useAuth();
  const navigate = useNavigate();

  const [username, setUsername] = useState('');
  const [password, setPassword] = useState('');
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const handleSubmit = async (e: FormEvent) => {
    e.preventDefault();
    setError(null);
    setSubmitting(true);
    try {
      await login(username.trim(), password);
      navigate('/', { replace: true });
    } catch (err) {
      if (err instanceof ApiError) {
        setError(err.message);
      } else {
        setError('Unable to reach VoiceGuard API. Ensure the backend service is running.');
      }
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <div className="vg-ambient-backdrop flex min-h-screen items-center justify-center px-4 py-12">
      <motion.div
        initial={{ opacity: 0, y: 12 }}
        animate={{ opacity: 1, y: 0 }}
        transition={{ duration: 0.25 }}
        className="vg-surface-card w-full max-w-md rounded-3xl p-8"
      >
        <div className="flex items-center gap-3">
          <div className="flex h-11 w-11 items-center justify-center rounded-2xl bg-pastel-butter text-ink-primary shadow-card">
            <ShieldCheck className="h-6 w-6" aria-hidden="true" />
          </div>
          <div>
            <h1 className="text-xl font-semibold tracking-tight text-ink-primary">
              VoiceGuard
            </h1>
            <p className="text-xs text-ink-secondary">
              BFSI AI Voice Agent Safety &amp; Invariant Auditing
            </p>
          </div>
        </div>

        <p className="mt-5 text-sm text-ink-secondary">
          Sign in with your assigned operational role (<span className="font-medium text-ink-primary">Admin</span>,{' '}
          <span className="font-medium text-ink-primary">Reviewer</span>, or{' '}
          <span className="font-medium text-ink-primary">Auditor</span>) to inspect live call audits,
          grounded policy violations, and queue health.
        </p>

        {error && (
          <div
            role="alert"
            className="mt-5 flex items-start gap-2.5 rounded-2xl border border-[#DCA0B8] bg-pastel-rose/55 px-4 py-3 text-xs text-severity-criticalText"
          >
            <AlertCircle className="mt-0.5 h-4 w-4 shrink-0" aria-hidden="true" />
            <span>{error}</span>
          </div>
        )}

        <form onSubmit={handleSubmit} className="mt-6 space-y-4">
          <div>
            <label htmlFor="vg-username" className="block text-xs font-medium text-ink-secondary">
              Username / Email
            </label>
            <input
              id="vg-username"
              type="text"
              autoComplete="username"
              required
              value={username}
              onChange={(e) => setUsername(e.target.value)}
              placeholder="admin@voiceguard.local"
              className="mt-1.5 w-full rounded-2xl border border-black/10 bg-white/90 px-4 py-2.5 text-sm text-ink-primary placeholder:text-ink-muted focus:border-status-reviewText focus:outline-none"
            />
          </div>

          <div>
            <label htmlFor="vg-password" className="block text-xs font-medium text-ink-secondary">
              Password
            </label>
            <input
              id="vg-password"
              type="password"
              autoComplete="current-password"
              required
              value={password}
              onChange={(e) => setPassword(e.target.value)}
              placeholder="Enter password"
              className="mt-1.5 w-full rounded-2xl border border-black/10 bg-white/90 px-4 py-2.5 text-sm text-ink-primary placeholder:text-ink-muted focus:border-status-reviewText focus:outline-none"
            />
          </div>

          <button
            type="submit"
            disabled={submitting}
            className="mt-2 inline-flex w-full items-center justify-center gap-2 rounded-full bg-pastel-butter px-5 py-2.5 text-sm font-semibold text-ink-primary shadow-card transition hover:brightness-95 disabled:opacity-60"
          >
            <Lock className="h-4 w-4" aria-hidden="true" />
            <span>{submitting ? 'Signing in…' : 'Sign in to Control Room'}</span>
          </button>
        </form>

        <div className="mt-6 rounded-2xl bg-canvas-subtle/80 p-3.5 text-[11px] text-ink-muted">
          <div className="font-semibold text-ink-secondary">RBAC Governance</div>
          <p className="mt-1 leading-relaxed">
            Auditors have read-only access to redacted transcripts. Reviewers and Admins can inspect
            audited raw transcripts and submit immutable human violation reviews.
          </p>
        </div>
      </motion.div>
    </div>
  );
}
