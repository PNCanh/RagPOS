import type { ApiErrorResponse, LineErrorDto, RejectionClass } from "../types/product-inventory";

const VALID_REJECTION_CLASSES = new Set<RejectionClass>([
  "DEFINITIVE_BUSINESS_REJECTION",
  "IDEMPOTENCY_CONFLICT",
  "IN_PROGRESS",
  "TRANSIENT_OR_UNCERTAIN",
  "AUTH_OR_PERMISSION",
]);

export class ApiError extends Error {
  readonly status: number;
  readonly code: string;
  readonly rejectionClass: RejectionClass;
  readonly fieldErrors: Record<string, string>;
  readonly lineErrors: LineErrorDto[];

  constructor({
    status,
    code,
    rejectionClass,
    message,
    fieldErrors = {},
    lineErrors = [],
  }: {
    status: number;
    code: string;
    rejectionClass: RejectionClass;
    message: string;
    fieldErrors?: Record<string, string>;
    lineErrors?: LineErrorDto[];
  }) {
    super(message);
    this.name = "ApiError";
    this.status = status;
    this.code = code;
    this.rejectionClass = rejectionClass;
    this.fieldErrors = fieldErrors;
    this.lineErrors = lineErrors;
  }
}

function isValidRejectionClass(value: unknown): value is RejectionClass {
  return typeof value === "string" && VALID_REJECTION_CLASSES.has(value as RejectionClass);
}

function classifyFallbackRejection(status: number): RejectionClass {
  if (status === 401 || status === 403) {
    return "AUTH_OR_PERMISSION";
  }
  // Never assume 4xx without an explicit contract rejectionClass is definitive.
  return "TRANSIENT_OR_UNCERTAIN";
}

function sanitizeClientErrorMessage(rawMessage: unknown, status: number): string {
  if (typeof rawMessage !== "string") {
    return `Yêu cầu thất bại hoặc chưa xác định kết quả (mã ${status}).`;
  }
  const trimmed = rawMessage.trim();
  if (!trimmed) {
    return `Yêu cầu thất bại hoặc chưa xác định kết quả (mã ${status}).`;
  }
  const lower = trimmed.toLowerCase();
  if (
    lower.includes("<!doctype") ||
    lower.includes("<html") ||
    lower.includes("<body") ||
    lower.includes("exception:") ||
    lower.includes("\tat ") ||
    lower.includes("sqlstate") ||
    trimmed.length > 400
  ) {
    return `Yêu cầu thất bại hoặc chưa xác định kết quả (mã ${status}). Vui lòng kiểm tra trạng thái thao tác.`;
  }
  return trimmed;
}

let refreshPromise: Promise<boolean> | null = null;

async function refreshSession(): Promise<boolean> {
  if (!refreshPromise) {
    refreshPromise = fetch("/api/auth/refresh", {
      method: "POST",
      credentials: "include",
    })
      .then((res) => res.ok)
      .catch(() => false)
      .finally(() => {
        refreshPromise = null;
      });
  }
  return refreshPromise;
}

export interface ApiFetchOptions extends Omit<RequestInit, "body"> {
  body?: unknown;
  idempotencyKey?: string;
  skipAuthRefresh?: boolean;
  allowEmptyResponse?: boolean;
  timeoutMs?: number;
  validateResponse?: (data: unknown) => boolean;
}

