import { Box, Button, Menu, SegmentedControl, useMantineColorScheme, VisuallyHidden } from "@mantine/core";
import { IconChevronDown, IconHistory, IconLogout, IconUserCircle } from "@tabler/icons-react";
import { useTranslation } from "react-i18next";
import { Link as RouterLink, useLocation, useNavigate } from "react-router-dom";
import { logout } from "../api/auth";
import { CHANGELOG_PATH, flagSignedOut } from "../authStore";
import { useChangelogUnseen } from "../hooks/useChangelogSeen";
import LanguageSwitcher from "./LanguageSwitcher";
import UnreadCue, { UnreadAnchor } from "./UnreadCue";

/**
 * The header's account menu, ported from Adder's (its UserMenu): every control of the signed-in person in one place, the language, the colour
 * scheme, the changelog (with the what's-new cue) and Sign out. Anubis has one account and no users API, so the menu shows no name or email.
 * The language and the theme are SegmentedControls rather than items, so the menu stays open while one is picked. The what's-new dot rides
 * the TRIGGER (its wrapper's `title` is the accessible "What's new" the e2e looks for) and the changelog item carries a text badge instead of
 * a second title, which would give two titled nodes while the menu is open.
 */
export default function AccountMenu() {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { pathname } = useLocation();
  const { colorScheme, setColorScheme } = useMantineColorScheme();
  const unseen = useChangelogUnseen();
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
    <Menu width={260} position="bottom-end">
      {/* The anchor wraps the TARGET, not the other way round: Menu.Target clones its child with aria-expanded and aria-controls, which are
          only allowed on the button. */}
      <UnreadAnchor show={unseen} title={unseen ? t("changelog.whatsNew") : undefined}>
        <Menu.Target>
          <Button
            variant="subtle"
            color="gray"
            size="compact-sm"
            leftSection={<IconUserCircle size={16} />}
            rightSection={<IconChevronDown size={14} />}
          >
            {t("appShell.userMenu.open")}
            {unseen && <VisuallyHidden>{` (${t("changelog.whatsNew")})`}</VisuallyHidden>}
          </Button>
        </Menu.Target>
      </UnreadAnchor>
      <Menu.Dropdown>
        <Menu.Label>{t("appShell.userMenu.language")}</Menu.Label>
        <Box px="xs" pb="xs">
          <LanguageSwitcher fullWidth />
        </Box>
        <Menu.Label>{t("appShell.userMenu.theme")}</Menu.Label>
        <Box px="xs" pb="xs">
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
        </Box>
        <Menu.Divider />
        <Menu.Item
          component={RouterLink}
          to={CHANGELOG_PATH}
          // Mantine fixes the item's role to "menuitem", so the open page is carried by the global aria-current.
          aria-current={changelogOpen ? "page" : undefined}
          leftSection={<IconHistory size={14} />}
          rightSection={unseen ? <UnreadCue size="xs">{t("changelog.newBadge")}</UnreadCue> : undefined}
        >
          {t("appShell.nav.changelog")}
          {/* The cue is aria-hidden; this carries it for a screen reader (the item's name becomes "Changelog (What's new)"). */}
          {unseen && <VisuallyHidden>{` (${t("changelog.whatsNew")})`}</VisuallyHidden>}
        </Menu.Item>
        <Menu.Divider />
        <Menu.Item leftSection={<IconLogout size={14} />} onClick={() => void handleSignOut()}>
          {t("appShell.signOut")}
        </Menu.Item>
      </Menu.Dropdown>
    </Menu>
  );
}
