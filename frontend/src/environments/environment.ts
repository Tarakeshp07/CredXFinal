export const environment = {
  production: false,
  apiBaseUrl: 'http://localhost:8080/api',
  /** Fallback poll cadence, used when SSE is off or the stream errors. */
  pollingIntervalMs: 5000,
  /** Server-Sent Events for live trip updates. Falsy falls back to polling. */
  useSse: true,
  /**
   * Shows one-click fill buttons for the DataLoader-seeded accounts on the
   * login page. Set false wherever DISPATCHHUB_SEED_ENABLED is false - the two
   * belong together.
   */
  showDemoLogins: true
};