export async function apiFetch<T>(path: string, options: ApiFetchOptions = {}): Promise<T> {
  const {
    body,
    idempotencyKey,
    skipAuthRefresh = false,
    allowEmptyResponse = false,
    timeoutMs = 15_000,
    validateResponse,
    headers: customHeaders,
    signal: callerSignal,
    ...init
  } = options;

  const headers = new Headers(customHeaders);
  if (body !== undefined && !headers.has("Content-Type")) {
    headers.set("Content-Type", "application/json");
  }
  if (idempotencyKey) {
    headers.set("Idempotency-Key", idempotencyKey);
  }

  const serializedBody =
    body !== undefined ? (typeof body === "string" ? body : JSON.stringify(body)) : undefined;

  const perform = async (): Promise<Response> => {
    const controller = new AbortController();
    const onCallerAbort = () => controller.abort();
    if (callerSignal) {
      if (callerSignal.aborted) controller.abort();
      else callerSignal.addEventListener("abort", onCallerAbort, { once: true });
    }
    const timer =
      timeoutMs > 0
        ? setTimeout(() => {
            controller.abort();
          }, timeoutMs)
        : null;

    try {
      return await fetch(path, {
        ...init,
        headers,
        credentials: "include",
        body: serializedBody,
        signal: controller.signal,
      });
    } catch (err) {
      const isTimeout = err instanceof Error && err.name === "AbortError";
      throw new ApiError({
        status: 0,
        code: isTimeout ? "REQUEST_TIMEOUT" : "NETWORK_ERROR",
        rejectionClass: "TRANSIENT_OR_UNCERTAIN",
        message: isTimeout
          ? "Yêu cầu quá thời gian chờ. Vui lòng kiểm tra trạng thái thao tác trước khi gửi lại."
          : "Không thể kết nối tới máy chủ. Vui lòng kiểm tra trạng thái thao tác trước khi gửi lại.",
      });
    } finally {
      if (timer) clearTimeout(timer);
      if (callerSignal) callerSignal.removeEventListener("abort", onCallerAbort);
    }
  };

  let response = await perform();

  if (
    response.status === 401 &&
    !skipAuthRefresh &&
    !path.startsWith("/api/auth/refresh") &&
    !path.startsWith("/api/auth/login")
  ) {
    const refreshed = await refreshSession();
    if (refreshed) {
      response = await perform();
    }
  }

  if (response.status === 202) {
    throw new ApiError({
      status: 202,
      code: "OPERATION_ACCEPTED_PENDING",
      rejectionClass: "IN_PROGRESS",
      message: "Hệ thống đã tiếp nhận yêu cầu nhưng chưa hoàn tất xử lý. Vui lòng kiểm tra kết quả.",
    });
  }

  const text = await response.text();
  const trimmed = text.trim();
  let parsed: unknown = null;
  let jsonValid = false;
  if (trimmed) {
    try {
      parsed = JSON.parse(trimmed);
      jsonValid = true;
    } catch {
      parsed = null;
      jsonValid = false;
    }
  }

  if (!response.ok) {
    const err = jsonValid && parsed && typeof parsed === "object" ? (parsed as Partial<ApiErrorResponse>) : null;
    const code = typeof err?.code === "string" && err.code.trim() ? err.code.trim() : `HTTP_${response.status}`;
    const rejectionClass =
      response.status >= 500 || response.status === 0
        ? "TRANSIENT_OR_UNCERTAIN"
        : isValidRejectionClass(err?.rejectionClass)
          ? err.rejectionClass
          : classifyFallbackRejection(response.status);
    throw new ApiError({
      status: response.status,
      code,
      rejectionClass,
      message: sanitizeClientErrorMessage(err?.message, response.status),
      fieldErrors: err?.fieldErrors && typeof err.fieldErrors === "object" ? err.fieldErrors : {},
      lineErrors: Array.isArray(err?.lineErrors) ? err.lineErrors : [],
    });
  }

  if (!trimmed) {
    if (allowEmptyResponse) {
      return undefined as T;
    }
    throw new ApiError({
      status: response.status,
      code: "EMPTY_RESPONSE",
      rejectionClass: "TRANSIENT_OR_UNCERTAIN",
      message: "Máy chủ trả về phản hồi rỗng. Vui lòng kiểm tra trạng thái thao tác trước khi gửi lại.",
    });
  }

  if (!jsonValid || (validateResponse && !validateResponse(parsed))) {
    throw new ApiError({
      status: response.status,
      code: "INVALID_RESPONSE_BODY",
      rejectionClass: "TRANSIENT_OR_UNCERTAIN",
      message: "Phản hồi từ máy chủ không đúng cấu trúc dữ liệu hợp lệ. Vui lòng kiểm tra trạng thái thao tác.",
    });
  }

  return parsed as T;
}
