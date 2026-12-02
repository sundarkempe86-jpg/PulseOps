export class ApiError extends Error {
  readonly status: number;

  constructor(status: number, message: string) {
    super(message);
    this.status = status;
  }
}

export async function api<T>(path: string, options: { token?: string; method?: string; data?: object; signal?: AbortSignal } = {}): Promise<T> {
  const headers = new Headers({ Accept: 'application/json, application/problem+json' });
  if (options.token) headers.set('Authorization', 'Bearer ' + options.token);
  if (options.data) headers.set('Content-Type', 'application/json');
  const response = await fetch('/api' + path, {
    method: options.method,
    headers,
    body: options.data ? JSON.stringify(options.data) : undefined,
    signal: options.signal,
    cache: 'no-store',
  });
  if (!response.ok) {
    const problem = await response.json().catch(() => null);
    const fallback = response.status === 401 ? 'Invalid credentials or expired session.'
      : response.status === 400 ? 'Check the values and try again.'
      : response.status === 429 ? 'The server is busy. Try again in a moment.'
      : 'Request failed (' + response.status + ').';
    throw new ApiError(response.status, problem?.detail ?? fallback);
  }
  const body = await response.text();
  return body ? JSON.parse(body) as T : undefined as T;
}
