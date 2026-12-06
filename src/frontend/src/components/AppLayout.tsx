import { NavLink, Outlet, useNavigate } from 'react-router-dom';
import {
  Activity,
  FileSearch,
  LayoutDashboard,
  LogOut,
  PhoneCall,
  ScrollText,
  ShieldAlert,
  ShieldCheck,
} from 'lucide-react';
import { useAuth } from '../auth/AuthContext';

const NAV_ITEMS = [
  { to: '/', label: 'Dashboard', icon: LayoutDashboard, end: true },
  { to: '/calls', label: 'Calls', icon: PhoneCall, end: false },
  { to: '/violations', label: 'Violations', icon: ShieldAlert, end: false },
  { to: '/policies', label: 'Policies', icon: FileSearch, end: false },
  { to: '/monitoring', label: 'Monitoring', icon: Activity, end: false },
  { to: '/audit-logs', label: 'Audit Logs', icon: ScrollText, end: false },
];

export function AppLayout() {
  const { user, logout } = useAuth();
  const navigate = useNavigate();

  const handleLogout = () => {
    logout();
    navigate('/login', { replace: true });
  };

  return (
    <div className="vg-ambient-backdrop min-h-screen px-4 py-5 sm:px-6 lg:px-8">
      <div className="mx-auto max-w-[1380px] space-y-6">
        {/* Top OpsPulse-inspired floating glass navigation bar */}
        <header className="vg-surface-card sticky top-4 z-30 flex flex-wrap items-center justify-between gap-3 rounded-full px-4 py-2.5 sm:px-6">
          <NavLink to="/" className="flex items-center gap-2.5">
            <div className="flex h-9 w-9 items-center justify-center rounded-full bg-pastel-butter text-ink-primary shadow-card">
              <ShieldCheck className="h-5 w-5" aria-hidden="true" />
            </div>
            <div className="leading-tight">
              <span className="block text-sm font-semibold tracking-tight text-ink-primary">
                VoiceGuard
              </span>
              <span className="hidden text-[11px] text-ink-muted sm:block">
                AI Safety Control Room
              </span>
            </div>
          </NavLink>

          <nav aria-label="Primary navigation" className="flex flex-wrap items-center gap-1">
            {NAV_ITEMS.map(({ to, label, icon: Icon, end }) => (
              <NavLink
                key={to}
                to={to}
                end={end}
                className={({ isActive }) =>
                  [
                    'inline-flex items-center gap-1.5 rounded-full px-3.5 py-1.5 text-xs font-medium transition-all',
                    isActive
                      ? 'bg-white text-ink-primary shadow-card ring-1 ring-black/5'
                      : 'text-ink-secondary hover:bg-white/60 hover:text-ink-primary',
                  ].join(' ')
                }
              >
                <Icon className="h-3.5 w-3.5" aria-hidden="true" />
                <span>{label}</span>
              </NavLink>
            ))}
          </nav>

          <div className="flex items-center gap-2">
            {user && (
              <div className="hidden items-center gap-2 rounded-full bg-white/80 px-3 py-1 text-xs ring-1 ring-black/5 md:flex">
                <span className="rounded-full bg-pastel-lavender px-2 py-0.5 text-[10px] font-semibold uppercase tracking-wide text-status-reviewText">
                  {user.role}
                </span>
                <span className="max-w-[160px] truncate text-ink-secondary">
                  {user.username}
                </span>
              </div>
            )}
            <button
              type="button"
              onClick={handleLogout}
              title="Sign out"
              className="inline-flex items-center gap-1.5 rounded-full bg-white/80 px-3 py-1.5 text-xs font-medium text-ink-secondary ring-1 ring-black/5 transition hover:bg-pastel-rose/50 hover:text-severity-criticalText"
            >
              <LogOut className="h-3.5 w-3.5" aria-hidden="true" />
              <span className="hidden sm:inline">Sign out</span>
            </button>
          </div>
        </header>

        <main className="pb-10">
          <Outlet />
        </main>
      </div>
    </div>
  );
}
