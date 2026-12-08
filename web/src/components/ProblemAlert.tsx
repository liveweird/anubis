import { Alert, Button, Stack } from "@mantine/core";
import { IconAlertTriangle } from "@tabler/icons-react";
import { useTranslation } from "react-i18next";
import { hasStatus } from "../api/http";

/**
 * A read that failed, in words: the store cannot answer (503) is told apart from any other failure, and both can be tried again.
 * A 404 is the caller's to word (it knows what was not found).
 */
export default function ProblemAlert({ error, onRetry }: { error: unknown; onRetry: () => void }) {
  const { t } = useTranslation();
  const unavailable = hasStatus(error, 503);
  return (
    <Alert
      color="red"
      variant="light"
      icon={<IconAlertTriangle />}
      title={t(unavailable ? "runs.problem.unavailableTitle" : "runs.problem.failedTitle")}
    >
      <Stack gap="sm" align="flex-start">
        {t(unavailable ? "runs.problem.unavailable" : "runs.problem.failed")}
        <Button size="compact-sm" variant="light" color="red" onClick={onRetry}>
          {t("runs.problem.retry")}
        </Button>
      </Stack>
    </Alert>
  );
}
