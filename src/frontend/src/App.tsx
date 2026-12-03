import { motion } from 'framer-motion';
import { ShieldCheck } from 'lucide-react';
import { PASTEL_PALETTE, SEVERITY_STYLES, type SeverityLevel } from './theme/tokens';

const SWATCHES: Array<{ name: string; hex: string; role: string }> = [
  { name: 'Lavender', hex: PASTEL_PALETTE.lavender, role: 'AI / Review' },
  { name: 'Peach', hex: PASTEL_PALETTE.peach, role: 'High Severity' },
  { name: 'Mint', hex: PASTEL_PALETTE.mint, role: 'Compliant / Healthy' },
  { name: 'Butter', hex: PASTEL_PALETTE.butter, role: 'Primary Action / Medium' },
  { name: 'Powder Blue', hex: PASTEL_PALETTE.powder, role: 'Low / Info' },
  { name: 'Rose', hex: PASTEL_PALETTE.rose, role: 'Critical Severity' },
];

export function App() {
  return (
    <div className="vg-ambient-backdrop min-h-screen px-6 py-10">
      <main className="mx-auto max-w-4xl space-y-6">
        <motion.header
          initial={{ opacity: 0, y: 8 }}
          animate={{ opacity: 1, y: 0 }}
          transition={{ duration: 0.22 }}
          className="vg-surface-card flex flex-wrap items-center justify-between gap-4 rounded-3xl px-6 py-5"
        >
          <div className="flex items-center gap-3">
            <div className="flex h-10 w-10 items-center justify-center rounded-2xl bg-pastel-butter text-ink-primary shadow-card">
              <ShieldCheck className="h-5 w-5" aria-hidden="true" />
            </div>
            <div>
              <h1 className="text-lg font-semibold tracking-tight text-ink-primary">
                VoiceGuard
              </h1>
              <p className="text-xs text-ink-secondary">
                AI Voice Agent Safety &amp; Invariant Auditing Platform
              </p>
            </div>
          </div>

          <span className="rounded-full bg-pastel-lavender px-3 py-1 text-xs font-medium text-status-reviewText">
            Phase 1 Foundation Shell
          </span>
        </motion.header>

        <motion.section
          initial={{ opacity: 0, y: 10 }}
          animate={{ opacity: 1, y: 0 }}
          transition={{ duration: 0.25, delay: 0.05 }}
          className="vg-surface-card rounded-3xl p-6 space-y-5"
        >
          <div>
            <h2 className="text-base font-semibold text-ink-primary">
              Pastel Design System Tokens
            </h2>
            <p className="mt-1 text-sm text-ink-secondary">
              API-connected dashboard, transcript evidence viewer, human review workbench,
              and monitoring screens will be implemented in Phase 7 once backend contracts
              are verified. No synthetic demo metrics are rendered here.
            </p>
          </div>

          <div className="grid grid-cols-2 gap-3 sm:grid-cols-3">
            {SWATCHES.map((swatch) => (
              <div
                key={swatch.name}
                className="flex items-center gap-3 rounded-2xl border border-black/5 bg-white/80 p-3"
              >
                <div
                  className="h-9 w-9 shrink-0 rounded-xl border border-black/10"
                  style={{ backgroundColor: swatch.hex }}
                  aria-hidden="true"
                />
                <div className="min-w-0">
                  <div className="text-sm font-medium text-ink-primary">{swatch.name}</div>
                  <div className="font-mono text-xs text-ink-muted">
                    {swatch.hex} · {swatch.role}
                  </div>
                </div>
              </div>
            ))}
          </div>

          <div className="flex flex-wrap items-center gap-2 pt-1">
            {(Object.keys(SEVERITY_STYLES) as SeverityLevel[]).map((level) => {
              const style = SEVERITY_STYLES[level];
              return (
                <span
                  key={level}
                  className="rounded-full px-3 py-1 text-xs font-semibold"
                  style={{
                    backgroundColor: style.bg,
                    color: style.text,
                    border: `1px solid ${style.border}`,
                  }}
                >
                  {style.label}
                </span>
              );
            })}
          </div>
        </motion.section>
      </main>
    </div>
  );
}

export default App;
