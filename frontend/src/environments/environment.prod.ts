export const environment = {
  production: true,
  // Same-origin: nginx serves the SPA and reverse-proxies /api to the backend.
  apiBaseUrl: '/api',
  pollingIntervalMs: 5000,
  useSse: true,
  /**
   * Shows one-click fill buttons for the DataLoader-seeded accounts on the
   * login page. Set false wherever DISPATCHHUB_SEED_ENABLED is false - the two
   * belong together.
   */
  showDemoLogins: true
};
