import { lazy, Suspense } from "react";
import { AppShell, Burger, Button, Group, NavLink, Text } from "@mantine/core";
import { useDisclosure } from "@mantine/hooks";
import { IconListDetails, IconLogout, IconPackage, IconTable } from "@tabler/icons-react";
import { useTranslation } from "react-i18next";
import { Link as RouterLink, Outlet, Route, Routes, useLocation, useNavigate } from "react-router-dom";
import { logout } from "./api/auth";
import { RedirectIfAuthed, RequireAuth } from "./auth";
import { flagSignedOut, OVERVIEW_PATH, PACKS_PATH, RUNS_PATH, TREND_PATH } from "./authStore";
import BrandLogo from "./components/BrandLogo";
import { RouteErrorBoundary } from "./components/ErrorBoundary";
import LanguageSwitcher from "./components/LanguageSwitcher";
import LoadingBlock from "./components/LoadingBlock";

const Login = lazy(() => import("./pages/Login"));
const Overview = lazy(() => import("./pages/Overview"));
const Trend = lazy(() => import("./pages/Trend"));
const Runs = lazy(() => import("./pages/Runs"));
const RunReport = lazy(() => import("./pages/RunReport"));
const Packs = lazy(() => import("./pages/Packs"));
const Pack = lazy(() => import("./pages/Pack"));
const NotFound = lazy(() => import("./pages/NotFound"));

function Shell() {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { pathname } = useLocation();
  const [opened, { toggle, close }] = useDisclosure();
  // Exactly the root and the pair pages: every path starts with `/`, so a prefix match would light the overview everywhere.
  const overviewActive = pathname === OVERVIEW_PATH || pathname === TREND_PATH;
  const runsActive = pathname === RUNS_PATH || pathname.startsWith(`${RUNS_PATH}/`);
  const packsActive = pathname === PACKS_PATH || pathname.startsWith(`${PACKS_PATH}/`);

  async function handleSignOut() {
    const revocation = logout();
    flagSignedOut();
    // The explicit navigation commits the cleared session and /login together. Broadcasting the
    // clear here can rerender RequireAuth on the old protected URL and save it as a login return.
    navigate("/login", { replace: true });
    await revocation;
  }

  return (
    <AppShell
      header={{ height: 48 }}
      navbar={{ width: 220, breakpoint: "sm", collapsed: { mobile: !opened } }}
      padding="md"
    >
      <AppShell.Header>
        {/* The href stays for a browser without scripts; with them the click only moves focus: following the fragment would rewrite
            the address (and a page that reads it, a run report's deep link, would lose its place). */}
        <a
          href="#main-content"
          className="skip-link"
          onClick={(event) => {
            event.preventDefault();
            // The shell below always renders it.
            (document.getElementById("main-content") as HTMLElement).focus();
          }}
        >
          {t("appShell.skipToContent")}
        </a>
        <Group h={48} px="md" justify="space-between" wrap="nowrap">
          <Group gap="sm" wrap="nowrap">
            <Burger
              opened={opened}
              onClick={toggle}
              hiddenFrom="sm"
              size="sm"
              aria-label={t("appShell.toggleMobileNav")}
              aria-expanded={opened}
            />
            <BrandLogo />
            <Text fw={600}>{t("appShell.brand")}</Text>
          </Group>
          <Group gap="sm" wrap="nowrap">
            <LanguageSwitcher />
            <Button
              variant="subtle"
              color="gray"
              size="compact-sm"
              leftSection={<IconLogout size={16} />}
              onClick={() => void handleSignOut()}
            >
              {t("appShell.signOut")}
            </Button>
          </Group>
        </Group>
      </AppShell.Header>

      <AppShell.Navbar p="xs" aria-label={t("appShell.navLabel")}>
        <NavLink
          component={RouterLink}
          to={OVERVIEW_PATH}
          label={t("appShell.nav.overview")}
          leftSection={<IconTable size={18} stroke={1.5} />}
          active={overviewActive}
          aria-current={overviewActive ? "page" : undefined}
          onClick={close}
        />
        <NavLink
          component={RouterLink}
          to={RUNS_PATH}
          label={t("appShell.nav.runs")}
          leftSection={<IconListDetails size={18} stroke={1.5} />}
          active={runsActive}
          aria-current={runsActive ? "page" : undefined}
          onClick={close}
        />
        <NavLink
          component={RouterLink}
          to={PACKS_PATH}
          label={t("appShell.nav.packs")}
          leftSection={<IconPackage size={18} stroke={1.5} />}
          active={packsActive}
          aria-current={packsActive ? "page" : undefined}
          onClick={close}
        />
      </AppShell.Navbar>

      <AppShell.Main id="main-content" tabIndex={-1}>
        {/* A page crash stays inside the main area: header and nav keep working, and navigating anywhere remounts the boundary. The
            inner Suspense keeps the shell mounted while a lazy page chunk loads. */}
        <RouteErrorBoundary>
          <Suspense fallback={<LoadingBlock />}>
            <Outlet />
          </Suspense>
        </RouteErrorBoundary>
      </AppShell.Main>
    </AppShell>
  );
}

export default function App() {
  return (
    <Suspense fallback={<LoadingBlock />}>
      <Routes>
        <Route
          path="/login"
          element={
            <RedirectIfAuthed>
              <Login />
            </RedirectIfAuthed>
          }
        />
        <Route element={<RequireAuth />}>
          <Route element={<Shell />}>
            <Route index element={<Overview />} />
            <Route path="trend" element={<Trend />} />
            <Route path="runs" element={<Runs />} />
            <Route path="runs/:runId" element={<RunReport />} />
            <Route path="packs" element={<Packs />} />
            <Route path="packs/:id" element={<Pack />} />
            {/* The authenticated catch-all is the LAST child. */}
            <Route path="*" element={<NotFound />} />
          </Route>
        </Route>
      </Routes>
    </Suspense>
  );
}
