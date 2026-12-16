import { Button, Popover, SegmentedControl, Stack, Text, useMantineColorScheme, VisuallyHidden } from "@mantine/core";
import { IconChevronDown, IconHistory, IconLogout, IconUserCircle } from "@tabler/icons-react";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { Link as RouterLink, useLocation, useNavigate } from "react-router-dom";
import { logout } from "../api/auth";
import { CHANGELOG_PATH, flagSignedOut } from "../authStore";
import { useChangelogUnseen } from "../hooks/useChangelogSeen";
import LanguageSwitcher from "./LanguageSwitcher";
import UnreadCue, { UnreadAnchor } from "./UnreadCue";

/**
 * The header's account popover, from Adder's UserMenu (its first port was a Mantine `Menu`): every control of the signed-in person in one place,
 * the language, the colour scheme, the changelog (with the what's-new cue) and Sign out. Anubis has one account and no users API, so it shows
 * no name or email. It is a popover (a labelled dialog) and not a `role="menu"`, because ARIA allows no radiogroup inside a menu and a menu's
 * arrow keys cannot move a segment: the language and the theme are SegmentedControls (Tab reaches each, the arrows move its segments), the
 * changelog is a link and Sign out a button, all in Tab order. Escape closes it and returns focus to the trigger; picking a language or a
 * theme leaves it open, going to the changelog closes it. The what's-new dot rides the TRIGGER (its wrapper's `title` is the accessible
 * "What's new" the e2e looks for) and the changelog link carries a text badge instead of a second title.
 */
export default function AccountMenu() {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { pathname } = useLocation();
  const { colorScheme, setColorScheme } = useMantineColorScheme();
  const unseen = useChangelogUnseen();
  const [opened, setOpened] = useState(false);
  const changelogOpen = pathname === CHANGELOG_PATH;

  async function handleSignOut() {
    const revocation = logout();
    flagSignedOut();
    // The explicit navigation commits the cleared session and /login together. Broadcasting the
    // clear here can rerender RequireAuth on the old protected URL and save it as a login return.
    navigate("/login", { replace: true });
    await revocation;
  }

  return (
    <Popover opened={opened} onChange={setOpened} width={260} position="bottom-end" trapFocus returnFocus>
      {/* The anchor wraps the TARGET, not the other way round: Popover.Target clones its child with aria-expanded and aria-controls, which are
          only allowed on the button. */}
      <UnreadAnchor show={unseen} title={unseen ? t("changelog.whatsNew") : undefined}>
        <Popover.Target>
          <Button
            data-tour="account"
            variant="subtle"
            color="gray"
            size="compact-sm"
            leftSection={<IconUserCircle size={16} />}
            rightSection={<IconChevronDown size={14} />}
            onClick={() => setOpened((open) => !open)}
          >
            {t("appShell.userMenu.open")}
            {unseen && <VisuallyHidden>{` (${t("changelog.whatsNew")})`}</VisuallyHidden>}
          </Button>
        </Popover.Target>
      </UnreadAnchor>
      <Popover.Dropdown>
        <Stack gap="xs">
          {/* The visible titles are aria-hidden: each group's own accessible name is its aria-label, so a screen reader hears it once. */}
          <Text size="xs" fw={500} c="dimmed" aria-hidden="true">
            {t("appShell.userMenu.language")}
          </Text>
          <LanguageSwitcher fullWidth />
          <Text size="xs" fw={500} c="dimmed" aria-hidden="true">
            {t("appShell.userMenu.theme")}
          </Text>
          <SegmentedControl
            size="xs"
            fullWidth
            aria-label={t("appShell.userMenu.theme")}
            value={colorScheme}
            // The three values below are the only ones the control can hand back: "auto" follows the browser's own preference (the provider
            // mounts `defaultColorScheme="auto"`), and Mantine keeps the choice in localStorage.
            onChange={(value) => setColorScheme(value as "light" | "dark" | "auto")}
            data={[
              { value: "light", label: t("appShell.userMenu.themeLight") },
              { value: "dark", label: t("appShell.userMenu.themeDark") },
              { value: "auto", label: t("appShell.userMenu.themeAuto") },
            ]}
          />
          <Button
            component={RouterLink}
            to={CHANGELOG_PATH}
            variant="subtle"
            color="gray"
            size="compact-sm"
            fullWidth
            justify="space-between"
            onClick={() => setOpened(false)}
            aria-current={changelogOpen ? "page" : undefined}
            leftSection={<IconHistory size={14} />}
            rightSection={unseen ? <UnreadCue size="xs">{t("changelog.newBadge")}</UnreadCue> : undefined}
          >
            {t("appShell.nav.changelog")}
            {/* The cue is aria-hidden; this carries it for a screen reader (the link's name becomes "Changelog (What's new)"). */}
            {unseen && <VisuallyHidden>{` (${t("changelog.whatsNew")})`}</VisuallyHidden>}
          </Button>
          <Button
            variant="subtle"
            color="gray"
            size="compact-sm"
            fullWidth
            justify="flex-start"
            leftSection={<IconLogout size={14} />}
            onClick={() => void handleSignOut()}
          >
            {t("appShell.signOut")}
          </Button>
        </Stack>
      </Popover.Dropdown>
    </Popover>
  );
}
