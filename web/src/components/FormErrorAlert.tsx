import { Alert, type AlertProps } from "@mantine/core";

/**
 * The inline failure alert for a form or an action: a message the caller already mapped to words, red and light, never a
 * toast. Mantine's `Alert` is already `role="alert"`.
 */
export default function FormErrorAlert(props: Omit<AlertProps, "color" | "variant">) {
  return <Alert color="red" variant="light" {...props} />;
}
