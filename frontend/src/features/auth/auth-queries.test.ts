import { afterEach, describe, expect, it, vi } from 'vitest';
import { currentUserQueryOptions } from './auth-queries';

type QueryFn = (context: unknown) => Promise<unknown>;

async function runCurrentUserQuery() {
  return (currentUserQueryOptions.queryFn as unknown as QueryFn)({});
}

describe('currentUserQueryOptions', () => {
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it('returns null when the session is not authenticated', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValue(
        new Response(
          JSON.stringify({
            title: 'Unauthorized',
            status: 401,
            detail: 'Authentication required',
          }),
          { status: 401, headers: { 'Content-Type': 'application/problem+json' } },
        ),
      ),
    );

    await expect(runCurrentUserQuery()).resolves.toBeNull();
  });

  it('returns the user profile for an active session', async () => {
    const user = {
      id: '5a5c2f14-0e4c-4a5e-9f1c-0a1f3d1f0b11',
      displayName: 'Master Alex',
      role: 'USER',
    };
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValue(
        new Response(JSON.stringify(user), {
          status: 200,
          headers: { 'Content-Type': 'application/json' },
        }),
      ),
    );

    await expect(runCurrentUserQuery()).resolves.toEqual(user);
  });

  it('rethrows unexpected server errors', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValue(
        new Response(JSON.stringify({ title: 'Internal Server Error', status: 500 }), {
          status: 500,
          headers: { 'Content-Type': 'application/problem+json' },
        }),
      ),
    );

    await expect(runCurrentUserQuery()).rejects.toThrow('Internal Server Error');
  });
});
