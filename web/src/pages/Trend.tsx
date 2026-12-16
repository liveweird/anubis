import { lazy, Suspense } from "react";
import { Anchor, Box, Center, Group, Loader, Pagination, Stack, Table, Text, Title } from "@mantine/core";
import { keepPreviousData, useQuery, type UseQueryResult } from "@tanstack/react-query";
import { useTranslation } from "react-i18next";
import { Link as RouterLink, useSearchParams } from "react-router-dom";
import { getTrend, TREND_PAGE_SIZE, type PairTrend, type ScorePoint } from "../api/overview";
import { hasStatus } from "../api/http";
import AcceptedBaselines from "../components/AcceptedBaselines";
import ProblemAlert from "../components/ProblemAlert";
import VerdictBadge from "../components/VerdictBadge";
import { OVERVIEW_PATH } from "../authStore";
import { useDocumentTitle } from "../hooks/useDocumentTitle";
import { cardPath, formatInstant, formatNumber, pageOf, shortCommit } from "../utils/report";

const ScoreTrendChart = lazy(() => import("../components/ScoreTrendChart"));

/** The page's own words for a pair that has no results to show: no such pair, or an address that does not name one. */
function NoSuchPair() {
  const { t } = useTranslation();
  useDocumentTitle(t("overview.pair.notFoundTitle"));
  return (
    <Stack>
      <Anchor component={RouterLink} to={OVERVIEW_PATH} size="sm">
        {t("overview.pair.back")}
      </Anchor>
      <Title order={1} size="h2">{t("overview.pair.notFoundTitle")}</Title>
    </Stack>
  );
}

/** The pair's scores as a chart, oldest first, when two results of the page have one; else a sentence (the table below says all). */
function ScoreChart({ items, name, pack }: { items: ScorePoint[]; name: string; pack: string }) {
  const { t, i18n } = useTranslation();
  const values = items.flatMap((point) => (point.score === null ? [] : [point.score]));
  if (values.length < 2) return <Text c="dimmed">{t("overview.pair.tooFew")}</Text>;
  const number = (value: number) => formatNumber(value, i18n.language);
  const label = t("runs.detail.trend", {
    count: values.length,
    first: number(values[values.length - 1]),
    last: number(values[0]),
    min: number(Math.min(...values)),
    max: number(Math.max(...values)),
  });
  // The page holds newest first; a chart reads left to right in time.
  const points = items.map((point) => ({ label: formatInstant(point.at), score: point.score })).reverse();
  return (
    <Suspense fallback={null}>
      <ScoreTrendChart points={points} ariaLabel={`${name} · ${pack}: ${label}`} />
    </Suspense>
  );
}

function ResultsTable({ items, name, pack }: { items: ScorePoint[]; name: string; pack: string }) {
  const { t, i18n } = useTranslation();
  return (
    <Table.ScrollContainer minWidth={480} data-tour="trend-results">
      <Table aria-label={t("overview.pair.table", { repo: name, pack })} highlightOnHover withRowBorders>
        <Table.Thead>
          <Table.Tr>
            <Table.Th scope="col">{t("runs.report.finished")}</Table.Th>
            <Table.Th scope="col">{t("overview.pair.verdict")}</Table.Th>
            <Table.Th scope="col" ta="end">{t("overview.pair.score")}</Table.Th>
            <Table.Th scope="col">{t("overview.pair.commit")}</Table.Th>
          </Table.Tr>
        </Table.Thead>
        <Table.Tbody>
          {items.map((point) => (
            <Table.Tr key={point.resultId}>
              <Table.Th scope="row" fw={500}>
                <Anchor component={RouterLink} to={cardPath(point.runId, { name, pack })}>
                  {formatInstant(point.at)}
                </Anchor>
              </Table.Th>
              <Table.Td>
                <VerdictBadge verdict={point.verdict} />
              </Table.Td>
              <Table.Td ta="end">{formatNumber(point.score, i18n.language)}</Table.Td>
              <Table.Td ff="monospace">{point.commit === null ? "—" : shortCommit(point.commit)}</Table.Td>
            </Table.Tr>
          ))}
        </Table.Tbody>
      </Table>
    </Table.ScrollContainer>
  );
}

