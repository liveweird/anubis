import { StrictMode } from "react";
import { createRoot } from "react-dom/client";
import { createBrowserRouter, RouterProvider } from "react-router-dom";
import { MantineProvider } from "@mantine/core";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import "@fontsource-variable/inter/index.css";
// The LAYERED Mantine stylesheet (`@layer mantine`): every unlayered rule of ours (index.css) wins regardless of stylesheet order.
import "@mantine/core/styles.layer.css";
import "./index.css";
import "./i18n";
import App from "./App.tsx";
import ErrorBoundary from "./components/ErrorBoundary";
import SessionBoundary from "./components/SessionBoundary";
import { shouldRetryQuery } from "./api/http";
import { cssVariablesResolver, theme } from "./theme";
import { bindSessionQueryCache } from "./utils/sessionQueryCache";

const queryClient = new QueryClient({
  // Never retry a 4xx; up to two retries for transient failures (see shouldRetryQuery).
  defaultOptions: { queries: { retry: shouldRetryQuery } },
});
bindSessionQueryCache(queryClient);

const router = createBrowserRouter([
  { path: "*", element: <SessionBoundary><App /></SessionBoundary> },
]);

// A redeploy invalidates the hashed lazy chunks: the first failed dynamic import reloads the
// page once to pick up the new index.html. Rate-limited via sessionStorage (at most one
// reload per minute) so a genuinely missing chunk can't loop; past that, the rejection falls
// through to the ErrorBoundary instead.
const CHUNK_RELOAD_KEY = "anubis.chunkReloadedAt";
window.addEventListener("vite:preloadError", (event) => {
  const lastReload = Number(sessionStorage.getItem(CHUNK_RELOAD_KEY) ?? 0);
  if (Date.now() - lastReload > 60_000) {
    event.preventDefault();
    sessionStorage.setItem(CHUNK_RELOAD_KEY, String(Date.now()));
    window.location.reload();
  }
});

createRoot(document.getElementById("root")!).render(
  <StrictMode>
    {/* No <ColorSchemeScript> here: rendered inside the React tree it never executes, and
        public/color-scheme.js already stamps the scheme on <html> before the bundle loads. */}
    <MantineProvider theme={theme} cssVariablesResolver={cssVariablesResolver} defaultColorScheme="auto">
      {/* Last-resort crash fallback; the navigation-resetting RouteErrorBoundary lives inside the shell (App.tsx). */}
      <ErrorBoundary>
        <QueryClientProvider client={queryClient}>
          <RouterProvider router={router} />
        </QueryClientProvider>
      </ErrorBoundary>
    </MantineProvider>
  </StrictMode>,
);
