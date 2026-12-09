import { Badge, Table, Text } from "@mantine/core";
import { useTranslation } from "react-i18next";
import type { ResultDetail } from "../api/runs";
import { formatNumber } from "../utils/report";
import AcceptanceNote from "./AcceptanceNote";

type Threshold = ResultDetail["thresholds"][number];

const OUTCOME_COLORS: Record<Threshold["outcome"], string> = {
  HOLDS: "green",
  BREAKS: "red",
  UNMEASURED: "orange",
  NOT_APPLICABLE: "gray",
};

/**
 * A result's thresholds in the pack's order: the bound, the limit, the value, how far inside it, and why when it did not apply. A ratchet
 * whose baseline a person re-accepted says so under its reason, as of `now`.
 */
export default function ThresholdsTable({ thresholds, label, now }: { thresholds: Threshold[]; label: string; now: number }) {
  const { t, i18n } = useTranslation();
  const number = (value: number | null) => formatNumber(value, i18n.language);
  return (
    <Table.ScrollContainer minWidth={640}>
      <Table aria-label={label} withRowBorders striped>
        <Table.Thead>
          <Table.Tr>
            <Table.Th scope="col">{t("runs.detail.colCheck")}</Table.Th>
            <Table.Th scope="col">{t("runs.detail.colBound")}</Table.Th>
            <Table.Th scope="col" ta="end">{t("runs.detail.colLimit")}</Table.Th>
            <Table.Th scope="col" ta="end">{t("runs.detail.colValue")}</Table.Th>
            <Table.Th scope="col" ta="end">{t("runs.detail.colMargin")}</Table.Th>
            <Table.Th scope="col">{t("runs.detail.colOutcome")}</Table.Th>
            <Table.Th scope="col">{t("runs.detail.colReason")}</Table.Th>
          </Table.Tr>
        </Table.Thead>
        <Table.Tbody>
          {thresholds.map((threshold) => (
            <Table.Tr key={threshold.ordinal}>
              <Table.Th scope="row" fw={500}>{`${threshold.check} · ${threshold.measurement}`}</Table.Th>
              <Table.Td>{t(`runs.detail.bound.${threshold.kind}`)}</Table.Td>
              <Table.Td ta="end">{number(threshold.limit)}</Table.Td>
              <Table.Td ta="end">{number(threshold.value)}</Table.Td>
              <Table.Td ta="end">
                <Text component="span" inherit c={threshold.margin !== null && threshold.margin < 0 ? "red" : undefined}>
                  {number(threshold.margin)}
                </Text>
              </Table.Td>
              <Table.Td>
                <Badge variant="light" color={OUTCOME_COLORS[threshold.outcome]}>
                  {t(`runs.detail.outcome.${threshold.outcome}`)}
                </Badge>
              </Table.Td>
              <Table.Td>
                {threshold.reason ?? ""}
                {threshold.acceptance !== null && <AcceptanceNote acceptance={threshold.acceptance} now={now} />}
              </Table.Td>
            </Table.Tr>
          ))}
        </Table.Tbody>
      </Table>
    </Table.ScrollContainer>
  );
}
