export const environment = {
  production: false,
  apiBaseUrl: 'http://localhost:8080/api',
  /** Fallback poll cadence, used when SSE is off or the stream errors. */
  pollingIntervalMs: 5000,
  /** Server-Sent Events for live trip updates. Falsy falls back to polling. */
  useSse: true
};
