import { Alert, Anchor, Card, Center, Code, Group, List, Loader, Stack, Text, Title } from "@mantine/core";
import { IconInfoCircle } from "@tabler/icons-react";
import { useQuery } from "@tanstack/react-query";
import { useEffect, useState } from "react";
import { useTranslation } from "react-i18next";
import { Link as RouterLink, useLocation, useParams } from "react-router-dom";
import { hasStatus } from "../api/http";
import { getPack, type PackCheck, type PackDetail, type PackThreshold } from "../api/packs";
import { PACKS_PATH, packPath } from "../authStore";
import MarkdownView from "../components/MarkdownView";
import PackStatusBadge from "../components/PackStatusBadge";
import ProblemAlert from "../components/ProblemAlert";
import { useDocumentTitle } from "../hooks/useDocumentTitle";
import { descriptionParagraphs, newerVersion } from "../utils/packs";
import { cardIdFromHash, formatNumber } from "../utils/report";

/** One bound as a plain sentence: `broken_refs ≤ 0`, `line_pct ≥ 90`, or the ratchet's rule (its limit is each repo's baseline). */
function Bound({ threshold }: { threshold: PackThreshold }) {
  const { t, i18n } = useTranslation();
  return (
    <Text component="span" ff="monospace">
      {t(`packs.bound.${threshold.kind}`, { measurement: threshold.measurement, limit: formatNumber(threshold.limit, i18n.language) })}
    </Text>
  );
}

/** What one check measures, when it applies, the pack's bounds on it and, when Anubis ships it, how to comply with it. */
function CheckCard({ check }: { check: PackCheck }) {
  const { t } = useTranslation();
  return (
    <Card withBorder component="section" aria-labelledby={`check-${check.id}`} padding="sm">
      <Stack gap="xs">
        <Title order={3} size="h5" id={`check-${check.id}`} ff="monospace">{check.id}</Title>
        <Text size="sm">
          <Text component="span" fw={600}>{t("packs.checks.measures")}: </Text>
          {check.measures.map((name, index) => (
            <span key={name}>
              {index > 0 && ", "}
              <Code>{name}</Code>
            </span>
          ))}
        </Text>
        <Text size="sm">
          <Text component="span" fw={600}>{t("packs.checks.applies")}: </Text>
          {check.appliesTo.length === 0
            ? t("packs.checks.everyRepo")
            : t("packs.checks.traits", { traits: check.appliesTo.join(", ") })}
        </Text>
        <Text size="sm" fw={600}>{t("packs.checks.thresholds")}</Text>
        {check.thresholds.length === 0 ? (
          <Text size="sm" c="dimmed">{t("packs.checks.noThresholds")}</Text>
        ) : (
          <List size="sm" spacing={2}>
            {check.thresholds.map((threshold) => (
              <List.Item key={`${threshold.measurement}:${threshold.kind}`}><Bound threshold={threshold} /></List.Item>
            ))}
          </List>
        )}
        {check.guidance !== null && (
          <Stack gap={4} component="section" aria-labelledby={`check-${check.id}-comply`}>
            <Title order={4} size="sm" id={`check-${check.id}-comply`}>{t("packs.checks.comply")}</Title>
            <MarkdownView underHeading>{check.guidance}</MarkdownView>
          </Stack>
        )}
      </Stack>
    </Card>
  );
}

/**
 * The sections of the page. The card the address's fragment names (`#check-doc-references`, where the run report's "How to comply" links
 * lead) scrolls into view once the pack is here: the page is built after its data, so the browser's own jump to a fragment finds nothing.
 */
