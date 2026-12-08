import { lazy, Suspense } from "react";
import { Loader, Table, Text } from "@mantine/core";
import { useTranslation } from "react-i18next";
import type { History, Measurement } from "../api/runs";
import { formatNumber, formatSigned, isImprovement, lastChange, trendValues, withUnit } from "../utils/report";
import { BAD_TEXT, GOOD_TEXT } from "../tones";

const Sparkline = lazy(() => import("./Sparkline"));

/** What the trend has become: still loading, failed to load, or here. */
export type Trend = { state: "pending" } | { state: "failed" } | { state: "ready"; history: History };

function ChangeCell({ change, direction, trend }: { change: number | null; direction: Measurement["direction"]; trend: Trend }) {
  const { t, i18n } = useTranslation();
  if (trend.state === "pending") return <Loader size="xs" aria-label={t("common.loading")} />;
  if (trend.state === "failed") return <>—</>;
  if (change === null) return <Text size="sm" c="dimmed">{t("runs.detail.change.first")}</Text>;
  const better = isImprovement(change, direction);
  if (better === null) return <Text size="sm" c="dimmed">{t("runs.detail.change.none")}</Text>;
  return (
    <Text size="sm" c={better ? GOOD_TEXT : BAD_TEXT}>
      {t(better ? "runs.detail.change.better" : "runs.detail.change.worse", { amount: formatSigned(change, i18n.language) })}
    </Text>
  );
}

/** The sparkline of two values or more, coloured by whether the last step went the good way, with its values said in words. */
function TrendCell({ values, change, direction }: { values: number[]; change: number; direction: Measurement["direction"] }) {
  const { t, i18n } = useTranslation();
  const number = (value: number) => formatNumber(value, i18n.language);
  const better = isImprovement(change, direction);
  const color = better === null ? "gray.6" : better ? "teal.7" : "red.7";
  const label = t("runs.detail.trend", {
    count: values.length,
    first: number(values[0]),
    last: number(values[values.length - 1]),
    min: number(Math.min(...values)),
    max: number(Math.max(...values)),
  });
  return (
    <Suspense fallback={null}>
      <Sparkline values={values} label={label} color={color} />
    </Suspense>
  );
}

function MeasurementRow({ measurement, trend }: { measurement: Measurement; trend: Trend }) {
  const { i18n } = useTranslation();
  const number = (value: number) => formatNumber(value, i18n.language);
  const values = trend.state === "ready" ? trendValues(trend.history, measurement) : [];
  const change = lastChange(values);
  return (
    <Table.Tr>
      <Table.Th scope="row" fw={500}>{`${measurement.check} · ${measurement.name}`}</Table.Th>
      <Table.Td ta="end">{withUnit(number(measurement.value), measurement.unit)}</Table.Td>
      <Table.Td ta="end">{measurement.baseline === null ? "—" : withUnit(number(measurement.baseline), measurement.unit)}</Table.Td>
      <Table.Td>
        <ChangeCell change={change} direction={measurement.direction} trend={trend} />
      </Table.Td>
      <Table.Td>{change !== null && <TrendCell values={values} change={change} direction={measurement.direction} />}</Table.Td>
    </Table.Tr>
  );
}

/** A result's measurements: the value, the accepted baseline, the change since the previous point of the trend, and the trend as a sparkline. */
export default function MeasurementsTable({ measurements, trend, label }: { measurements: Measurement[]; trend: Trend; label: string }) {
  const { t } = useTranslation();
  return (
    <Table.ScrollContainer minWidth={560}>
      <Table aria-label={label} withRowBorders striped>
        <Table.Thead>
          <Table.Tr>
            <Table.Th scope="col">{t("runs.detail.colMeasurement")}</Table.Th>
            <Table.Th scope="col" ta="end">{t("runs.detail.colValue")}</Table.Th>
            <Table.Th scope="col" ta="end">{t("runs.detail.colBaseline")}</Table.Th>
            <Table.Th scope="col">{t("runs.detail.colChange")}</Table.Th>
            <Table.Th scope="col">{t("runs.detail.colTrend")}</Table.Th>
          </Table.Tr>
        </Table.Thead>
        <Table.Tbody>
          {measurements.map((measurement) => (
            <MeasurementRow key={`${measurement.check}/${measurement.name}`} measurement={measurement} trend={trend} />
          ))}
        </Table.Tbody>
      </Table>
    </Table.ScrollContainer>
  );
}
