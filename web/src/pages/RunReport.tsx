import { useEffect, useState } from "react";
import { Alert, Anchor, Box, Center, Group, Loader, Stack, Text, Title } from "@mantine/core";
import { useQuery } from "@tanstack/react-query";
import { useTranslation } from "react-i18next";
import { Link as RouterLink, useLocation, useParams } from "react-router-dom";
import { hasStatus } from "../api/http";
import { getRun, type Run } from "../api/runs";
import ProblemAlert from "../components/ProblemAlert";
import ResultCard from "../components/ResultCard";
import { RUNS_PATH } from "../authStore";
import { useDocumentTitle } from "../hooks/useDocumentTitle";
import { cardId, cardIdFromHash, formatInstant } from "../utils/report";

function Fact({ label, children }: { label: string; children: string }) {
  return (
    <div>
      <Text component="dt" size="xs" c="dimmed">
        {label}
      </Text>
      <Text component="dd" m={0}>
        {children}
      </Text>
    </div>
  );
}

/**
 * The header and one card per result; the card the address's fragment names opens, scrolls into view and takes focus once the run is
 * here. The fragment is read once, when the run appears (a later change of the address, the skip link's `#main-content` once, must not
 * close the card the reader came for), and two results with the same repo name and pack share a fragment: the first one is the target.
 */
function RunBody({ run }: { run: Run }) {
  const { t } = useTranslation();
  const { hash } = useLocation();
  const [target] = useState(() => cardIdFromHash(hash));
  const targetResult = target === null ? undefined : run.results.find((result) => cardId(result) === target)?.id;
  // Only the cards the reader opened or closed are remembered, by result id: an untouched card is open exactly when it is the target.
  const [toggled, setToggled] = useState<Record<number, boolean>>({});
  useEffect(() => {
    if (target === null) return;
    const card = document.getElementById(target);
    card?.scrollIntoView();
    // After the scroll, so the focus does not scroll a second time: the reader lands on the card's own button.
    card?.querySelector<HTMLElement>("h2 > button")?.focus({ preventScroll: true });
  }, [target]);
  return (
    <>
      <Box component="dl" m={0} data-tour="run-summary">
        <Group gap="xl" wrap="wrap">
          <Fact label={t("runs.report.kind")}>{t(`runs.kind.${run.kind}`)}</Fact>
          <Fact label={t("runs.report.started")}>{formatInstant(run.startedAt)}</Fact>
          <Fact label={t("runs.report.finished")}>{formatInstant(run.finishedAt)}</Fact>
          <Fact label={t("runs.report.version")}>{run.anubisVersion}</Fact>
          <Fact label={t("runs.report.results")}>{String(run.results.length)}</Fact>
        </Group>
      </Box>
      {run.results.length === 0 ? (
        <Text c="dimmed">{t("runs.report.noResults")}</Text>
      ) : (
        <Stack gap="sm" role="group" aria-label={t("runs.report.cards")} data-tour="run-results">
          {run.results.map((result) => (
            <ResultCard
              key={result.id}
              result={result}
              open={toggled[result.id] ?? result.id === targetResult}
              onToggle={() => setToggled((previous) => ({ ...previous, [result.id]: !(previous[result.id] ?? result.id === targetResult) }))}
            />
          ))}
        </Stack>
      )}
    </>
  );
}

function RunLoaded({ runId }: { runId: string }) {
  const { t } = useTranslation();
  const run = useQuery({ queryKey: ["run", runId], queryFn: ({ signal }) => getRun(runId, signal) });
  if (run.isPending) {
    return (
      <Center mih={200}>
        <Loader aria-label={t("common.loading")} />
      </Center>
    );
  }
  if (hasStatus(run.error, 404)) {
    return (
      <Alert color="gray" variant="light" title={t("runs.report.notFoundTitle")}>
        {t("runs.report.notFound")}
      </Alert>
    );
  }
  if (run.isError) return <ProblemAlert error={run.error} onRetry={() => void run.refetch()} />;
  return <RunBody run={run.data} />;
}

/** `/runs/:runId`: one kept run. `#<repoName>/<pack>` (the evidence links Toadie shows) lands on that result's card. */
export default function RunReport() {
  const { t } = useTranslation();
  const { runId = "" } = useParams();
  useDocumentTitle(t("runs.report.title", { id: runId }));
  return (
    <Stack>
      <Anchor component={RouterLink} to={RUNS_PATH} size="sm">
        {t("runs.report.back")}
      </Anchor>
      <Title order={1} size="h2">{t("runs.report.title", { id: runId })}</Title>
      {/* Keyed by run: opening a card of one run never carries over to another. */}
      <RunLoaded key={runId} runId={runId} />
    </Stack>
  );
}
