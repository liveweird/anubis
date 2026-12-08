import { Badge } from "@mantine/core";
import { useTranslation } from "react-i18next";
import type { PackStatus } from "../api/packs";

const COLORS: Record<PackStatus, string> = {
  INCUBATING: "yellow",
  AVAILABLE: "green",
  DEPRECATED: "gray",
};

/** A pack version's place in its life cycle as a word (never colour alone). */
export default function PackStatusBadge({ status }: { status: PackStatus }) {
  const { t } = useTranslation();
  return (
    <Badge variant="light" color={COLORS[status]}>
      {t(`packs.statusName.${status}`)}
    </Badge>
  );
}
