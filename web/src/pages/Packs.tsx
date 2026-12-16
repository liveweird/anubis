import { Anchor, Center, Group, Loader, Stack, Table, Text, Title, VisuallyHidden } from "@mantine/core";
import { useQuery } from "@tanstack/react-query";
import { useTranslation } from "react-i18next";
import { Link as RouterLink } from "react-router-dom";
import { getPacks, type PackSummary } from "../api/packs";
import { packPath } from "../authStore";
import PackStatusBadge from "../components/PackStatusBadge";
import ProblemAlert from "../components/ProblemAlert";
import { useDocumentTitle } from "../hooks/useDocumentTitle";
import { groupByName } from "../utils/packs";

/** The rules that adopted a pack version, or a dash that says (to a reader too) that none is known to have. */
function AdoptedBy({ rules }: { rules: string[] | null }) {
  const { t } = useTranslation();
  // Null is not "none": the store did not answer, so nobody knows.
  if (rules === null) return <Text size="sm" c="dimmed">{t("packs.adoptionUnknown")}</Text>;
  if (rules.length > 0) return <>{rules.join(", ")}</>;
  return (
    <>
      <Text component="span" c="dimmed" aria-hidden>—</Text>
      <VisuallyHidden>{t("packs.notAdopted")}</VisuallyHidden>
    </>
  );
}

function VersionsTable({ name, versions }: { name: string; versions: PackSummary[] }) {
  const { t } = useTranslation();
  return (
    <Table.ScrollContainer minWidth={520}>
      <Table aria-label={t("packs.table", { name })} withRowBorders>
        <Table.Thead>
          <Table.Tr>
            <Table.Th scope="col">{t("packs.version")}</Table.Th>
            <Table.Th scope="col">{t("packs.status")}</Table.Th>
            <Table.Th scope="col">{t("packs.dimension")}</Table.Th>
            <Table.Th scope="col">{t("packs.adoptedBy")}</Table.Th>
          </Table.Tr>
        </Table.Thead>
        <Table.Tbody>
          {versions.map((pack) => (
            <Table.Tr key={pack.id}>
              <Table.Th scope="row" fw={500}>
                <Group gap="xs" wrap="nowrap">
                  <Anchor component={RouterLink} to={packPath(pack.id)}>{pack.id}</Anchor>
                  {pack.newest && versions.length > 1 && <Text size="xs" c="dimmed" component="span">{t("packs.newest")}</Text>}
                </Group>
              </Table.Th>
              <Table.Td><PackStatusBadge status={pack.status} /></Table.Td>
              <Table.Td>{pack.dimension}</Table.Td>
              <Table.Td><AdoptedBy rules={pack.adoptedBy} /></Table.Td>
            </Table.Tr>
          ))}
        </Table.Tbody>
      </Table>
    </Table.ScrollContainer>
  );
}

/** `/packs`: every pack version this release ships, grouped by name, the newest version of a name first. */
export default function Packs() {
  const { t } = useTranslation();
  useDocumentTitle(t("packs.title"));
  const packs = useQuery({ queryKey: ["packs"], queryFn: ({ signal }) => getPacks(signal) });

  let body;
  if (packs.isPending) {
    body = (
      <Center mih={200}>
        <Loader aria-label={t("common.loading")} />
      </Center>
    );
  } else if (packs.isError) {
    body = <ProblemAlert error={packs.error} onRetry={() => void packs.refetch()} />;
  } else if (packs.data.items.length === 0) {
    body = <Text c="dimmed">{t("packs.empty")}</Text>;
  } else {
    body = (
      <Stack gap="lg" data-tour="packs-catalog">
        {groupByName(packs.data.items).map((group) => (
          <Stack key={group.name} gap="xs" component="section" aria-labelledby={`pack-group-${group.name}`}>
            <Title order={2} size="h4" id={`pack-group-${group.name}`}>{group.name}</Title>
            <VersionsTable name={group.name} versions={group.versions} />
          </Stack>
        ))}
      </Stack>
    );
  }

  return (
    <Stack>
      <Title order={1} size="h2">{t("packs.title")}</Title>
      <Text c="dimmed" size="sm">{t("packs.intro")}</Text>
      <Text c="dimmed" size="sm">{t("packs.adoptionNote")}</Text>
      {body}
    </Stack>
  );
}
