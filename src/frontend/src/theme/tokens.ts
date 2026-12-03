export const PASTEL_PALETTE = {
  lavender: '#DCD0FF',
  peach: '#FFCBAF',
  mint: '#BCE4CB',
  butter: '#F4D98D',
  powder: '#B8D8F2',
  rose: '#EABFD0',
  canvas: '#FAF9F6',
  canvasSubtle: '#F4F2EC',
  surface: 'rgba(255, 255, 255, 0.88)',
  inkPrimary: '#1E2430',
  inkSecondary: '#4B5565',
  inkMuted: '#6B7280',
} as const;

export type SeverityLevel = 'CRITICAL' | 'HIGH' | 'MEDIUM' | 'LOW';

export const SEVERITY_STYLES: Record<
  SeverityLevel,
  { bg: string; text: string; border: string; label: string }
> = {
  CRITICAL: {
    bg: '#EABFD0',
    text: '#7A1637',
    border: '#DCA0B8',
    label: 'Critical',
  },
  HIGH: {
    bg: '#FFCBAF',
    text: '#7C3210',
    border: '#F2B08B',
    label: 'High',
  },
  MEDIUM: {
    bg: '#F4D98D',
    text: '#5F4605',
    border: '#E5C56D',
    label: 'Medium',
  },
  LOW: {
    bg: '#B8D8F2',
    text: '#164268',
    border: '#98C4E8',
    label: 'Low',
  },
};

export const CHART_SERIES_COLORS = [
  PASTEL_PALETTE.mint,
  PASTEL_PALETTE.powder,
  PASTEL_PALETTE.lavender,
  PASTEL_PALETTE.butter,
  PASTEL_PALETTE.peach,
  PASTEL_PALETTE.rose,
] as const;