/** The pair's page once the query has an answer or a failure to show: the heading, the chart and the table, or why there are none. */
function PairTrendView({ repo, pack, page, onPage, trend }: { repo: string; pack: string; page: number; onPage: (page: number) => void; trend: UseQueryResult<PairTrend> }) {
  const { t } = useTranslation();
  const name = trend.data?.name ?? pack;
  const heading = trend.data ? `${trend.data.name} · ${trend.data.pack}` : pack;
  useDocumentTitle(heading);

  let body;
  if (trend.isPending) {
    body = (
      <Center mih={200}>
        <Loader aria-label={t("common.loading")} />
      </Center>
    );
  } else if (trend.isError) {
    body = <ProblemAlert error={trend.error} onRetry={() => void trend.refetch()} />;
  } else {
    const { items, total, pageSize, acceptances } = trend.data;
    const pages = Math.ceil(total / pageSize);
    body = (
      <Stack gap="sm">
        {items.length === 0 ? <Text c="dimmed">{t("overview.pair.pastEnd")}</Text> : <ScoreChart items={items} name={name} pack={pack} />}
        <AcceptedBaselines acceptances={acceptances} name={name} pack={pack} />
        {items.length > 0 && <ResultsTable items={items} name={name} pack={pack} />}
        <Group justify="space-between" align="center">
          <Text size="sm" c="dimmed">
            {t("overview.pair.total", { count: total })}
          </Text>
          {pages > 1 && (
            <Box component="nav" aria-label={t("overview.pair.pagination")}>
              <Pagination
                value={page}
                total={pages}
                onChange={onPage}
                withEdges
                getControlProps={(control) => ({ "aria-label": t(`runs.list.control.${control}`) })}
              />
            </Box>
          )}
        </Group>
      </Stack>
    );
  }

  return (
    <Stack>
      <Anchor component={RouterLink} to={OVERVIEW_PATH} size="sm">
        {t("overview.pair.back")}
      </Anchor>
      <div>
        <Title order={1} size="h2">{heading}</Title>
        <Text size="sm" c="dimmed">{repo}</Text>
      </div>
      {body}
    </Stack>
  );
}

/** One pair's kept results, newest first, a page at a time. The server's 404 (no such pair) and 400 (not an address) are both a not-found page. */
function PairTrendPage({ repo, pack }: { repo: string; pack: string }) {
  const [params, setParams] = useSearchParams();
  const page = pageOf(params.get("page"));
  // The previous page stays on screen while the next one loads, so the pager under the finger does not vanish.
  const trend = useQuery({
    queryKey: ["trend", repo, pack, page, TREND_PAGE_SIZE],
    queryFn: ({ signal }) => getTrend(repo, pack, page, TREND_PAGE_SIZE, signal),
    placeholderData: keepPreviousData,
  });
  if (hasStatus(trend.error, 404) || hasStatus(trend.error, 400)) return <NoSuchPair />;
  return <PairTrendView repo={repo} pack={pack} page={page} onPage={(next) => setParams({ repo, pack, page: String(next) })} trend={trend} />;
}

/** `/trend?repo=<address>&pack=<id>`: a repo and pack pair's kept results over time. An address that names no pair is a not-found page. */
export default function Trend() {
  const [params] = useSearchParams();
  const repo = params.get("repo");
  const pack = params.get("pack");
  if (repo === null || repo === "" || pack === null || pack === "") return <NoSuchPair />;
  // Keyed by the pair: the page of one never carries over to another.
  return <PairTrendPage key={`${repo}\n${pack}`} repo={repo} pack={pack} />;
}
