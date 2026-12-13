import { Injectable, signal } from '@angular/core';

@Injectable({ providedIn: 'root' })
export class SettingsUiService {
  private readonly _open = signal(window.location.pathname === '/settings');

  readonly isOpen = this._open.asReadonly();

  constructor() {
    window.addEventListener('popstate', () => {
      this._open.set(window.location.pathname === '/settings');
    });
  }

  open(): void {
    this._open.set(true);
    if (window.location.pathname !== '/settings') {
      window.history.pushState({ settings: true }, '', '/settings');
    }
  }

  close(): void {
    this._open.set(false);
    if (window.location.pathname !== '/') {
      window.history.pushState({}, '', '/');
    }
  }
}