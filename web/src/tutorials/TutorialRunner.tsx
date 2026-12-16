import { useEffect, useRef, useState } from "react";
import { Button, Group, Modal, Portal, Stack, Text } from "@mantine/core";
import { useTranslation } from "react-i18next";
import type { TutorialStep } from "./definitions";
import TutorialIllustration from "./TutorialIllustration";
import classes from "./TutorialRunner.module.css";

type Rect = { top: number; left: number; width: number; height: number };
type Placement = { spotlight: Rect; dialog?: { top: number; left: number } };

function visiblePlacement(target: string | undefined): Placement | null {
  if (!target) return null;
  const element = document.querySelector<HTMLElement>(`[data-tour="${target}"]`);
  if (!element) return null;
  const rect = element.getBoundingClientRect();
  const clippedWidth = Math.max(0, Math.min(rect.right, window.innerWidth) - Math.max(rect.left, 0));
  const clippedHeight = Math.max(0, Math.min(rect.bottom, window.innerHeight) - Math.max(rect.top, 0));
  if (clippedWidth * clippedHeight === 0) return null;

  const gap = 4;
  const left = Math.max(gap, rect.left - gap);
  const top = Math.max(gap, rect.top - gap);
  const placement: Placement = {
    spotlight: {
      top,
      left,
      width: Math.min(rect.right + gap, window.innerWidth - gap) - left,
      height: Math.min(rect.bottom + gap, window.innerHeight - gap) - top,
    },
  };
  if (window.innerWidth < 640) return placement;

  const margin = 12;
  const dialogGap = 16;
  const dialogWidth = Math.min(390, window.innerWidth - margin * 2);
  const rightRoom = window.innerWidth - rect.right;
  const leftRoom = rect.left;
  if (Math.max(rightRoom, leftRoom) >= dialogWidth + dialogGap) {
    placement.dialog = {
      left: rightRoom >= leftRoom ? rect.right + dialogGap : rect.left - dialogWidth - dialogGap,
      top: Math.max(margin, Math.min(rect.top, window.innerHeight - 440)),
    };
    return placement;
  }

  const dialogHeight = 440;
  const below = rect.bottom + dialogGap;
  placement.dialog = {
    left: Math.max(margin, (window.innerWidth - dialogWidth) / 2),
    top: below + dialogHeight <= window.innerHeight ? below : Math.max(margin, rect.top - dialogHeight - dialogGap),
  };
  return placement;
}

export default function TutorialRunner({ steps, onClose, onOpenLibrary }: {
  steps: readonly TutorialStep[];
  onClose: () => void;
  onOpenLibrary: () => void;
}) {
  const { t } = useTranslation();
  const primary = useRef<HTMLButtonElement>(null);
  const [index, setIndex] = useState(0);
  const [placement, setPlacement] = useState<Placement | null>(null);
  const step = steps[index];

  useEffect(() => {
    const measure = () => setPlacement(visiblePlacement(step?.target));
    measure();
    const observer = new MutationObserver(measure);
    observer.observe(document.body, { childList: true, subtree: true });
    window.addEventListener("resize", measure);
    window.addEventListener("scroll", measure, true);
    return () => {
      observer.disconnect();
      window.removeEventListener("resize", measure);
      window.removeEventListener("scroll", measure, true);
    };
  }, [step?.target]);

  if (!step) return null;
  const last = index === steps.length - 1;

  function goBack() {
    // The primary button stays mounted when Back disappears on the first step.
    if (index === 1) (primary.current as HTMLButtonElement).focus({ preventScroll: true });
    setIndex(index - 1);
  }

  return (
    <>
      {placement && (
        <Portal>
          <div
            className={classes.spotlight}
            style={placement.spotlight}
            aria-hidden="true"
            data-testid="tutorial-spotlight"
          />
        </Portal>
      )}
      <Modal
        opened
        onClose={onClose}
        title={<span aria-live="polite">{t(step.title)}</span>}
        centered={!placement?.dialog}
        size="sm"
        zIndex={300}
        returnFocus={false}
        closeOnClickOutside={false}
        overlayProps={{ backgroundOpacity: placement ? 0 : 0.62, blur: placement ? 0 : 1 }}
        closeButtonProps={{ "aria-label": t("tutorials.close") }}
        classNames={{ content: placement?.dialog ? classes.anchoredContent : undefined }}
        styles={placement?.dialog ? { content: { position: "fixed", ...placement.dialog, margin: 0 } } : undefined}
      >
        <Stack className={classes.body} gap="md">
          <Text size="xs" c="dimmed">
            {t("tutorials.progress", { current: index + 1, total: steps.length })}
          </Text>
          <Text size="sm">{t(step.body)}</Text>
          {step.illustration && <TutorialIllustration kind={step.illustration} />}
          <Group justify="space-between" align="center" wrap="wrap">
            <Button variant="subtle" color="gray" size="xs" onClick={onOpenLibrary}>
              {t("tutorials.allTutorials")}
            </Button>
            <Group gap="xs">
              {index > 0 && (
                <Button variant="default" size="xs" onClick={goBack}>
                  {t("tutorials.back")}
                </Button>
              )}
              <Button ref={primary} data-autofocus size="xs" onClick={last ? onClose : () => setIndex(index + 1)}>
                {t(last ? "tutorials.done" : "tutorials.next")}
              </Button>
            </Group>
          </Group>
        </Stack>
      </Modal>
    </>
  );
}
