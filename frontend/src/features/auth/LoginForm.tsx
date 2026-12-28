import { zodResolver } from '@hookform/resolvers/zod';
import { AlertCircle, LogIn } from 'lucide-react';
import { useId } from 'react';
import { useForm } from 'react-hook-form';
import { z } from 'zod';
import { Button } from '@/components/ui/button';
import { Card } from '@/components/ui/card';

export const devLoginSchema = z.object({
  username: z
    .string()
    .trim()
    .min(2, 'Введите не менее 2 символов.')
    .max(64, 'Не более 64 символов.')
    .regex(/^[a-zA-Z0-9._-]+$/, 'Разрешены только латиница, цифры, ".", "_" и "-".'),
  displayName: z.string().trim().max(80, 'Не более 80 символов.').optional(),
});

export type DevLoginValues = z.infer<typeof devLoginSchema>;

export interface LoginProviders {
  google: boolean;
  discord: boolean;
  devLogin: boolean;
}

interface LoginFormProps {
  providers: LoginProviders;
  onDevLogin: (values: DevLoginValues) => Promise<void>;
  isSubmitting: boolean;
  serverError?: string | null;
  oauthError?: boolean;
}

export function LoginForm({
  providers,
  onDevLogin,
  isSubmitting,
  serverError,
  oauthError,
}: LoginFormProps) {
  const formHeadingId = useId();
  const usernameId = useId();
  const usernameHintId = useId();
  const usernameErrorId = useId();
  const displayNameId = useId();
  const displayNameHintId = useId();
  const displayNameErrorId = useId();

  const {
    register,
    handleSubmit,
    formState: { errors, touchedFields, isSubmitted },
  } = useForm<DevLoginValues>({
    resolver: zodResolver(devLoginSchema),
    mode: 'onTouched',
    reValidateMode: 'onChange',
    defaultValues: {
      username: '',
      displayName: '',
    },
  });

  const showUsernameError = Boolean(errors.username && (touchedFields.username || isSubmitted));
  const showDisplayNameError = Boolean(
    errors.displayName && (touchedFields.displayName || isSubmitted),
  );

  return (
    <Card className="mx-auto w-full max-w-md space-y-6">
      <div className="space-y-1.5">
        <h1 id="main-content" tabIndex={-1} className="text-2xl font-bold tracking-tight">
          Вход в мастерскую отыгрыша
        </h1>
        <p className="text-sm text-[var(--ink-muted)]">
          Войдите через аккаунт или локальный профиль разработки, чтобы сохранить кампании и
          персонажей.
        </p>
      </div>

      {oauthError && (
        <div
          role="alert"
          className="flex items-start gap-2 rounded-lg border border-[var(--danger)] bg-[var(--surface-muted)] p-3 text-sm text-[var(--danger)]"
        >
          <AlertCircle className="mt-0.5 h-4 w-4 shrink-0" aria-hidden="true" />
          <span>Не удалось завершить вход через OAuth2. Попробуйте снова.</span>
        </div>
      )}

      {(providers.google || providers.discord) && (
        <section aria-label="Вход через внешние сервисы" className="space-y-3">
          {providers.google && (
            <a
              href="/oauth2/authorization/google"
              className="flex min-h-12 w-full items-center justify-center rounded-lg border border-[var(--border-subtle)] bg-[var(--surface-muted)] px-4 text-sm font-semibold hover:opacity-90"
            >
              Продолжить через Google
            </a>
          )}
          {providers.discord && (
            <a
              href="/oauth2/authorization/discord"
              className="flex min-h-12 w-full items-center justify-center rounded-lg border border-[var(--border-subtle)] bg-[var(--surface-muted)] px-4 text-sm font-semibold hover:opacity-90"
            >
              Продолжить через Discord
            </a>
          )}
        </section>
      )}

      {providers.devLogin && (
        <form
          aria-labelledby={formHeadingId}
          noValidate
          onSubmit={handleSubmit(async (values) => {
            await onDevLogin({
              username: values.username.trim(),
              displayName: values.displayName?.trim() || undefined,
            });
          })}
          className="space-y-5 border-t border-[var(--border-subtle)] pt-5"
        >
          <h2 id={formHeadingId} className="text-base font-semibold">
            Локальный вход (Dev)
          </h2>

          <div className="space-y-1.5">
            <label htmlFor={usernameId} className="block text-sm font-medium">
              Идентификатор профиля <span aria-hidden="true">*</span>
            </label>
            <p id={usernameHintId} className="text-xs text-[var(--ink-muted)]">
              2–64 символа: латиница, цифры, точка, «_» или «-» (например, gm_alex).
            </p>
            <input
              id={usernameId}
              type="text"
              required
              minLength={2}
              maxLength={64}
              pattern="^[a-zA-Z0-9._-]+$"
              autoComplete="username"
              autoCorrect="off"
              autoCapitalize="none"
              spellCheck={false}
              enterKeyHint="next"
              aria-invalid={showUsernameError ? 'true' : 'false'}
              aria-describedby={
                showUsernameError ? `${usernameHintId} ${usernameErrorId}` : usernameHintId
              }
              className="form-control w-full rounded-lg px-3 py-2"
              {...register('username')}
            />
            {showUsernameError && (
              <p
                id={usernameErrorId}
                className="flex items-center gap-1.5 text-sm text-[var(--danger)]"
              >
                <AlertCircle className="h-4 w-4 shrink-0" aria-hidden="true" />
                <span>Ошибка: {errors.username?.message}</span>
              </p>
            )}
          </div>

          <div className="space-y-1.5">
            <label htmlFor={displayNameId} className="block text-sm font-medium">
              Отображаемое имя
            </label>
            <p id={displayNameHintId} className="text-xs text-[var(--ink-muted)]">
              Необязательно — до 80 символов. По умолчанию используется идентификатор.
            </p>
            <input
              id={displayNameId}
              type="text"
              maxLength={80}
              autoComplete="name"
              enterKeyHint="done"
              aria-invalid={showDisplayNameError ? 'true' : 'false'}
              aria-describedby={
                showDisplayNameError
                  ? `${displayNameHintId} ${displayNameErrorId}`
                  : displayNameHintId
              }
              className="form-control w-full rounded-lg px-3 py-2"
              {...register('displayName')}
            />
            {showDisplayNameError && (
              <p
                id={displayNameErrorId}
                className="flex items-center gap-1.5 text-sm text-[var(--danger)]"
              >
                <AlertCircle className="h-4 w-4 shrink-0" aria-hidden="true" />
                <span>Ошибка: {errors.displayName?.message}</span>
              </p>
            )}
          </div>

          <div aria-live="polite" className="min-h-5 text-sm text-[var(--danger)]">
            {serverError ? (
              <span className="inline-flex items-center gap-1.5">
                <AlertCircle className="h-4 w-4 shrink-0" aria-hidden="true" />
                <span>Ошибка входа: {serverError}</span>
              </span>
            ) : null}
          </div>

          <Button type="submit" disabled={isSubmitting} className="w-full">
            <LogIn className="h-4 w-4" aria-hidden="true" />
            <span>{isSubmitting ? 'Выполняется вход…' : 'Войти в dev-сессию'}</span>
          </Button>
        </form>
      )}
    </Card>
  );
}
