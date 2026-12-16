import { Table, Text, Title } from "@mantine/core";
import { useTranslation } from "react-i18next";
import type { PairTrend } from "../api/overview";
import { baselineMove, formatInstant } from "../utils/report";

/**
 * A pair's baseline re-acceptances (`anubis baseline accept`), newest first, as a section of its trend page; nothing at all when there
 * are none. The reason is the user's own text: rendered as text, line breaks kept.
 */
export default function AcceptedBaselines({ acceptances, name, pack }: { acceptances: PairTrend["acceptances"]; name: string; pack: string }) {
  const { t, i18n } = useTranslation();
  if (acceptances.length === 0) return null;
  const noBaseline = t("runs.accepted.noBaseline");
  return (
    <section data-tour="trend-baselines">
      <Title order={2} size="h4">{t("overview.pair.acceptedTitle")}</Title>
      <Text size="sm" c="dimmed" mb="xs">{t("overview.pair.acceptedIntro")}</Text>
      <Table.ScrollContainer minWidth={560}>
        <Table aria-label={t("overview.pair.acceptedTable", { repo: name, pack })} withRowBorders>
          <Table.Thead>
            <Table.Tr>
              <Table.Th scope="col">{t("overview.pair.acceptedAt")}</Table.Th>
              <Table.Th scope="col">{t("overview.pair.acceptedMeasurement")}</Table.Th>
              <Table.Th scope="col">{t("overview.pair.acceptedBaseline")}</Table.Th>
              <Table.Th scope="col">{t("overview.pair.acceptedReason")}</Table.Th>
            </Table.Tr>
          </Table.Thead>
          <Table.Tbody>
            {acceptances.map((acceptance) => (
              <Table.Tr key={acceptance.id}>
                <Table.Th scope="row" fw={500}>
                  <time dateTime={acceptance.acceptedAt}>{formatInstant(acceptance.acceptedAt)}</time>
                </Table.Th>
                <Table.Td>{`${acceptance.check} · ${acceptance.measurement}`}</Table.Td>
                <Table.Td>{baselineMove(acceptance.oldValue, acceptance.newValue, i18n.language, noBaseline)}</Table.Td>
                <Table.Td style={{ whiteSpace: "pre-wrap", overflowWrap: "anywhere" }}>{acceptance.reason}</Table.Td>
              </Table.Tr>
            ))}
          </Table.Tbody>
        </Table>
      </Table.ScrollContainer>
    </section>
  );
}
