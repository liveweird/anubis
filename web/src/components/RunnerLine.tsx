import { Alert, Code, List, Text } from "@mantine/core";
import { IconAlertTriangle, IconClockExclamation } from "@tabler/icons-react";
import { useQuery } from "@tanstack/react-query";
import { Trans, useTranslation } from "react-i18next";
import { getRunner, type RunnerHealth, type RunnerReason } from "../api/runner";
import { formatAge, formatSpan } from "../utils/report";

/** One reason the runner is not well, in words: the stale ones say how long ago, the errors how many in a row and what the newest said. */
function Reason({ reason, now }: { reason: RunnerReason; now: number }) {
  const { t, i18n } = useTranslation();
  // A stale reason always carries the instant it was last heard of; the errors' reason has none and does not word one.
  const span = reason.at === null ? "" : formatSpan(reason.at, i18n.language, now);
  const code = { components: { code: <Code /> }, values: { span } };
  if (reason.code === "CONSECUTIVE_ERRORS") {
    const words = t(reason.kind === "DUE" ? "overview.runner.errorsDue" : "overview.runner.errorsSweep", { n: reason.count });
    return (
      <>
        {words}
        {reason.note !== null && (
          <>
            {": "}
            <Code>{reason.note}</Code>
          </>
        )}
      </>
    );
  }
  if (reason.code === "NO_RECENT_KEPT_SWEEP") return <Trans i18nKey="overview.runner.unkeptSweep" {...code} />;
  return <Trans i18nKey={reason.kind === "DUE" ? "overview.runner.staleDue" : "overview.runner.staleSweep"} {...code} />;
}

/** The facts of a healthy runner in one line: when the due run was, and when a sweep was kept with how many results. */
function HealthyLine({ health, now }: { health: RunnerHealth; now: number }) {
  const { t, i18n } = useTranslation();
  const due = health.due.newest;
  const kept = health.sweep.newestKept;
  // A sweep the runner is set not to make (its newest setting is 0) is said so, not told by the age of an old one.
  const sweepOff = health.sweepHours === 0;
  const parts = [
    due === null ? t("overview.runner.noDueRun") : t("overview.runner.dueRun", { when: formatAge(due.startedAt, i18n.language, now) }),
    ...(sweepOff
      ? [t("overview.runner.sweepOff")]
      : health.sweep.newest === null
        ? []
        : [
            kept === null
              ? t("overview.runner.sweepNone")
              : t("overview.runner.sweepKept", { when: formatAge(kept.startedAt, i18n.language, now), count: kept.results }),
          ]),
  ];
  return <Text size="sm" c="dimmed" role="status" data-tour="runner-health">{t("overview.runner.line", { parts: parts.join(" · ") })}</Text>;
}

/**
 * The runner's health above the overview's matrix (0.26.0): a dimmed line when it is well ("Runner: due run 12 minutes ago · sweep 3
 * hours ago (40 results)"), a yellow alert when it is late and a red one when it keeps failing, each with the reasons the server gave.
 * A late runner is a `status` (polite): the page is not broken; a failing one is an `alert`. Ages are told against the server's clock, as
 * of the answer. The line never takes the page down: while it loads it is absent, and an answer that fails is one dimmed line.
 */
export default function RunnerLine() {
  const { t } = useTranslation();
  const runner = useQuery({ queryKey: ["runner"], queryFn: ({ signal }) => getRunner(signal) });
  if (runner.isPending) return null;
  if (runner.isError) return <Text size="sm" c="dimmed" role="status" data-tour="runner-health">{t("overview.runner.unavailable")}</Text>;
  const health = runner.data;
  const now = Date.parse(health.now);
  if (health.status === "UNKNOWN") return <Text size="sm" c="dimmed" role="status" data-tour="runner-health">{t("overview.runner.unknown")}</Text>;
  if (health.status === "OK") return <HealthyLine health={health} now={now} />;
  const failing = health.status === "FAILING";
  return (
    <Alert
      data-tour="runner-health"
      color={failing ? "red" : "yellow"}
      variant="light"
      role={failing ? "alert" : "status"}
      icon={failing ? <IconAlertTriangle /> : <IconClockExclamation />}
      title={t(failing ? "overview.runner.failingTitle" : "overview.runner.staleTitle")}
    >
      <List size="sm" spacing={2} listStyleType="none" withPadding={false}>
        {health.reasons.map((reason) => (
          <List.Item key={`${reason.code}-${reason.kind}`}>
            <Reason reason={reason} now={now} />
          </List.Item>
        ))}
      </List>
    </Alert>
  );
}
