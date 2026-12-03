import type { Config } from 'tailwindcss';

const config: Config = {
  content: ['./index.html', './src/**/*.{ts,tsx}'],
  theme: {
    extend: {
      colors: {
        canvas: {
          DEFAULT: '#FAF9F6',
          subtle: '#F4F2EC',
        },
        ink: {
          primary: '#1E2430',
          secondary: '#4B5565',
          muted: '#6B7280',
        },
        pastel: {
          lavender: '#DCD0FF',
          peach: '#FFCBAF',
          mint: '#BCE4CB',
          butter: '#F4D98D',
          powder: '#B8D8F2',
          rose: '#EABFD0',
        },
        severity: {
          criticalBg: '#EABFD0',
          criticalText: '#7A1637',
          highBg: '#FFCBAF',
          highText: '#7C3210',
          mediumBg: '#F4D98D',
          mediumText: '#5F4605',
          lowBg: '#B8D8F2',
          lowText: '#164268',
        },
        status: {
          compliantBg: '#BCE4CB',
          compliantText: '#145331',
          reviewBg: '#DCD0FF',
          reviewText: '#3F2483',
        },
      },
      fontFamily: {
        sans: ['Inter', 'ui-sans-serif', 'system-ui', '-apple-system', 'sans-serif'],
        mono: ['JetBrains Mono', 'ui-monospace', 'SFMono-Regular', 'monospace'],
      },
      boxShadow: {
        soft: '0 8px 30px -12px rgba(30, 36, 48, 0.08)',
        card: '0 2px 12px -2px rgba(30, 36, 48, 0.05)',
      },
      borderRadius: {
        '2xl': '1.25rem',
        '3xl': '1.5rem',
      },
    },
  },
  plugins: [],
};

export default config;
