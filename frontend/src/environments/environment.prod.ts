export const environment = {
  production: true,
  // Same-origin: nginx serves the SPA and reverse-proxies /api to the backend.
  apiBaseUrl: '/api',
  pollingIntervalMs: 5000,
  useSse: true
};
