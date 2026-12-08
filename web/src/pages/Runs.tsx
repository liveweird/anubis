import { Anchor, Box, Center, Code, Group, Loader, Pagination, Stack, Table, Text, Title } from "@mantine/core";
import { keepPreviousData, useQuery } from "@tanstack/react-query";
import { Trans, useTranslation } from "react-i18next";
import { Link as RouterLink, useNavigate, useSearchParams } from "react-router-dom";
import { getRuns, RUNS_PAGE_SIZE, type RunSummary, type Verdict } from "../api/runs";
import ProblemAlert from "../components/ProblemAlert";
import VerdictBadge from "../components/VerdictBadge";
import { useDocumentTitle } from "../hooks/useDocumentTitle";
import { formatInstant } from "../utils/report";

const VERDICT_ORDER: Verdict[] = ["PASS", "FAIL", "ERROR", "NOT_APPLICABLE"];

/** The page the address asks for (`?page=2`): a positive whole number, else the first. */
function pageOf(raw: string | null): number {
  const page = Number(raw);
  return Number.isInteger(page) && page >= 1 ? page : 1;
}

function runPath(run: RunSummary): string {
  return `/runs/${encodeURIComponent(run.id)}`;
}

/** The kept runs, newest first, a page at a time; a row (or its started link) opens the run's report. */
export default function Runs() {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const [params, setParams] = useSearchParams();
  const page = pageOf(params.get("page"));
  useDocumentTitle(t("runs.title"));
  // The previous page stays on screen while the next one loads, so the pager under the finger does not vanish.
  const runs = useQuery({
    queryKey: ["runs", page, RUNS_PAGE_SIZE],
    queryFn: ({ signal }) => getRuns(page, RUNS_PAGE_SIZE, signal),
    placeholderData: keepPreviousData,
  });

  let body;
  if (runs.isPending) {
    body = (
      <Center mih={200}>
        <Loader aria-label={t("common.loading")} />
      </Center>
    );
  } else if (runs.isError) {
    body = <ProblemAlert error={runs.error} onRetry={() => void runs.refetch()} />;
  } else if (runs.data.total === 0) {
    body = (
      <Stack gap="xs">
        <Title order={2} size="h3">{t("runs.empty.title")}</Title>
        <Text c="dimmed">
          <Trans i18nKey="runs.empty.hint" components={{ code: <Code /> }} />
        </Text>
      </Stack>
    );
  } else {
    const { items, total, pageSize } = runs.data;
    const pages = Math.ceil(total / pageSize);
    body = (
      <Stack gap="sm">
        {items.length === 0 ? (
          <Text c="dimmed">{t("runs.list.pastEnd")}</Text>
        ) : (
          <Table.ScrollContainer minWidth={560}>
            <Table aria-label={t("runs.list.label")} highlightOnHover withRowBorders>
              <Table.Thead>
                <Table.Tr>
                  <Table.Th scope="col">{t("runs.list.started")}</Table.Th>
                  <Table.Th scope="col">{t("runs.list.kind")}</Table.Th>
                  <Table.Th scope="col">{t("runs.list.version")}</Table.Th>
                  <Table.Th scope="col" ta="end">{t("runs.list.results")}</Table.Th>
                  <Table.Th scope="col">{t("runs.list.verdicts")}</Table.Th>
                </Table.Tr>
              </Table.Thead>
              <Table.Tbody>
                {items.map((run) => (
                  <Table.Tr
                    key={run.id}
                    style={{ cursor: "pointer" }}
                    onClick={(event) => {
                      // A Ctrl/Cmd-click is the reader asking for another tab: only the link (below) knows how, so the row leaves it.
                      if (event.ctrlKey || event.metaKey) return;
                      void navigate(runPath(run));
                    }}
                  >
                    <Table.Th scope="row" fw={500}>
                      {/* The row is clickable for a pointer; the link is what a keyboard and a screen reader reach. */}
                      <Anchor component={RouterLink} to={runPath(run)} onClick={(event) => event.stopPropagation()}>
                        {formatInstant(run.startedAt)}
                      </Anchor>
                    </Table.Th>
                    <Table.Td>{t(`runs.kind.${run.kind}`)}</Table.Td>
                    <Table.Td>{run.anubisVersion}</Table.Td>
                    <Table.Td ta="end">{run.results}</Table.Td>
                    <Table.Td>
                      <Group gap={6}>
                        {VERDICT_ORDER.filter((verdict) => run.verdicts[verdict]).map((verdict) => (
                          <VerdictBadge key={verdict} verdict={verdict} count={run.verdicts[verdict]} />
                        ))}
                      </Group>
                    </Table.Td>
                  </Table.Tr>
                ))}
              </Table.Tbody>
            </Table>
          </Table.ScrollContainer>
        )}
        <Group justify="space-between" align="center">
          <Text size="sm" c="dimmed">
            {t("runs.list.total", { count: total })}
          </Text>
          {pages > 1 && (
            <Box component="nav" aria-label={t("runs.list.pagination")}>
              <Pagination
                value={page}
                total={pages}
                onChange={(next) => setParams({ page: String(next) })}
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
      <Title order={1} size="h2">{t("runs.title")}</Title>
      {body}
    </Stack>
  );
}
