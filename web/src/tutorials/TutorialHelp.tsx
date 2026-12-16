import { useEffect, useRef, useState } from "react";
import { ActionIcon, Button, Modal, SimpleGrid, Stack, Tooltip } from "@mantine/core";
import { IconHelpCircle, IconPlayerPlay } from "@tabler/icons-react";
import { useTranslation } from "react-i18next";
import { matchPath, useLocation, useNavigate } from "react-router-dom";
import { CHANGELOG_PATH, OVERVIEW_PATH, PACKS_PATH, RUNS_PATH, TREND_PATH } from "../authStore";
import { appTour, featureTutorials } from "./definitions";
import TutorialRunner from "./TutorialRunner";

const sections = [
  { path: OVERVIEW_PATH, label: "appShell.nav.overview", tutorial: "overview" },
  { path: RUNS_PATH, label: "appShell.nav.runs", tutorial: "runs" },
  { path: PACKS_PATH, label: "appShell.nav.packs", tutorial: "packs" },
  { path: CHANGELOG_PATH, label: "appShell.nav.changelog", tutorial: "changelog" },
] as const;

type Feature = keyof typeof featureTutorials;
const contextualRoutes = [
  { path: TREND_PATH, tutorial: "trend" },
  { path: `${RUNS_PATH}/:runId`, tutorial: "runReport" },
  { path: `${PACKS_PATH}/:id`, tutorial: "pack" },
] as const satisfies readonly { path: string; tutorial: Feature }[];
const routes = [...sections, ...contextualRoutes];

type View = "library" | { tutorial: Feature | "app"; destination?: string } | null;

export default function TutorialHelp({ onLaunch }: { onLaunch: () => void }) {
  const { t } = useTranslation();
  const location = useLocation();
  const navigate = useNavigate();
  const trigger = useRef<HTMLButtonElement>(null);
  const [view, setView] = useState<View>(null);
  const [locationKey, setLocationKey] = useState(location.key);
  const current = routes.find(({ path }) => matchPath(path, location.pathname))?.tutorial;

  // Only a library selection can carry a tutorial across navigation. Back/Forward
  // and changes to a page's query or fragment end the active guide.
  if (locationKey !== location.key) {
    setLocationKey(location.key);
    setView(view && view !== "library" && view.destination === location.pathname ? { tutorial: view.tutorial } : null);
  }

  const active = view !== null;
  useEffect(() => {
    if (!active) return;
    // The trigger stays mounted in the shared header for the life of this flow.
    const button = trigger.current as HTMLButtonElement;
    return () => {
      requestAnimationFrame(() => button.focus({ preventScroll: true }));
    };
  }, [active]);

  function startSection(section: (typeof sections)[number]) {
    if (section.tutorial === current) {
      setView({ tutorial: section.tutorial });
    } else {
      setView({ tutorial: section.tutorial, destination: section.path });
      void navigate(section.path);
    }
  }

  const label = t(current ? "tutorials.launch" : "tutorials.label");
  return (
    <>
      <Tooltip label={label} events={{ hover: true, focus: true, touch: false }}>
        <ActionIcon
          ref={trigger}
          size={44}
          variant="subtle"
          color="gray"
          aria-label={label}
          aria-haspopup="dialog"
          onClick={() => {
            onLaunch();
            setView(current ? { tutorial: current } : "library");
          }}
        >
          <IconHelpCircle size={18} aria-hidden="true" />
        </ActionIcon>
      </Tooltip>

      {view === "library" && (
        <Modal opened centered title={t("tutorials.label")} onClose={() => setView(null)}
          closeButtonProps={{ "aria-label": t("tutorials.close") }} returnFocus={false} closeOnClickOutside={false}>
          <Stack gap="md">
            <Button data-autofocus leftSection={<IconPlayerPlay size={16} aria-hidden="true" />}
              onClick={() => setView({ tutorial: "app" })}>
              {t("tutorials.quickTour")}
            </Button>
            <SimpleGrid cols={{ base: 1, xs: 2 }} spacing="xs">
              {sections.map((section) => (
                <Button key={section.tutorial} variant="default" onClick={() => startSection(section)}>
                  {t(section.label)}
                </Button>
              ))}
            </SimpleGrid>
          </Stack>
        </Modal>
      )}

      {view && view !== "library" && !view.destination && (
        <TutorialRunner
          steps={view.tutorial === "app" ? appTour : featureTutorials[view.tutorial]}
          onClose={() => setView(null)}
          onOpenLibrary={() => setView("library")}
        />
      )}
    </>
  );
}
