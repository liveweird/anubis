import { Alert, Anchor, Center, Code, Group, Loader, Stack, Table, Text, Title, VisuallyHidden } from "@mantine/core";
import { IconInfoCircle } from "@tabler/icons-react";
import { useQuery } from "@tanstack/react-query";
import { Trans, useTranslation } from "react-i18next";
import { Link as RouterLink } from "react-router-dom";
import { getOverview, type OverviewCell } from "../api/overview";
import { packPath } from "../authStore";
import ProblemAlert from "../components/ProblemAlert";
import RunnerLine from "../components/RunnerLine";
import TrendArrow from "../components/TrendArrow";
import VerdictBadge from "../components/VerdictBadge";
import { useDocumentTitle } from "../hooks/useDocumentTitle";
import { overviewMatrix } from "../utils/overview";
import { cardPath, formatAge, formatInstant, formatNumber, staleDays, trendPath } from "../utils/report";

/** A stale cell's opacity: the text is toned down, not faded out (dark grey text stays above 4.5:1 on white). */
const STALE_OPACITY = 0.8;

/**
 * One pair's latest kept result: its verdict, its score (a link to the card in the run that kept it), the change since last, its age and the trend link.
 * A result kept more than 30 days ago is dimmed, never hidden: the verdict and the score stay, and the age is said in words too.
 */
function Cell({ cell, now }: { cell: OverviewCell; now: number }) {
  const { t, i18n } = useTranslation();
  const { result } = cell;
  const names = { repo: result.name, pack: result.pack };
  const score = result.score === null ? t("runs.card.noScore") : t("runs.card.score", { score: formatNumber(result.score, i18n.language) });
  const stale = staleDays(cell.at, now);
  const staleLabel = stale === null ? undefined : t("overview.stale", { count: stale });
  return (
    <Stack gap={4} align="flex-start" data-stale={stale === null ? undefined : ""} title={staleLabel} opacity={stale === null ? undefined : STALE_OPACITY}>
      {staleLabel !== undefined && <VisuallyHidden>{staleLabel}</VisuallyHidden>}
      <Group gap="xs" wrap="nowrap">
        <VerdictBadge verdict={result.verdict} />
        <Anchor component={RouterLink} to={cardPath(cell.runId, result)} aria-label={t("overview.open", { ...names, score })} size="sm">
          {score}
        </Anchor>
        <TrendArrow score={result.score} previousScore={result.previousScore} />
      </Group>
      <Group gap="xs" wrap="nowrap">
        <Text size="xs" c="dimmed" component="span">
          <time dateTime={cell.at} title={formatInstant(cell.at)}>
            {formatAge(cell.at, i18n.language, now)}
          </time>
        </Text>
        <Anchor component={RouterLink} to={trendPath(result.repo, result.pack)} aria-label={t("overview.trendLabel", names)} size="xs">
          {t("overview.trendLink")}
        </Anchor>
      </Group>
    </Stack>
  );
}

function Matrix({ items, now }: { items: OverviewCell[]; now: number }) {
  const { t } = useTranslation();
  const { packs, rows } = overviewMatrix(items);
  return (
    <Table.ScrollContainer minWidth={560} data-tour="overview-matrix">
      <Table aria-label={t("overview.table")} withRowBorders>
        <Table.Thead>
          <Table.Tr>
            <Table.Th scope="col">{t("overview.repo")}</Table.Th>
            {packs.map((pack) => (
              <Table.Th key={pack} scope="col">
                <Anchor component={RouterLink} to={packPath(pack)} inherit>{pack}</Anchor>
              </Table.Th>
            ))}
          </Table.Tr>
        </Table.Thead>
        <Table.Tbody>
          {rows.map((row) => (
            <Table.Tr key={row.repo}>
              <Table.Th scope="row" fw={500}>
                {row.name}
                <Text size="xs" c="dimmed" fw={400}>{row.repo}</Text>
              </Table.Th>
              {row.cells.map((cell, index) => (
                <Table.Td key={packs[index]}>
                  {cell === null ? (
                    <>
                      <Text component="span" c="dimmed" aria-hidden>—</Text>
                      <VisuallyHidden>{t("overview.none")}</VisuallyHidden>
                    </>
                  ) : (
                    <Cell cell={cell} now={now} />
                  )}
                </Table.Td>
              ))}
            </Table.Tr>
          ))}
        </Table.Tbody>
      </Table>
    </Table.ScrollContainer>
  );
}

/** `/`: the latest kept result of every repo and pack, whichever run kept it, laid out as repos by packs. */
export default function Overview() {
  const { t } = useTranslation();
  useDocumentTitle(t("overview.title"));
  const overview = useQuery({ queryKey: ["overview"], queryFn: ({ signal }) => getOverview(signal) });

  let body;
  if (overview.isPending) {
    body = (
      <Center mih={200}>
        <Loader aria-label={t("common.loading")} />
      </Center>
    );
  } else if (overview.isError) {
    body = <ProblemAlert error={overview.error} onRetry={() => void overview.refetch()} />;
  } else if (overview.data.items.length === 0) {
    body = (
      <Stack gap="xs">
        <Title order={2} size="h3">{t("runs.empty.title")}</Title>
        <Text c="dimmed">
          <Trans i18nKey="runs.empty.hint" components={{ code: <Code /> }} />
        </Text>
      </Stack>
    );
  } else {
    const { items, truncated } = overview.data;
    body = (
      <Stack gap="sm">
        {truncated && (
          <Alert color="gray" variant="light" icon={<IconInfoCircle />}>
            {t("overview.truncated", { count: items.length })}
          </Alert>
        )}
        {/* The age is told against the moment the answer arrived: a render never reads the clock. */}
        <Matrix items={items} now={overview.dataUpdatedAt} />
      </Stack>
    );
  }

  return (
    <Stack>
      <Title order={1} size="h2">{t("overview.title")}</Title>
      <RunnerLine />
      {body}
    </Stack>
  );
}
