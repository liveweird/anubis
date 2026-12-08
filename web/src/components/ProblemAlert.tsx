import { Alert, Button, Stack } from "@mantine/core";
import { IconAlertTriangle } from "@tabler/icons-react";
import { useTranslation } from "react-i18next";
import { hasStatus, problemDetail } from "../api/http";

/** The server's fixed detail of a 503 for a store whose schema is older than the app reads (`SCHEMA_OLDER_DETAIL` in the server). */
const SCHEMA_OLDER_DETAIL = "The store's schema is older than this app needs";

/**
 * A read that failed, in words: the store cannot answer (503) is told apart from any other failure, and both can be tried again;
 * a store whose schema is older than this app reads (also a 503, told by its fixed detail) is told to be updated, which trying
 * again does not do. A 404 is the caller's to word (it knows what was not found).
 */
export default function ProblemAlert({ error, onRetry }: { error: unknown; onRetry: () => void }) {
  const { t } = useTranslation();
  const older = hasStatus(error, 503) && problemDetail(error) === SCHEMA_OLDER_DETAIL;
  const unavailable = hasStatus(error, 503);
  const kind = older ? "older" : unavailable ? "unavailable" : "failed";
  return (
    <Alert
      color="red"
      variant="light"
      icon={<IconAlertTriangle />}
      title={t(`runs.problem.${kind}Title`)}
    >
      <Stack gap="sm" align="flex-start">
        {t(`runs.problem.${kind}`)}
        <Button size="compact-sm" variant="light" color="red" onClick={onRetry}>
          {t("runs.problem.retry")}
        </Button>
      </Stack>
    </Alert>
  );
}
