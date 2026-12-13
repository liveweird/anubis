import { Anchor, Badge, Code, Group, List, Stack, Text, Title } from "@mantine/core";
import { useTranslation } from "react-i18next";
import { Link as RouterLink } from "react-router-dom";
import type { ResultDetail } from "../api/runs";
import { packPath } from "../authStore";
import { formatNumber } from "../utils/report";
import { BAD_TEXT } from "../tones";

type Check = ResultDetail["checks"][number];
type Finding = Check["findings"][number];

const SEVERITY_COLORS: Record<Finding["severity"], string> = { LOW: "gray", MEDIUM: "orange", HIGH: "red" };

function CheckBlock({ check, pack }: { check: Check; pack: string }) {
  const { t, i18n } = useTranslation();
  const provenance = check.provenance ? t("runs.detail.provenance", check.provenance) : null;
  const duration = check.durationMs === null ? t("runs.detail.noDuration") : t("runs.detail.duration", { ms: formatNumber(check.durationMs, i18n.language) });
  return (
    <Stack gap={4}>
      <Group gap="sm" align="baseline">
        <Title order={4} size="h5">{check.id}</Title>
        <Anchor component={RouterLink} to={`${packPath(pack)}#check-${check.id}`} size="sm" aria-label={t("runs.detail.complyWith", { check: check.id })}>
          {t("runs.detail.comply")}
        </Anchor>
      </Group>
      <Text size="sm" c="dimmed">
        {provenance ? `${duration} · ${provenance}` : duration}
      </Text>
      {check.error !== null && (
        <Text size="sm" c={BAD_TEXT}>
          {t("runs.detail.error", { message: check.error })}
        </Text>
      )}
      {check.notApplicable !== null && (
        <Text size="sm" c="dimmed">
          {t("runs.detail.notApplicable", { reason: check.notApplicable })}
        </Text>
      )}
      {check.findingCount > 0 && (
        <>
          <Text size="sm" fw={500}>
            {t("runs.detail.findings", { kept: check.findings.length, total: check.findingCount })}
          </Text>
          <List listStyleType="none" spacing={4} aria-label={t("runs.detail.findingsList", { check: check.id })}>
            {check.findings.map((finding, index) => (
              // A finding has no id of its own and the list is only ever read, never reordered.
              <List.Item key={`${finding.path}:${finding.line}:${index}`}>
                <Code>{finding.line === null ? finding.path : t("runs.detail.line", { path: finding.path, line: finding.line })}</Code>{" "}
                <Badge size="sm" variant="light" color={SEVERITY_COLORS[finding.severity]}>
                  {t(`runs.detail.severity.${finding.severity}`)}
                </Badge>{" "}
                <Text component="span" size="sm">
                  {finding.message}
                </Text>
              </List.Item>
            ))}
          </List>
        </>
      )}
    </Stack>
  );
}

/**
 * A result's checks: how long each took, its error or why it did not apply, and its findings ("N of M kept": the store keeps the first
 * 200), and beside each a link to how to comply with it, on the page of the result's [pack].
 */
export default function ChecksList({ checks, pack }: { checks: Check[]; pack: string }) {
  return (
    <Stack gap="md">
      {checks.map((check) => (
        <CheckBlock key={check.id} check={check} pack={pack} />
      ))}
    </Stack>
  );
}
