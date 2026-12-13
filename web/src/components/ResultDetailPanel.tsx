import { Alert, Loader, Center, Stack, Text, Title } from "@mantine/core";
import { useQuery } from "@tanstack/react-query";
import { useTranslation } from "react-i18next";
import { hasStatus } from "../api/http";
import { getResult, getResultHistory, type ResultSummary } from "../api/runs";
import ChecksList from "./ChecksList";
import MeasurementsTable, { type Trend } from "./MeasurementsTable";
import ProblemAlert from "./ProblemAlert";
import ThresholdsTable from "./ThresholdsTable";

/** What an opened card shows: the result's thresholds, measurements with their trend, and checks with findings, read on opening. */
export default function ResultDetailPanel({ result }: { result: ResultSummary }) {
  const { t } = useTranslation();
  const name = `${result.name}/${result.pack}`;
  const detail = useQuery({ queryKey: ["result", result.id], queryFn: ({ signal }) => getResult(result.id, signal) });
  const history = useQuery({
    queryKey: ["result", result.id, "history"],
    queryFn: ({ signal }) => getResultHistory(result.id, signal),
  });

  if (detail.isPending) {
    return (
      <Center mih={80}>
        <Loader size="sm" aria-label={t("common.loading")} />
      </Center>
    );
  }
  if (detail.isError) {
    return hasStatus(detail.error, 404) ? (
      <Alert color="gray" variant="light">
        {t("runs.detail.notFound")}
      </Alert>
    ) : (
      <ProblemAlert error={detail.error} onRetry={() => void detail.refetch()} />
    );
  }

  const trend: Trend = history.isPending
    ? { state: "pending" }
    : history.isError
      ? { state: "failed" }
      : { state: "ready", history: history.data };
  const { thresholds, checks, measurements } = detail.data;
  return (
    <Stack gap="lg">
      {result.detailed ? (
        <section>
          <Title order={3} size="h4" mb="xs">
            {t("runs.detail.thresholds")}
          </Title>
          {thresholds.length === 0 ? (
            <Text c="dimmed">{t("runs.detail.noThresholds")}</Text>
          ) : (
            <ThresholdsTable thresholds={thresholds} label={t("runs.detail.thresholdsTable", { name })} now={detail.dataUpdatedAt} />
          )}
        </section>
      ) : (
        <Alert color="gray" variant="light">
          {t("runs.detail.keptWithoutDetail")}
        </Alert>
      )}
      <section>
        <Title order={3} size="h4" mb="xs">
          {t("runs.detail.measurements")}
        </Title>
        {trend.state === "failed" && (
          <Text size="sm" c="dimmed" mb="xs">
            {t("runs.detail.trendFailed")}
          </Text>
        )}
        {measurements.length === 0 ? (
          <Text c="dimmed">{t("runs.detail.noMeasurements")}</Text>
        ) : (
          <MeasurementsTable measurements={measurements} trend={trend} label={t("runs.detail.measurementsTable", { name })} />
        )}
      </section>
      {result.detailed && (
        <section>
          <Title order={3} size="h4" mb="xs">
            {t("runs.detail.checks")}
          </Title>
          {checks.length === 0 ? <Text c="dimmed">{t("runs.detail.noChecks")}</Text> : <ChecksList checks={checks} pack={result.pack} />}
        </section>
      )}
    </Stack>
  );
}
