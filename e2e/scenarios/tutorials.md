# Guided tutorials

- **Spec** [Tutorials](../tests/tutorials.spec.ts)
- **Actors** The signed-in reader
- **Owns** Nothing. The guides read the app and preserve the seeded data.

## Scenario: the header guide follows each sidebar section and the library can launch a different section

1. Sign in on Overview and start the guide with the keyboard from the help button left of Account.
   - *Expected* The matrix diagram is visible. Next and Back move between steps, and returning to the first step focuses Next. Escape closes the guide and restores focus.
2. Visit Runs, Packs and the Changelog from the sidebar and start the guide on each page.
   - *Expected* Each page opens its own guide.
3. Open All tutorials on the Changelog and select Runs, then use the browser's Back action.
   - *Expected* The library changes the address and starts the Runs guide. Back returns to the Changelog, ends the guide and restores focus.

## Scenario: the Polish quick tour stays usable on a narrow dark screen with the sidebar closed

1. Open Overview in Polish at a mobile width with the system set to dark.
   - *Expected* The guide and its diagram fit in the viewport.
2. Start the quick tour from the library and advance through the navigation step with the sidebar collapsed.
   - *Expected* The translated steps stay available. Completing the tour returns focus to Help.
