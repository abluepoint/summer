import defaultSettings from '../settings.json';

export const minMenuWidth = 160;
const storageKey = 'summer.ui.menuWidth';

export function readMenuWidth(): number {
  try {
    const saved = Number(window.localStorage.getItem(storageKey));
    if (Number.isSafeInteger(saved) && saved >= minMenuWidth) return saved;
  } catch {
    // The browser may block access to local storage.
  }
  return defaultSettings.menuWidth;
}

export function saveMenuWidth(width: number) {
  try {
    window.localStorage.setItem(storageKey, String(width));
  } catch {
    // The in-memory setting still applies when storage is unavailable.
  }
}
