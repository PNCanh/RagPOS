/**
 * Minimal typed fetch wrapper for the RagPOS gateway (same-origin `/api/*`, proxied by proxy.ts).
 * Cookies carry the session, so every call is `credentials: "same-origin"`.
 * On 401 the wrapper tries one refresh and replays the request.
 */
export type ApiError = {
  status: number;
  errorCode: string;
  message: string;
  fieldErrors: Record<string, string>;
  timestamp?: string;
};

export class ApiRequestError extends Error {
  readonly error: ApiError;
  constructor(error: ApiError) {
    super(error.message);
    this.name = "ApiRequestError";
    this.error = error;
  }
}

type Method = "GET" | "POST" | "PUT" | "PATCH" | "DELETE";

type RequestOptions = {
  body?: unknown;
  /** Sent as is instead of JSON (a file upload); replayed unchanged after a refresh. */
  raw?: { body: Blob; contentType: string };
  idempotencyKey?: string;
  signal?: AbortSignal;
  /** Skip the automatic refresh-and-retry (used by the auth endpoints themselves). */
  noRefresh?: boolean;
};

let refreshing: Promise<boolean> | null = null;

async function refreshSession(): Promise<boolean> {
  if (!refreshing) {
    refreshing = fetch("/api/auth/refresh", {
      method: "POST",
      credentials: "same-origin",
    })
      .then((res) => res.ok)
      .catch(() => false)
      .finally(() => {
        refreshing = null;
      });
  }
  return refreshing;
}

async function parseError(response: Response): Promise<ApiError> {
  try {
    const data = (await response.json()) as Partial<ApiError> & {
      code?: string;
      detail?: string;
    };
    return {
      status: response.status,
      errorCode: data.errorCode ?? data.code ?? "HTTP_ERROR",
      message: data.message ?? data.detail ?? `Yêu cầu thất bại (${response.status}).`,
      fieldErrors: data.fieldErrors ?? {},
      timestamp: data.timestamp,
    };
  } catch {
    return {
      status: response.status,
      errorCode: "HTTP_ERROR",
      message:
        response.status >= 500
          ? "Dịch vụ tạm thời không phản hồi. Vui lòng thử lại."
          : `Yêu cầu thất bại (${response.status}).`,
      fieldErrors: {},
    };
  }
}

async function request<T>(method: Method, path: string, options: RequestOptions = {}): Promise<T> {
  const headers: Record<string, string> = { Accept: "application/json" };
  if (options.raw) headers["Content-Type"] = options.raw.contentType;
  else if (options.body !== undefined) headers["Content-Type"] = "application/json";
  if (options.idempotencyKey) headers["Idempotency-Key"] = options.idempotencyKey;

  const send = () =>
    fetch(path, {
      method,
      headers,
      credentials: "same-origin",
      body: options.raw ? options.raw.body : options.body === undefined ? undefined : JSON.stringify(options.body),
      signal: options.signal,
    });

  let response: Response;
  try {
    response = await send();
  } catch {
    throw new ApiRequestError({
      status: 0,
      errorCode: "NETWORK_ERROR",
      message: "Không kết nối được máy chủ. Kiểm tra mạng rồi thử lại.",
      fieldErrors: {},
    });
  }

  if (response.status === 401 && !options.noRefresh && !path.startsWith("/api/auth/login")) {
    const refreshed = await refreshSession();
    if (refreshed) response = await send();
  }

  if (!response.ok) throw new ApiRequestError(await parseError(response));
  if (response.status === 204) return undefined as T;
  const text = await response.text();
  return (text ? JSON.parse(text) : undefined) as T;
}

export const api = {
  get: <T>(path: string, options?: RequestOptions) => request<T>("GET", path, options),
  post: <T>(path: string, body?: unknown, options?: RequestOptions) =>
    request<T>("POST", path, { ...options, body }),
  put: <T>(path: string, body?: unknown, options?: RequestOptions) =>
    request<T>("PUT", path, { ...options, body }),
  patch: <T>(path: string, body?: unknown, options?: RequestOptions) =>
    request<T>("PATCH", path, { ...options, body }),
  delete: <T>(path: string, options?: RequestOptions) => request<T>("DELETE", path, options),
};

/** Stable key for retry-safe POSTs (orders, payments, stock movements). */
export function newIdempotencyKey(): string {
  return typeof crypto !== "undefined" && "randomUUID" in crypto
    ? crypto.randomUUID()
    : `${Date.now()}-${Math.random().toString(16).slice(2)}`;
}

/** Human-readable message from any thrown value. */
export function errorMessage(error: unknown, fallback = "Đã xảy ra lỗi. Vui lòng thử lại."): string {
  if (error instanceof ApiRequestError) return error.error.message;
  if (error instanceof Error && error.message) return error.message;
  return fallback;
}

export function fieldErrors(error: unknown): Record<string, string> {
  return error instanceof ApiRequestError ? error.error.fieldErrors : {};
}
