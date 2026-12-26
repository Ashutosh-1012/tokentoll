export const ENV = {
  API_BASE_URL: (import.meta.env.VITE_API_BASE_URL as string | undefined)?.replace(/\/$/, "") ?? "",
  APP_TITLE: (import.meta.env.VITE_APP_TITLE as string | undefined) || "LLM Gateway Console",
} as const;
