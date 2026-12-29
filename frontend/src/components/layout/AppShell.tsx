import { Link } from '@tanstack/react-router';
import { Shield, Sparkles } from 'lucide-react';
import type { ReactNode } from 'react';
import { Button } from '@/components/ui/button';

interface AppShellProps {
  userDisplayName?: string;
  onLogout?: () => void;
  isLoggingOut?: boolean;
  children: ReactNode;
}

export function AppShell({ userDisplayName, onLogout, isLoggingOut, children }: AppShellProps) {
  return (
    <div className="flex min-h-dvh flex-col bg-[var(--surface-canvas)] text-[var(--ink-primary)]">
      <a href="#main-content" className="skip-link visually-hidden">
        Перейти к основному содержимому
      </a>

      <header className="border-b border-[var(--border-subtle)] bg-[var(--surface-card)]">
        <div className="mx-auto flex max-w-5xl items-center justify-between gap-4 px-4 py-3 sm:px-6">
          <div className="flex items-center gap-3">
            <span
              className="inline-flex h-10 w-10 items-center justify-center rounded-lg bg-[var(--accent-brand)] text-[var(--accent-brand-ink)]"
              aria-hidden="true"
            >
              <Sparkles className="h-5 w-5" />
            </span>
            <div>
              <Link to="/" className="text-base font-bold tracking-tight no-underline">
                Tabletop Prep
              </Link>
              <p className="text-xs text-[var(--ink-muted)]">Настройка на отыгрыш перед сессией</p>
            </div>
          </div>

          <nav aria-label="Основная навигация" className="flex items-center gap-3">
            {userDisplayName ? (
              <>
                <span className="inline-flex items-center gap-1.5 rounded-md border border-[var(--border-subtle)] bg-[var(--surface-muted)] px-3 py-1.5 text-sm font-medium">
                  <Shield className="h-4 w-4 text-[var(--accent-brand)]" aria-hidden="true" />
                  <span>{userDisplayName}</span>
                </span>
                {onLogout && (
                  <Button variant="secondary" onClick={onLogout} disabled={isLoggingOut}>
                    {isLoggingOut ? 'Выход…' : 'Выйти'}
                  </Button>
                )}
              </>
            ) : (
              <Link
                to="/login"
                className="inline-flex min-h-12 items-center rounded-lg border border-[var(--border-subtle)] px-4 text-sm font-semibold hover:bg-[var(--surface-muted)]"
              >
                Войти
              </Link>
            )}
          </nav>
        </div>
      </header>

      <main className="mx-auto w-full max-w-5xl flex-1 px-4 py-8 sm:px-6">{children}</main>

      <footer className="border-t border-[var(--border-subtle)] py-4 text-center text-xs text-[var(--ink-muted)]">
        D&amp;D Roleplay Prep · Этап 3 (Текстовые режимы и разбор сцены)
      </footer>
    </div>
  );
}
