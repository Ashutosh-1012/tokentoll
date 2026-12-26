import { ENV } from "./env";

const TOKEN_STORAGE_KEY = "lgk_admin_token";

export class ApiError extends Error {
  readonly status: number;
  readonly type: string;
  readonly requestId?: string;

  constructor(status: number, type: string, message: string, requestId?: string) {
    super(message);
    this.name = "ApiError";
    this.status = status;
    this.type = type;
    this.requestId = requestId;
  }
}

export function getStoredAdminToken(): string | null {
  try {
    return sessionStorage.getItem(TOKEN_STORAGE_KEY);
  } catch {
    return null;
  }
}

export function setStoredAdminToken(token: string | null): void {
  try {
    if (!token) {
      sessionStorage.removeItem(TOKEN_STORAGE_KEY);
    } else {
      sessionStorage.setItem(TOKEN_STORAGE_KEY, token);
    }
  } catch {
    // Ignore storage access errors in restricted browsers
  }
}

export interface RequestOptions extends RequestInit {
  tokenOverride?: string;
}

export async function apiFetch<T>(path: string, options: RequestOptions = {}): Promise<T> {
  const { tokenOverride, headers, ...rest } = options;
  const token = tokenOverride ?? getStoredAdminToken();
  const url = `${ENV.API_BASE_URL}${path}`;

  const mergedHeaders = new Headers(headers);
  if (token && !mergedHeaders.has("Authorization")) {
    mergedHeaders.set("Authorization", `Bearer ${token}`);
  }
  if (rest.body && !mergedHeaders.has("Content-Type")) {
    mergedHeaders.set("Content-Type", "application/json");
  }

  const response = await fetch(url, {
    ...rest,
    headers: mergedHeaders,
  });

  if (!response.ok) {
    let type = "http_error";
    let message = response.statusText || `Request failed (${response.status})`;
    let requestId = response.headers.get("X-Request-Id") ?? undefined;

    try {
      const json = (await response.json()) as {
        error?: { type?: string; message?: string; request_id?: string };
      };
      if (json.error) {
        type = json.error.type ?? type;
        message = json.error.message ?? message;
        requestId = json.error.request_id ?? requestId;
      }
    } catch {
      // Fallback to status text when error body is not JSON
    }
    throw new ApiError(response.status, type, message, requestId);
  }

  if (response.status === 204) {
    return undefined as T;
  }
  return (await response.json()) as T;
}
