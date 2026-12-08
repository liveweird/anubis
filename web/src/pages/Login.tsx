import { useEffect, useState, type FormEvent } from "react";
import { useTranslation } from "react-i18next";
import { useLocation, useNavigate } from "react-router-dom";
import { Alert, Button, PasswordInput, Stack, TextInput } from "@mantine/core";
import type { TFunction } from "i18next";
import { login } from "../api/auth";
import { ApiError, isTimeoutError } from "../api/http";
import { consumeSignedOut, notifyAuthChange, pendingSignedOut, signInDestination, type SignInLocationState } from "../authStore";
import AuthCard from "../components/AuthCard";
import FormErrorAlert from "../components/FormErrorAlert";

// The login form's fixed vocabulary: what the server answered is never rendered (a problem body's text is not ours to show).
function loginErrorMessage(err: unknown, t: TFunction): string {
  if (err instanceof ApiError) {
    if (err.status === 401) return t("auth.invalidCredentials");
    if (err.status === 429) return t("auth.accountLocked");
    return t("auth.loginFailedStatus", { status: err.status });
  }
  if (isTimeoutError(err)) return t("common.error.timeout");
  return t("auth.loginFailedGeneric");
}

export default function Login() {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const location = useLocation();
  const [email, setEmail] = useState("");
  const [password, setPassword] = useState("");
  const [touched, setTouched] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [submitting, setSubmitting] = useState(false);
  // Read during render without mutating the handoff. React may discard this render (for example
  // when a lazy sibling suspends); consume only after this Login instance actually commits.
  const [signedOut, setSignedOut] = useState(pendingSignedOut);
  useEffect(() => {
    if (signedOut) consumeSignedOut();
  }, [signedOut]);

  const emailError = touched && email.trim() === "" ? t("auth.emailRequired") : undefined;
  const passwordError = touched && password === "" ? t("auth.passwordRequired") : undefined;

  async function onSubmit(event: FormEvent) {
    event.preventDefault();
    setTouched(true);
    if (email.trim() === "" || password === "") return;
    setError(null);
    setSignedOut(false);
    setSubmitting(true);
    try {
      await login({ email: email.trim(), password });
      notifyAuthChange();
      navigate(signInDestination(location.state as SignInLocationState), { replace: true });
    } catch (err) {
      setError(loginErrorMessage(err, t));
    } finally {
      setSubmitting(false);
    }
  }

  return (
    <AuthCard title={t("auth.signIn")}>
      <form onSubmit={(event) => void onSubmit(event)} noValidate>
        <Stack>
          <TextInput
            label={t("auth.email")}
            autoFocus
            autoComplete="username"
            value={email}
            error={emailError}
            onChange={(event) => setEmail(event.currentTarget.value)}
          />
          <PasswordInput
            label={t("auth.password")}
            autoComplete="current-password"
            value={password}
            error={passwordError}
            onChange={(event) => setPassword(event.currentTarget.value)}
          />
          {signedOut && !error && (
            // No explicit color: the theme's primary palette, not Mantine's stock blue.
            <Alert variant="light">{t("auth.signedOut")}</Alert>
          )}
          {error && <FormErrorAlert>{error}</FormErrorAlert>}
          <Button type="submit" loading={submitting} fullWidth>
            {t("auth.signIn")}
          </Button>
        </Stack>
      </form>
    </AuthCard>
  );
}
