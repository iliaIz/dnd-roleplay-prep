import { useQuery } from '@tanstack/react-query';
import { useNavigate } from '@tanstack/react-router';
import { AlertCircle, RefreshCw } from 'lucide-react';
import { useState } from 'react';
import { getGetCurrentUserQueryKey, useDevLogin } from '@/api/generated/endpoints';
import { ApiError } from '@/api/http-client';
import { AppShell } from '@/components/layout/AppShell';
import { Button } from '@/components/ui/button';
import { Card } from '@/components/ui/card';
import { queryClient } from '@/lib/query-client';
import { authProvidersQueryOptions } from './auth-queries';
import { type DevLoginValues, LoginForm } from './LoginForm';

interface LoginPageProps {
  oauthError: boolean;
}

function describeLoginError(error: unknown): string {
  if (error instanceof ApiError) {
    const fieldErrors = error.problem?.errors;
    if (fieldErrors) {
      const firstFieldError = Object.values(fieldErrors)[0];
      if (firstFieldError) {
        return firstFieldError;
      }
    }
    return error.problem?.detail ?? error.problem?.title ?? `Сервер вернул ошибку ${error.status}.`;
  }
  return 'Не удалось связаться с сервером. Проверьте подключение и попробуйте снова.';
}

export function LoginPage({ oauthError }: LoginPageProps) {
  const navigate = useNavigate();
  const providersQuery = useQuery(authProvidersQueryOptions);
  const devLogin = useDevLogin();
  const [serverError, setServerError] = useState<string | null>(null);

  const handleDevLogin = async (values: DevLoginValues) => {
    setServerError(null);
    try {
      const response = await devLogin.mutateAsync({ data: values });
      if (response.status !== 200) {
        setServerError('Сервер не подтвердил вход. Попробуйте снова.');
        return;
      }
      queryClient.setQueryData(getGetCurrentUserQueryKey(), response.data);
      await navigate({ to: '/', replace: true });
    } catch (error) {
      setServerError(describeLoginError(error));
    }
  };

  return (
    <AppShell>
      {providersQuery.isPending && (
        <Card className="mx-auto w-full max-w-md">
          <p role="status" className="text-sm text-[var(--ink-muted)]">
            Загружаем способы входа…
          </p>
        </Card>
      )}

      {providersQuery.isError && (
        <Card className="mx-auto w-full max-w-md space-y-4">
          <div role="alert" className="flex items-start gap-2 text-sm text-[var(--danger)]">
            <AlertCircle className="mt-0.5 h-4 w-4 shrink-0" aria-hidden="true" />
            <span>
              Не удалось загрузить способы входа. Проверьте, что бэкенд запущен, и повторите
              попытку.
            </span>
          </div>
          <Button variant="secondary" onClick={() => void providersQuery.refetch()}>
            <RefreshCw className="h-4 w-4" aria-hidden="true" />
            <span>Повторить</span>
          </Button>
        </Card>
      )}

      {providersQuery.isSuccess && (
        <LoginForm
          providers={providersQuery.data}
          onDevLogin={handleDevLogin}
          isSubmitting={devLogin.isPending}
          serverError={serverError}
          oauthError={oauthError}
        />
      )}
    </AppShell>
  );
}
