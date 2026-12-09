export const THEME_KEY = 'shipshape-theme'
export type Theme = 'light' | 'dark'

export function resolveTheme(saved: string | null, prefersDark: boolean): Theme {
  return saved === 'light' || saved === 'dark' ? saved : prefersDark ? 'dark' : 'light'
}

export function initialTheme(): Theme {
  let saved = null
  try { saved = localStorage.getItem(THEME_KEY) } catch { /* The interface still works without storage. */ }
  return resolveTheme(saved, window.matchMedia('(prefers-color-scheme: dark)').matches)
}

export function saveTheme(theme: Theme) {
  try { localStorage.setItem(THEME_KEY, theme) } catch { /* Preference remains active in this tab. */ }
}
