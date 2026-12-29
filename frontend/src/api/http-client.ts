export interface ProblemDetailError {
  title?: string;
  status?: number;
  detail?: string;
  traceId?: string;
  errors?: Record<string, string>;
  currentVersion?: number;
}

export class ApiError extends Error {
  readonly status: number;
  readonly statusText: string;
  readonly problem?: ProblemDetailError;

  constructor(status: number, statusText: string, problem?: ProblemDetailError) {
    super(problem?.detail ?? problem?.title ?? `Request failed (${status})`);
    this.name = 'ApiError';
    this.status = status;
    this.statusText = statusText;
    this.problem = problem;
  }
}

function readCookie(name: string): string | undefined {
  if (typeof document === 'undefined') {
    return undefined;
  }
  const prefix = `${name}=`;
  const parts = document.cookie.split(';');
  for (const part of parts) {
    const trimmed = part.trim();
    if (trimmed.startsWith(prefix)) {
      return decodeURIComponent(trimmed.slice(prefix.length));
    }
  }
  return undefined;
}

export const customFetch = async <T>(url: string, options: RequestInit = {}): Promise<T> => {
  const method = (options.method ?? 'GET').toUpperCase();
  const headers = new Headers(options.headers);

  if (options.body && !(options.body instanceof FormData) && !headers.has('Content-Type')) {
    headers.set('Content-Type', 'application/json');
  }

  if (method !== 'GET' && method !== 'HEAD' && method !== 'OPTIONS') {
    const xsrfToken = readCookie('XSRF-TOKEN');
    if (xsrfToken && !headers.has('X-XSRF-TOKEN')) {
      headers.set('X-XSRF-TOKEN', xsrfToken);
    }
  }

  const response = await fetch(url, {
    ...options,
    method,
    headers,
    credentials: 'include',
  });

  if (!response.ok) {
    let problem: ProblemDetailError | undefined;
    try {
      problem = (await response.json()) as ProblemDetailError;
    } catch {
      problem = undefined;
    }
    throw new ApiError(response.status, response.statusText, problem);
  }

  if (response.status === 204) {
    return {
      data: undefined,
      status: response.status,
      headers: response.headers,
    } as T;
  }

  const text = await response.text();
  const data = text ? (JSON.parse(text) as unknown) : undefined;
  return {
    data,
    status: response.status,
    headers: response.headers,
  } as T;
};

export default customFetch;