function Sections({ pack }: { pack: PackDetail }) {
  const { t } = useTranslation();
  const { hash } = useLocation();
  const [target] = useState(() => cardIdFromHash(hash));
  useEffect(() => {
    if (target !== null) document.getElementById(target)?.scrollIntoView();
  }, [target]);
  const newer = newerVersion(pack);
  return (
    <Stack gap="lg">
      {newer !== undefined && (
        <Alert color="gray" variant="light" icon={<IconInfoCircle />}>
          <Group gap="xs">
            {t("packs.newerVersion", { name: pack.name })}
            <Anchor component={RouterLink} to={packPath(newer.id)}>{t("packs.openNewer", { id: newer.id })}</Anchor>
          </Group>
        </Alert>
      )}
      <Stack gap="xs">
        {descriptionParagraphs(pack.description).map((paragraph, index) => (
          <Text key={index}>{paragraph}</Text>
        ))}
      </Stack>

      <Stack gap="xs" component="section" aria-labelledby="pack-adopted" data-tour="pack-adoption">
        <Title order={2} size="h4" id="pack-adopted">{t("packs.adopted.title")}</Title>
        {pack.adoptedBy === null ? (
          <Text>{t("packs.adoptionUnknown")}</Text>
        ) : pack.adoptedBy.length === 0 ? (
          <Text>{t("packs.adopted.none")}</Text>
        ) : (
          <Text>{pack.adoptedBy.join(", ")}</Text>
        )}
        <Text size="sm" c="dimmed">{t("packs.adoptionNote")}</Text>
      </Stack>

      <Stack gap="xs" component="section" aria-labelledby="pack-checks" data-tour="pack-checks">
        <Title order={2} size="h4" id="pack-checks">{t("packs.checks.title")}</Title>
        {pack.checks.map((check) => (
          <CheckCard key={check.id} check={check} />
        ))}
      </Stack>

      <Stack gap="xs" component="section" aria-labelledby="pack-changelog" data-tour="pack-changelog">
        <Title order={2} size="h4" id="pack-changelog">{t("packs.changelog.title")}</Title>
        <List spacing={2}>
          {pack.changelog.map((line, index) => (
            <List.Item key={index}>{line}</List.Item>
          ))}
        </List>
      </Stack>

      <Stack gap="xs" component="section" aria-labelledby="pack-versions">
        <Title order={2} size="h4" id="pack-versions">{t("packs.versions.title")}</Title>
        {pack.versions.length === 0 ? (
          <Text c="dimmed">{t("packs.versions.none")}</Text>
        ) : (
          <List spacing={2}>
            {pack.versions.map((version) => (
              <List.Item key={version.id}>
                <Group gap="xs">
                  <Anchor component={RouterLink} to={packPath(version.id)}>{version.id}</Anchor>
                  <PackStatusBadge status={version.status} />
                </Group>
              </List.Item>
            ))}
          </List>
        )}
      </Stack>
    </Stack>
  );
}

/** The page's own words for an id this release does not ship: an old or mistyped link. */
function NoSuchPack() {
  const { t } = useTranslation();
  return (
    <Stack>
      <Title order={1} size="h2">{t("packs.notFoundTitle")}</Title>
      <Text c="dimmed">{t("packs.notFoundMessage")}</Text>
    </Stack>
  );
}

function PackLoaded({ id }: { id: string }) {
  const { t } = useTranslation();
  const pack = useQuery({ queryKey: ["pack", id], queryFn: ({ signal }) => getPack(id, signal) });
  const missing = pack.isError && hasStatus(pack.error, 404);
  useDocumentTitle(missing ? t("packs.notFoundTitle") : id);
  if (pack.isPending) {
    return (
      <Center mih={200}>
        <Loader aria-label={t("common.loading")} />
      </Center>
    );
  }
  if (pack.isError) {
    return missing ? <NoSuchPack /> : <ProblemAlert error={pack.error} onRetry={() => void pack.refetch()} />;
  }
  return (
    <>
      <Group gap="sm" align="center">
        <Title order={1} size="h2" ff="monospace">{pack.data.id}</Title>
        <PackStatusBadge status={pack.data.status} />
        <Text c="dimmed">{t("packs.dimensionLine", { dimension: pack.data.dimension })}</Text>
      </Group>
      <Sections pack={pack.data} />
    </>
  );
}

/** `/packs/:id`: one pack version's catalogue page, the one an ADR links. */
export default function Pack() {
  const { t } = useTranslation();
  const { id = "" } = useParams();
  return (
    <Stack>
      <Anchor component={RouterLink} to={PACKS_PATH} size="sm">{t("packs.back")}</Anchor>
      {/* Keyed by id: one pack's answer never shows under another's heading. */}
      <PackLoaded key={id} id={id} />
    </Stack>
  );
}
