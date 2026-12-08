import { type ReactElement } from "react";
import { render, type RenderOptions } from "@testing-library/react";
import { MantineProvider } from "@mantine/core";
import { MemoryRouter } from "react-router-dom";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { cssVariablesResolver, theme } from "../theme";

interface Options extends Omit<RenderOptions, "wrapper"> {
  route?: string;
  /** `location.state` for the initial entry: the router's `from` hand-off after a redirect to the sign-in page. */
  state?: unknown;
  queryClient?: QueryClient;
}

/** Renders `ui` in the app's providers (Mantine in test mode, a query client without retries, a memory router at `route`). */
export function renderWithProviders(ui: ReactElement, options: Options = {}) {
  const { route = "/", state, queryClient: suppliedQueryClient, ...rest } = options;
  // The route's path, query and fragment, split the way the router's `location` spells them (the fragment is what a run report's card is addressed by).
  const url = new URL(route, "http://anubis.test");
  const entry = state === undefined ? route : { pathname: url.pathname, search: url.search, hash: url.hash, state };
  const queryClient = suppliedQueryClient ?? new QueryClient({
    defaultOptions: { queries: { retry: false } },
  });
  return render(ui, {
    wrapper: ({ children }) => (
      <MantineProvider env="test" theme={theme} cssVariablesResolver={cssVariablesResolver}>
        <QueryClientProvider client={queryClient}>
          <MemoryRouter initialEntries={[entry]}>{children}</MemoryRouter>
        </QueryClientProvider>
      </MantineProvider>
    ),
    ...rest,
  });
}

export { act, fireEvent, screen, waitFor, within } from "@testing-library/react";
