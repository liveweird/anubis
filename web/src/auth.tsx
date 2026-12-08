import { useSyncExternalStore, type ReactElement } from "react";
import { Navigate, Outlet, useLocation } from "react-router-dom";
import { getToken } from "./api/session";
import { signInDestination, subscribeAuth, type SignInLocationState } from "./authStore";

function useAuthenticated(): boolean {
  return useSyncExternalStore(subscribeAuth, () => getToken() !== null);
}

/** The signed-in routes: an anonymous visitor goes to the sign-in page, remembering where they were headed (path, query and fragment). */
export function RequireAuth(): ReactElement {
  const authenticated = useAuthenticated();
  const location = useLocation();
  if (!authenticated) {
    return <Navigate to="/login" state={{ from: location }} replace />;
  }
  return <Outlet />;
}

/** The sign-in page's guard: a signed-in visitor is sent on to the saved destination. */
export function RedirectIfAuthed({ children }: { children: ReactElement }): ReactElement {
  const authenticated = useAuthenticated();
  const location = useLocation();
  if (authenticated) {
    return <Navigate to={signInDestination(location.state as SignInLocationState)} replace />;
  }
  return children;
}
