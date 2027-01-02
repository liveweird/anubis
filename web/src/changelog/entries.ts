// The changelog is a build-time artifact: entries are authored here (newest first) and bundled into the SPA, so it can only change with a
// deploy, never at runtime. The newest entry's version must equal APP_VERSION in ./version.ts (the shell's eager import: this file stays
// out of the main bundle) and the root build.gradle.kts version: a release adds the entry AND bumps that literal; entries.test.ts pins
// the three together, so forgetting any of them fails the suite. Bodies are Markdown, one per language (content, not chrome, hence not in
// locales/): keep the phrases tests assert on in plain text runs, and follow the Polish style of the siblings (active voice, natural
// Polish, code in backticks). A body is a title and two to five bullets, written for the app's reader and shorter than the GitHub notes.
interface ChangelogEntry {
  version: string;
  /** Release date, YYYY-MM-DD. Keep the array strictly descending by date (same-day releases keep authoring order, newest first). */
  date: string;
  /** Markdown body, English. */
  en: string;
  /** Markdown body, Polish. */
  pl: string;
}

/** A body's text: its title, then its bullets. */
type Section = readonly [title: string, ...bullets: string[]];

function body(version: string, [title, ...bullets]: Section): string {
  return [`**Anubis ${version} — ${title}**`, "", ...bullets.map((bullet) => `- ${bullet}`)].join("\n");
}

function release(version: string, date: string, en: Section, pl: Section): ChangelogEntry {
  return { version, date, en: body(version, en), pl: body(version, pl) };
}

export const CHANGELOG: readonly ChangelogEntry[] = [
  release(
    "0.52.0",
    "2027-01-02",
    [
      "tests.v2 is available",
      "The user confirmed tests.v2's thresholds: flake_pct <= 5, a flake rate read over at least 7 days, and no threshold on flaky_elsewhere, timeouts_unread or runs_unlooked. The coverage thresholds are tests.v1's.",
      "An ADR may now adopt tests.v2 in tests.v1's place, and the hourly run reports it to Toadie once the report key is bound to it. A change to its checks or thresholds now ships as tests.v3.",
      "On 2 January, six of the eight repos keep the flake threshold; Adder breaks it, and Lettuce has too few runs to measure.",
    ],
    [
      "tests.v2 jest dostępny",
      "Użytkownik potwierdził progi tests.v2: flake_pct <= 5, odsetek niestabilnych przebiegów liczony z co najmniej 7 dni i brak progu dla flaky_elsewhere, timeouts_unread i runs_unlooked. Progi pokrycia są takie jak w tests.v1.",
      "ADR może teraz przyjąć tests.v2 w miejsce tests.v1, a godzinny przebieg zgłasza go do Toadie, gdy klucz raportujący zostanie z nim powiązany. Zmiana jego kontroli lub progów trafi teraz do tests.v3.",
      "2 stycznia sześć z ośmiu repozytoriów mieści się w progu niestabilności; Adder go przekracza, a Lettuce ma za mało przebiegów, by go zmierzyć.",
    ],
  ),
  release(
    "0.51.1",
    "2027-01-02",
    [
      "A fix and dependency updates",
      "A sign-in, refresh or sign-out request with a body over 16 KiB now always gets 413. Before, a few in a hundred got another status; no session was at risk.",
      "Ktor 3.6.3, logback 1.6.10 and the Reactor 2026.0.1 line (the history store's driver and pool), Node 26.15.1 and the web app's libraries are up to date. No check, bar or page changes.",
    ],
    [
      "Poprawka i aktualizacje zależności",
      "Żądanie logowania, odświeżenia lub wylogowania z treścią ponad 16 KiB zawsze dostaje teraz 413. Wcześniej kilka na sto dostawało inny status; żadna sesja nie była zagrożona.",
      "Ktor 3.6.3, logback 1.6.10 i linia Reactor 2026.0.1 (sterownik i pula magazynu historii), Node 26.15.1 oraz biblioteki aplikacji webowej są aktualne. Nie zmienia się żadna kontrola, próg ani strona.",
    ],
  ),
  release(
    "0.51.0",
    "2026-12-21",
    [
      "tests.v2 (incubating): only failed tests count as flaky",
      "flake-rate-v2 counts a run that failed and then passed only when a step that runs tests failed, told by the step's name. A run that broke only at an image build, a download or a scan is measured apart (flaky_elsewhere, without a bar), and a finding names its step.",
      "The jobs of a failed run that passed on a later run are now looked into as well, so its finding names the step that failed. Runs beyond the newest 40 are counted in runs_unlooked (before: reruns_unlooked).",
      "tests.v1 and its flake-rate check are unchanged; tests.v2 is incubating: no ADR adopts it and the hourly run does not report it to Toadie.",
    ],
    [
      "tests.v2 (w inkubacji): jako niestabilne liczą się tylko nieudane testy",
      "flake-rate-v2 liczy przebieg, który się nie powiódł, a potem przeszedł, tylko wtedy, gdy zawiódł krok uruchamiający testy, rozpoznany po nazwie. Przebieg, który zawiódł tylko przy budowaniu obrazu, pobieraniu lub skanowaniu, jest mierzony osobno (flaky_elsewhere, bez progu), a jego krok podaje ustalenie w raporcie.",
      "Sprawdzane są też zadania nieudanego przebiegu, po którym przeszedł późniejszy, więc ustalenie podaje krok, który zawiódł. Przebiegi spoza 40 najnowszych liczy runs_unlooked (wcześniej: reruns_unlooked).",
      "tests.v1 i jego sprawdzenie flake-rate się nie zmieniają; tests.v2 jest w inkubacji: żaden ADR go nie przyjmuje, a cogodzinny przebieg nie zgłasza go do Toadie.",
    ],
  ),
  release(
    "0.50.0",
    "2026-12-21",
    [
      "docs.v3 is available",
      "An ADR may now adopt docs.v3. Its bars are docs.v2's, confirmed after a week of daily sweeps in which both versions gave every repo the same verdict and score.",
      "docs.v3 reports fewer false broken references than docs.v2, and also reads the bare names of scripts and configuration files (sh, sql, json, yaml, yml, toml).",
      "The hourly run now asks Toadie for docs.v3 too, and skips it until the report key is bound to it. docs.v1 and docs.v2 stay available and unchanged.",
    ],
    [
      "docs.v3 jest dostępny",
      "ADR może teraz przyjąć docs.v3. Ma progi docs.v2, potwierdzone po tygodniu codziennych przeglądów, w których obie wersje dały każdemu repozytorium ten sam werdykt i wynik.",
      "docs.v3 zgłasza mniej fałszywych zerwanych odwołań niż docs.v2, a do tego odczytuje gołe nazwy skryptów i plików konfiguracyjnych (sh, sql, json, yaml, yml, toml).",
      "Cogodzinny przebieg pyta teraz Toadie także o docs.v3 i pomija go, dopóki klucz raportowania nie jest z nim powiązany. docs.v1 i docs.v2 pozostają dostępne i bez zmian.",
    ],
  ),
  release(
    "0.49.1",
    "2026-12-21",
    [
      "Security and dependency updates",
      "The app and runner images take Ubuntu's fixed login and passwd packages (CVE-2026-150246, rated high).",
      "Flyway 13.15 and Exposed 1.6.2 (the history store) and the web app's libraries are up to date. No check, bar or page changes.",
    ],
    [
      "Aktualizacje bezpieczeństwa i zależności",
      "Obrazy aplikacji i runnera zawierają poprawione pakiety login i passwd z Ubuntu (CVE-2026-150246, poziom wysoki).",
      "Flyway 13.15 i Exposed 1.6.2 (magazyn historii) oraz biblioteki aplikacji webowej są aktualne. Nie zmienia się żadna kontrola, próg ani strona.",
    ],
  ),
  release(
    "0.49.0",
    "2026-12-17",
    [
      "Guided tutorials for the report app",
      "The help icon next to Account opens a guide for the current page. All tutorials offers a quick tour and guides for Overview, Runs, Packs, and the Changelog.",
      "Trend, run report, and pack detail pages have their own guides. Illustrated steps explain the assessment matrix, score history, verdicts, and pack rules in English and Polish.",
    ],
    [
      "Samouczki w aplikacji raportowej",
      "Ikona pomocy obok menu Konto otwiera samouczek bieżącej strony. Wszystkie samouczki zawierają szybki przewodnik oraz instrukcje do Zestawienia, Uruchomień, Pakietów i Historii zmian.",
      "Trend, raport przebiegu i szczegóły pakietu mają własne samouczki. Ilustrowane kroki wyjaśniają macierz ocen, historię wyników, werdykty i reguły pakietów po polsku i angielsku.",
    ],
  ),
  release(
    "0.48.0",
    "2026-12-14",
    [
      "docs.v3 (incubating): fewer false broken references",
      "doc-paths and doc-names replace doc-references and doc-targets in docs.v3. A path inside a whole directory the repo's own .gitignore files ignore, and that the commit holds nothing of, is a build output, not a broken reference; a link is never excused.",
      "A name with the token N (format-N.json) holds only when a real file of that directory has digits there.",
      "Bare names of scripts and configuration files (sh, sql, json, yaml, yml, toml) are read too.",
      "docs.v1 and docs.v2 are unchanged. docs.v3 keeps docs.v2's bars and is incubating: no ADR adopts it and the hourly run does not report it to Toadie.",
    ],
    [
      "docs.v3 (w inkubacji): mniej fałszywych zerwanych odwołań",
      "doc-paths i doc-names zastępują w docs.v3 doc-references i doc-targets. Ścieżka wewnątrz całego katalogu, który ignorują pliki .gitignore repozytorium i z którego commit nie zawiera niczego, jest wynikiem budowania, a nie zerwanym odwołaniem; link nigdy nie jest usprawiedliwiony.",
      "Nazwa z symbolem N (format-N.json) jest poprawna tylko wtedy, gdy prawdziwy plik w tym katalogu ma w tym miejscu cyfry.",
      "Odczytywane są też gołe nazwy skryptów i plików konfiguracyjnych (sh, sql, json, yaml, yml, toml).",
      "docs.v1 i docs.v2 się nie zmieniają. docs.v3 zachowuje progi docs.v2 i jest w inkubacji: żaden ADR go nie przyjmuje, a cogodzinny przebieg nie zgłasza go do Toadie.",
    ],
  ),
  release(
    "0.47.0",
    "2026-12-14",
    [
      "tests.v2 (incubating): flake-rate-v2",
      "A job that GitHub cancelled after it ran for its whole time-out (timeout-minutes, read at the run's commit) is a time-out: a run that then passes on a re-run counts as flaky. A limit that cannot be read is never guessed, and is counted in timeouts_unread.",
      "A repo with more than 40 re-runs in 30 days is no longer an error: the newest 40 are looked into and the rate is read over the runs from the oldest of them on (window_days, reruns_unlooked). Under 7 days, a provisional floor, the rate is not measured.",
      "tests.v1 and its flake-rate check are unchanged; tests.v2 is incubating: no ADR adopts it and the hourly run does not report it to Toadie.",
    ],
    [
      "tests.v2 (w inkubacji): flake-rate-v2",
      "Zadanie, które GitHub anulował po przepracowaniu całego limitu czasu (timeout-minutes, odczytany z commita przebiegu), jest przekroczeniem czasu: przebieg, który potem przechodzi po ponownym uruchomieniu, liczy się jako niestabilny. Limitu, którego nie da się odczytać, nikt nie zgaduje; liczy się go w timeouts_unread.",
      "Repozytorium z ponad 40 ponownymi uruchomieniami w 30 dni nie jest już błędem: sprawdzanych jest 40 najnowszych, a odsetek liczony jest od najstarszego z nich (window_days, reruns_unlooked). Poniżej 7 dni (tymczasowy próg) odsetek nie jest mierzony.",
      "tests.v1 i jego sprawdzenie flake-rate się nie zmieniają; tests.v2 jest w inkubacji: żaden ADR go nie przyjmuje, a cogodzinny przebieg nie zgłasza go do Toadie.",
    ],
  ),
  release(
    "0.46.0",
    "2026-12-14",
    [
      "Fewer git processes per check",
      "doc-references and the repo-fact detector read a repo's files in one git process instead of one per file, within the same bounds and reporting the same errors in the same order.",
      "The canned GitHub and registry answers that the goldens are measured against are now data files under fixtures/answers.",
      "No verdict changes: every golden is byte-identical.",
    ],
    [
      "Mniej procesów git na sprawdzenie",
      "doc-references i wykrywanie cech repozytorium czytają pliki w jednym procesie git zamiast jednego na plik, w tych samych granicach i zgłaszając te same błędy w tej samej kolejności.",
      "Przygotowane odpowiedzi GitHuba i rejestrów, względem których mierzone są wzorce, są teraz plikami danych w fixtures/answers.",
      "Żaden werdykt się nie zmienia: każdy wzorzec jest identyczny co do bajtu.",
    ],
  ),
  release(
    "0.45.0",
    "2026-12-14",
    [
      "An accessible account menu, a checked sweep setting",
      "The account menu is now a popover: the language and theme controls are proper radio groups that the arrow keys move, Tab walks through them, and Escape closes it and returns focus to the button.",
      "scripts/schedule.sh checks ANUBIS_SCHEDULE_SWEEP_HOURS itself (off, or a whole number of hours) before anything starts.",
      "In CI only the build job saves the Gradle cache, so the nightly e2e no longer restores a partial one.",
      "No verdict changes.",
    ],
    [
      "Dostępne menu konta i sprawdzane ustawienie przeglądu",
      "Menu konta jest teraz wyskakującym panelem: przełączniki języka i motywu są prawdziwymi grupami opcji, po których poruszają strzałki, Tab przechodzi przez nie po kolei, a Escape zamyka panel i przywraca fokus na przycisk.",
      "scripts/schedule.sh sam sprawdza ANUBIS_SCHEDULE_SWEEP_HOURS (off albo pełna liczba godzin), zanim cokolwiek uruchomi.",
      "W CI tylko zadanie build zapisuje pamięć podręczną Gradle, więc nocne e2e nie odtwarza już jej niepełnej wersji.",
      "Żaden werdykt się nie zmienia.",
    ],
  ),
  release(
    "0.44.0",
    "2026-12-13",
    [
      "Steadier test times in buildtime.v2",
      "test-times now reports each number as the median of the newest (at most three) CI runs that hold JUnit XML, so one slow runner no longer decides the result.",
      "The first test of each test JVM, which carries the JVM's start (a database container, migrations), is left out of the bars and shown as jvm_first_test_s, with no bar. Anubis finds it from each test class's start time and duration.",
      "buildtime.v2 stays incubating: no ADR adopts it and the hourly run does not report it to Toadie.",
    ],
    [
      "Stabilniejsze czasy testów w buildtime.v2",
      "test-times podaje teraz każdą liczbę jako medianę z najnowszych (co najwyżej trzech) przebiegów CI, które zawierają JUnit XML, więc jeden wolny runner nie przesądza już o wyniku.",
      "Pierwszy test każdej maszyny JVM z testami, który ponosi koszt jej startu (kontener bazy danych, migracje), nie jest liczony do progów i jest pokazywany jako jvm_first_test_s, bez progu. Anubis rozpoznaje go po czasie startu i czasie trwania każdej klasy testów.",
      "buildtime.v2 pozostaje w fazie inkubacji: żaden ADR go nie przyjmuje, a cogodzinny przebieg nie zgłasza go do Toadie.",
    ],
  ),
  release(
    "0.43.0",
    "2026-12-13",
    [
      "How to comply, and a check of your own repo",
      "Every check has a \"How to comply\" text on its pack's page: what Anubis reads, how to keep each measurement within its bar, and when it cannot measure. A run report links each check to it.",
      "`anubis try` prints the same text after a check that breaks or cannot measure.",
      "`scripts/check.sh <pack|check> <path|https URL>` checks a repo against a pack in a one-off container of Anubis's image, with the checkout mounted read-only: a path checks the committed files, an https URL the pushed default branch with its CI. Nothing is stored or reported to Toadie.",
      "No verdict changes: the packs, their checks and their bars are as they were.",
    ],
    [
      "Jak spełnić wymagania i sprawdzenie własnego repozytorium",
      "Każde sprawdzenie ma na stronie swojego pakietu tekst „Jak spełnić wymagania”: co Anubis odczytuje, jak utrzymać każdy pomiar w granicach progu i kiedy nie da się go zmierzyć. Raport przebiegu linkuje do niego przy każdym sprawdzeniu.",
      "`anubis try` wypisuje ten sam tekst po sprawdzeniu, które przekracza próg albo nie może zmierzyć.",
      "`scripts/check.sh <pakiet|sprawdzenie> <ścieżka|adres https>` sprawdza repozytorium względem pakietu w jednorazowym kontenerze z obrazem Anubisa, z kopią roboczą zamontowaną tylko do odczytu: ścieżka sprawdza zatwierdzone pliki, adres https wypchniętą gałąź domyślną razem z jej CI. Nic nie jest zapisywane ani zgłaszane do Toadie.",
      "Żaden werdykt się nie zmienia: pakiety, ich sprawdzenia i progi są takie jak wcześniej.",
    ],
  ),
  release(
    "0.42.0",
    "2026-12-13",
    [
      "tests.v1 is available",
      "The user confirmed tests.v1's bars: the coverage bars of 0.38.0, a flake rate of at most 5% of the default branch's CI runs of the last 30 days, and no bar on the shape of the test pyramid. An ADR may now adopt the pack.",
      "On 2026-12-13 the flake bar passes Toadie (0%) and Flow (2.9%); Covenant, Astrolabe, Hammurabi, Astrid and Adder are above it, and Lettuce had too few runs to measure.",
      "pyramid-shape still measures and decides nothing. From now on a change to the checks, the layer rule or the bars ships as tests.v2.",
    ],
    [
      "tests.v1 jest dostępny",
      "Użytkownik potwierdził progi tests.v1: progi pokrycia z 0.38.0, odsetek niestabilnych przebiegów CI na gałęzi domyślnej z ostatnich 30 dni najwyżej 5% i brak progu dla kształtu piramidy testów. ADR może teraz przyjąć ten pakiet.",
      "13.12.2026 próg niestabilności spełniają Toadie (0%) i Flow (2,9%); Covenant, Astrolabe, Hammurabi, Astrid i Adder są powyżej, a Lettuce miał za mało przebiegów, by go zmierzyć.",
      "pyramid-shape nadal tylko mierzy i o niczym nie decyduje. Od teraz zmiana sprawdzeń, reguły warstw lub progów trafia do tests.v2.",
    ],
  ),
  release(
    "0.41.0",
    "2026-12-13",
    [
      "tests.v1 measures the shape of the test pyramid",
      "tests.v1 (incubating) gains a third check, pyramid-shape: how many tests a repo declares in each layer (unit, integration, end-to-end), each layer's share, and whether a layer holds more tests than the one beneath it. Anubis reads it from the test files of the repo's snapshot: nothing is built or run, nothing is asked of GitHub, and every repo is measured.",
      "The provisional layer rule: a Playwright spec (a `.spec.` file beside a Playwright config) is an end-to-end test; a Kotlin test file that names a test harness (Ktor's test host or a server engine, Testcontainers, a database library, a stub HTTP server, a server socket) holds integration tests; every other test, the vitest and node tests included, is a unit test.",
      "On 2026-12-13 the nine repos hold 57% to 87% unit tests, 11% to 40% integration tests and 1.5% to 12% end-to-end tests. Eight are pyramids; Astrid has more end-to-end tests (155) than integration tests (137).",
      "The rule agrees with the clock: in the JUnit reports of Toadie and Hammurabi the tests it calls integration take 96% and 97% of the JVM test time, 497 and 284 ms a test against 28 and 23 ms for the unit tests.",
      "No bar yet: the check measures and decides nothing, so no verdict moves. The layer rule and a bar are the user's to confirm, and the time per layer is not measured yet.",
    ],
    [
      "tests.v1 mierzy kształt piramidy testów",
      "Pakiet tests.v1 (w inkubacji) zyskuje trzecie sprawdzenie, pyramid-shape: ile testów repozytorium deklaruje w każdej warstwie (jednostkowe, integracyjne, end-to-end), jaki jest udział każdej warstwy i czy któraś warstwa ma więcej testów niż ta pod nią. Anubis odczytuje to z plików testów w migawce repozytorium: niczego nie buduje ani nie uruchamia, o nic nie pyta GitHuba i mierzy każde repozytorium.",
      "Tymczasowa reguła warstw: specyfikacja Playwrighta (plik `.spec.` obok konfiguracji Playwrighta) to test end-to-end; plik testów w Kotlinie, który odwołuje się do zaplecza testowego (testowy host Ktora lub silnik serwera, Testcontainers, biblioteka bazy danych, zaślepka serwera HTTP, gniazdo serwera), zawiera testy integracyjne; każdy inny test, także testy vitest i node, jest jednostkowy.",
      "13.12.2026 dziewięć repozytoriów ma od 57% do 87% testów jednostkowych, od 11% do 40% integracyjnych i od 1,5% do 12% end-to-end. Osiem ma kształt piramidy; Astrid ma więcej testów end-to-end (155) niż integracyjnych (137).",
      "Reguła zgadza się z zegarem: w raportach JUnit Toadie i Hammurabi testy uznane za integracyjne zajmują 96% i 97% czasu testów JVM, czyli 497 i 284 ms na test wobec 28 i 23 ms dla testów jednostkowych.",
      "Progu jeszcze nie ma: sprawdzenie mierzy i o niczym nie decyduje, więc żaden werdykt się nie zmienia. Regułę warstw i próg potwierdzi użytkownik, a czas na warstwę nie jest jeszcze mierzony.",
    ],
  ),
  release(
    "0.40.0",
    "2026-12-13",
    [
      "tests.v1 measures how flaky a repo's CI is",
      "tests.v1 (incubating) gains a second check, flake-rate: how often the default branch's CI fails for a commit it also passes. It reads GitHub's runs of ci.yml, e2e.yml and quality.yml of the last 30 days: pushes, schedules and manual runs, never a pull request.",
      "A run is flaky when it passed only on a re-run after a job of an earlier attempt had failed, or when it failed and a later run of the same workflow passed on the same commit (a nightly that goes green again untouched). A re-run of a cancelled run is not flaky, and cancelled or skipped runs are left out.",
      "The provisional bar: at most 5% of the runs flaky. On 2026-12-13 Toadie (0%) and Flow (3.0%) keep it; Covenant (5.4%), Astrolabe (6.9%), Hammurabi (8.6%), Astrid (11.9%) and Adder (12.1%) do not; Lettuce had 11 runs, and under 20 the rate is not measured: an error, never a pass.",
      "GitHub does not say why a job failed, so a registry or network outage counts like a flaky test: of the family's 34 jobs that failed before a re-run passed, 28 failed building an image, downloading dependencies or scanning, and 6 at a step that runs tests. Each finding names the run, the job and the step that failed.",
      "The flake rate needs nothing published, so tests.v1 now gives every repo a verdict: for a repo without the `anubis-reports` artifact the coverage bars stay not applicable and the flake bar alone decides.",
    ],
    [
      "tests.v1 mierzy niestabilność CI repozytorium",
      "Pakiet tests.v1 (w inkubacji) zyskuje drugie sprawdzenie, flake-rate: jak często CI domyślnej gałęzi kończy się niepowodzeniem dla commita, dla którego potrafi też przejść. Odczytuje z GitHuba przebiegi ci.yml, e2e.yml i quality.yml z ostatnich 30 dni: pushe, przebiegi z harmonogramu i uruchamiane ręcznie, nigdy pull requesty.",
      "Przebieg jest niestabilny, gdy przeszedł dopiero po ponownym uruchomieniu, a w poprzedniej próbie jakieś zadanie zakończyło się niepowodzeniem, albo gdy się nie powiódł, a późniejszy przebieg tego samego workflow przeszedł na tym samym commicie (nocny przebieg, który sam wraca do zieleni). Ponowne uruchomienie anulowanego przebiegu nie jest niestabilnością, a przebiegi anulowane i pominięte nie są brane pod uwagę.",
      "Próg tymczasowy: najwyżej 5% niestabilnych przebiegów. 13.12.2026 spełniają go Toadie (0%) i Flow (3,0%); nie spełniają Covenant (5,4%), Astrolabe (6,9%), Hammurabi (8,6%), Astrid (11,9%) ani Adder (12,1%); Lettuce miał 11 przebiegów, a poniżej 20 wskaźnik nie jest mierzony: to błąd, nigdy zaliczenie.",
      "GitHub nie podaje, dlaczego zadanie się nie powiodło, więc awaria rejestru lub sieci liczy się tak samo jak niestabilny test: z 34 zadań w całej rodzinie, które nie powiodły się przed udanym ponownym uruchomieniem, 28 padło przy budowaniu obrazu, pobieraniu zależności lub skanowaniu, a 6 w kroku uruchamiającym testy. Każde znalezisko podaje przebieg, zadanie i krok, który się nie powiódł.",
      "Wskaźnik niestabilności nie wymaga niczego publikować, więc tests.v1 ocenia teraz każde repozytorium: dla repozytorium bez artefaktu `anubis-reports` progi pokrycia pozostają „nie dotyczy”, a decyduje sam próg niestabilności.",
    ],
  ),
  release(
    "0.39.0",
    "2026-12-13",
    [
      "buildtime.v2 measures how long tests take",
      "A new pack version, buildtime.v2 (incubating), keeps buildtime.v1's bars for CI jobs and adds the times of a repo's tests, read from the JUnit XML in the `anubis-reports` artifact its CI publishes: the slowest test, the slowest test class, how many tests take over 10 seconds, the number of tests and their total time. JVM tests only, for now.",
      "The provisional bars: no test over 10 seconds, and the artifact at most 14 days old. Hammurabi keeps them (its slowest test takes 6.3 s); Toadie does not yet (12 tests over 10 s, the slowest 23.6 s).",
      "JUnit XML records no time-out, so Anubis measures how long a test took, not how near it came to a time-out; a job's time-out stays with the CI job bars.",
      "The report names the ten slowest tests and the five slowest classes. The test times and the coverage of tests.v1 come from one download of the artifact per repo.",
      "The XML is read strictly: UTF-8 and XML 1.0 only, no DTD, within fixed bounds; a file that cannot be read is an error for its own check only and is not kept.",
    ],
    [
      "buildtime.v2 mierzy czas trwania testów",
      "Nowa wersja pakietu, buildtime.v2 (w inkubacji), zachowuje progi buildtime.v1 dla zadań CI i dodaje czasy testów repozytorium, odczytane z plików JUnit XML w artefakcie `anubis-reports`, który publikuje jego CI: najwolniejszy test, najwolniejszą klasę testów, liczbę testów trwających ponad 10 sekund, liczbę testów i ich łączny czas. Na razie tylko testy JVM.",
      "Progi tymczasowe: żaden test nie trwa dłużej niż 10 sekund, a artefakt ma najwyżej 14 dni. Hammurabi je spełnia (najwolniejszy test trwa 6,3 s); Toadie jeszcze nie (12 testów ponad 10 s, najwolniejszy 23,6 s).",
      "JUnit XML nie zapisuje limitu czasu, więc Anubis mierzy, ile trwał test, a nie jak blisko był limitu; limit czasu zadania pozostaje przy progach zadań CI.",
      "Raport wymienia dziesięć najwolniejszych testów i pięć najwolniejszych klas. Czasy testów i pokrycie z tests.v1 pochodzą z jednego pobrania artefaktu na repozytorium.",
      "XML jest czytany ściśle: tylko UTF-8 i XML 1.0, bez DTD, w stałych granicach; plik, którego nie da się odczytać, jest błędem tylko dla własnego sprawdzenia i nie jest zachowywany.",
    ],
  ),
  release(
    "0.38.0",
    "2026-12-12",
    [
      "tests.v1 measures test coverage",
      "A new pack, tests.v1 (incubating), reads the coverage a repo's own CI measured: line and branch coverage of the JVM code (Kover) and of the web code (vitest), from the `anubis-reports` artifact its CI publishes. Toadie and Hammurabi publish it today.",
      "The provisional bars: at least 90% of lines and 75% of branches, for both the JVM and the web code, and the artifact at most 14 days old. Both pass.",
      "Only the default branch's own successful pushes count, never a pull request; each half comes from the newest run that measured it, so a docs-only merge does not hide the code's coverage. A half measured nowhere is an error, never a zero.",
      "The artifact is downloaded through GitHub's own signed link to its storage; Anubis's GitHub token is never sent there, and the file is read in memory within fixed bounds.",
    ],
    [
      "tests.v1 mierzy pokrycie testami",
      "Nowy pakiet, tests.v1 (w inkubacji), odczytuje pokrycie zmierzone przez CI samego repozytorium: pokrycie linii i gałęzi kodu JVM (Kover) i kodu webowego (vitest), z artefaktu `anubis-reports`, który publikuje jego CI. Toadie i Hammurabi już go publikują.",
      "Progi tymczasowe: co najmniej 90% linii i 75% gałęzi, zarówno dla kodu JVM, jak i webowego, oraz artefakt nie starszy niż 14 dni. Oba repozytoria przechodzą.",
      "Liczą się tylko udane pushe do domyślnej gałęzi samego repozytorium, nigdy pull request; każda połowa pochodzi z najnowszego przebiegu, który ją zmierzył, więc merge samej dokumentacji nie ukrywa pokrycia kodu. Połowa niezmierzona nigdzie jest błędem, nigdy zerem.",
      "Artefakt jest pobierany przez podpisany link GitHuba do jego magazynu; token GitHuba Anubisa nigdy tam nie trafia, a plik jest czytany w pamięci w stałych granicach.",
    ],
  ),
  release(
    "0.37.0",
    "2026-12-12",
    [
      "deps.v2 measures the images of compose services",
      "The `image:` of every service in a repo's own compose files (`compose.yaml`, `docker-compose.yml` and their variants) is measured against Docker Hub, like the Dockerfiles' base images: how long ago a newer tag of the same flavour was pushed, and whether the image is pinned by a digest. A service compose builds itself is not measured.",
      "Compose's `${VARIABLE:-default}` placeholders are resolved from their defaults; a variable without one counts as unresolved.",
      "The provisional bars: at most a year behind, and no image without a digest. All nine of the family's repos pass; deps.v2 stays incubating.",
      "Every YAML file Anubis reads from a repo (compose files and workflows) is first checked against the parser's own reading for nesting, anchors, aliases and merges, so a hostile file cannot exhaust the runner's memory or time. A compose file or Dockerfile that cannot be read now makes its check an error naming the file, instead of being skipped.",
      "Control characters and invisible Unicode characters are removed from error lines and findings.",
    ],
    [
      "deps.v2 mierzy obrazy usług compose",
      "`image:` każdej usługi we własnych plikach compose repozytorium (`compose.yaml`, `docker-compose.yml` i ich warianty) jest mierzony względem Docker Huba, tak jak obrazy bazowe Dockerfile'ów: jak dawno temu wypchnięto nowszy tag tego samego wariantu i czy obraz jest przypięty skrótem (digest). Usługa, którą compose buduje sam, nie jest mierzona.",
      "Symbole zastępcze compose `${ZMIENNA:-domyślna}` są rozwiązywane z wartości domyślnych; zmienna bez wartości domyślnej liczy się jako nierozpoznana.",
      "Progi tymczasowe: najwyżej rok w tyle i żadnego obrazu bez skrótu. Wszystkie dziewięć repozytoriów rodziny przechodzi; deps.v2 pozostaje w inkubacji.",
      "Każdy plik YAML, który Anubis czyta z repozytorium (pliki compose i workflowy), jest najpierw sprawdzany według odczytu samego parsera pod kątem zagnieżdżenia, kotwic, aliasów i scaleń, więc wrogi plik nie wyczerpie pamięci ani czasu runnera. Plik compose lub Dockerfile, którego nie da się odczytać, powoduje teraz błąd sprawdzenia wskazujący ten plik, zamiast zostać pominiętym.",
      "Znaki sterujące i niewidoczne znaki Unicode są usuwane z komunikatów o błędach i z ustaleń.",
    ],
  ),
  release(
    "0.36.0",
    "2026-12-11",
    [
      "deps.v2 measures Docker base images",
      "Every `FROM` of a repo's own Dockerfiles is measured against Docker Hub: how long ago a newer tag of the same flavour was pushed, and whether the image is pinned by a digest.",
      "Only Docker Hub is asked, at three fixed addresses, within 300 requests a run; an image from another registry is counted as unresolved and never fetched.",
      "The provisional bars: at most a year behind, and no base image without a digest. deps.v2 stays incubating until they are confirmed.",
      "A repo without a Dockerfile of its own is not applicable; all nine of the family's repos pass.",
    ],
    [
      "deps.v2 mierzy obrazy bazowe Dockera",
      "Każde `FROM` we własnych Dockerfile'ach repozytorium jest mierzone względem Docker Huba: jak dawno temu wypchnięto nowszy tag tego samego wariantu i czy obraz jest przypięty skrótem (digest).",
      "Anubis pyta tylko Docker Huba, pod trzema stałymi adresami, w budżecie 300 zapytań na przebieg; obraz z innego rejestru liczy się jako nierozpoznany i nie jest pobierany.",
      "Progi tymczasowe: najwyżej rok w tyle i żadnego obrazu bazowego bez skrótu. deps.v2 pozostaje w inkubacji, dopóki nie zostaną potwierdzone.",
      "Repozytorium bez własnego Dockerfile'a nie podlega pomiarowi; wszystkie dziewięć repozytoriów rodziny przechodzi.",
    ],
  ),
  release(
    "0.35.1",
    "2026-12-11",
    [
      "The report app moves to port 8491",
      "The app is now at `https://anubis.localhost:8491`: port 8091 belongs to another project's test stack on the same machine.",
      "Nothing else changes: the same sign-in, the same certificate, the same data.",
    ],
    [
      "Aplikacja raportowa przenosi się na port 8491",
      "Aplikacja jest teraz pod adresem `https://anubis.localhost:8491`: port 8091 należy do stosu testowego innego projektu na tej samej maszynie.",
      "Nic poza tym się nie zmienia: to samo logowanie, ten sam certyfikat, te same dane.",
    ],
  ),
  release(
    "0.35.0",
    "2026-12-11",
    [
      "docs.v2 is available",
      "docs.v2's bars are confirmed: no broken link to a heading, unresolved bare file names never more than the accepted baseline, and the root `AGENTS.md` within 32,768 bytes. An ADR may now adopt it; docs.v1 stays available.",
      "docs.v1's page now names docs.v2 as the newer version.",
      "The brand teal is one shade darker in the light theme, so the Sign in button, every filled button and every link reach AA contrast (5.0:1); light and dark now use the same teal.",
      "The app's and the runner's images carry Anubis's release as their version label, and `status` shows it.",
    ],
    [
      "docs.v2 jest dostępny",
      "Progi docs.v2 są potwierdzone: żadnego zepsutego odnośnika do nagłówka, nierozpoznanych nazw plików nigdy więcej niż w zaakceptowanej linii bazowej, a główny `AGENTS.md` mieści się w 32 768 bajtach. ADR może go teraz przyjąć; docs.v1 pozostaje dostępny.",
      "Strona docs.v1 wskazuje teraz docs.v2 jako nowszą wersję.",
      "Turkus marki jest o odcień ciemniejszy w jasnym motywie, więc przycisk Zaloguj się, każdy wypełniony przycisk i każdy link mają kontrast AA (5,0:1); jasny i ciemny motyw używają teraz tego samego turkusu.",
      "Obrazy aplikacji i runnera noszą wersję Anubisa w etykiecie wersji, a `status` ją pokazuje.",
    ],
  ),
  release(
    "0.34.0",
    "2026-12-09",
    [
      "deps.v2, an incubating pack",
      "The Gradle wrapper's version is measured against Gradle's newest release: how many years behind it is.",
      "Every GitHub Action a workflow uses is measured against the action's newest release: years and major versions behind. A pin by commit takes its version from its `# v1.2.3` comment.",
      "Each `package-lock.json` is checked against its `package.json`: a range the lockfile does not record is out of sync.",
      "Both lookups go to GitHub's API only, within a budget of 3000 requests a run; deps.v1 stays available and unchanged.",
    ],
    [
      "deps.v2, pakiet w inkubacji",
      "Anubis mierzy wersję wrappera Gradle względem najnowszego wydania Gradle: o ile lat jest w tyle.",
      "Każda akcja GitHub, której używa workflow, jest mierzona względem najnowszego wydania tej akcji: lata i wersje główne w tyle. Przypięcie do commita bierze wersję z komentarza `# v1.2.3`.",
      "Każdy `package-lock.json` jest porównywany ze swoim `package.json`: zakres, którego plik blokady nie zapisuje, jest niezsynchronizowany.",
      "Oba odczyty idą tylko do API GitHuba, w budżecie 3000 zapytań na przebieg; deps.v1 pozostaje dostępny i bez zmian.",
    ],
  ),
  release(
    "0.33.0",
    "2026-12-09",
    [
      "docs.v2, an incubating pack",
      "A link to a heading that no longer exists counts as broken. Headings get their anchors the way GitHub makes them, duplicates included.",
      "A file named bare in backticks (`Main.kt`) that no file in the repo carries, and a directory the docs name that is gone, are listed; the bare names are ratcheted.",
      "The root `AGENTS.md` is measured, with a bar of 32,768 bytes (where Codex stops reading by default).",
      "docs.v2 keeps docs.v1's checks and bars; docs.v1 stays available and unchanged.",
    ],
    [
      "docs.v2, pakiet w inkubacji",
      "Link do nagłówka, którego już nie ma, liczy się jako zepsuty. Kotwice nagłówków powstają tak jak na GitHubie, także dla powtórzonych nagłówków.",
      "Plik wymieniony samą nazwą w odwrotnych apostrofach (`Main.kt`), którego nie ma w repozytorium, i katalog, którego już nie ma, trafiają na listę; dla liczby nieznalezionych nazw obowiązuje zapadka.",
      "Anubis mierzy główny `AGENTS.md` z progiem 32 768 bajtów (tyle domyślnie czyta Codex).",
      "docs.v2 zachowuje sprawdzenia i progi docs.v1; docs.v1 pozostaje dostępny i bez zmian.",
    ],
  ),
  release(
    "0.32.0",
    "2026-12-09",
    [
      "a faster overview",
      "The overview finds each repo and pack's newest result in one step per pair instead of reading every kept result, so it stays quick as the history grows (4 ms instead of 134 ms at a million results).",
      "A run's page and a result's page read their \"since last\" scores in one query instead of one per result.",
      "The app and runner images take Ubuntu's glibc security fix (CVE-2026-136270).",
    ],
    [
      "szybsze zestawienie",
      "Zestawienie znajduje najnowszy wynik każdego repozytorium i pakietu jednym krokiem na parę zamiast czytać każdy zapisany wynik, więc pozostaje szybkie, gdy historia rośnie (4 ms zamiast 134 ms przy milionie wyników).",
      "Strona uruchomienia i strona wyniku czytają wyniki „od ostatniego” jednym zapytaniem zamiast jednym na wynik.",
      "Obrazy aplikacji i runnera biorą poprawkę bezpieczeństwa glibc od Ubuntu (CVE-2026-136270).",
    ],
  ),
  release(
    "0.31.0",
    "2026-12-09",
    [
      "the runner, tested every night",
      "The nightly browser suite now starts the real runner container against a stand-in Toadie, and checks that its report arrives, its run is kept and this app shows it.",
      "`scripts/schedule.sh status` shows the daily sweep's setting, and says so when the runner keeps restarting, with the end of its log.",
    ],
    [
      "runner testowany co noc",
      "Nocny zestaw testów przeglądarkowych uruchamia teraz prawdziwy kontener runnera z zastępczym Toadiem i sprawdza, że raport dociera, uruchomienie jest zapisywane, a ta aplikacja je pokazuje.",
      "`scripts/schedule.sh status` pokazuje ustawienie codziennego przeglądu i mówi, gdy runner stale się restartuje, pokazując koniec jego dziennika.",
    ],
  ),
  release(
    "0.30.0",
    "2026-12-09",
    [
      "accepted baselines in the app",
      "When a ratchet's baseline was re-accepted with `anubis baseline accept`, the run report shows it under that threshold: when, from which value to which, and the reason you gave.",
      "The trend page of a repo and pack lists its accepted baselines, newest first.",
    ],
    [
      "przyjęte linie bazowe w aplikacji",
      "Gdy linię bazową zapadki przyjęto ponownie przez `anubis baseline accept`, raport uruchomienia pokazuje to pod tym progiem: kiedy, z jakiej wartości na jaką i podany powód.",
      "Strona trendu repozytorium i pakietu wypisuje jego przyjęte linie bazowe, od najnowszej.",
    ],
  ),
  release(
    "0.29.0",
    "2026-12-09",
    [
      "backups of the history store, and pruning old runs",
      "`scripts/store.sh backup` dumps the store into a Docker volume of its own and keeps the newest 14; `backups` lists them, and `verify` proves one by restoring it into a scratch database.",
      "`scripts/store.sh restore NAME --yes` puts one back, only while nothing else is connected and only a dump of the store's own schema version.",
      "`anubis store prune --older-than DAYS` (by hand, a dry run unless `--yes`) deletes old runs, but keeps each repo and pack's newest result and its arrow, and every accepted baseline.",
    ],
    [
      "kopie zapasowe magazynu historii i usuwanie starych uruchomień",
      "`scripts/store.sh backup` zrzuca magazyn do osobnego wolumenu Dockera i trzyma 14 najnowszych kopii; `backups` je wypisuje, a `verify` sprawdza kopię, odtwarzając ją w bazie roboczej.",
      "`scripts/store.sh restore NAZWA --yes` przywraca kopię, tylko gdy nic innego nie jest podłączone i tylko zrzut tej samej wersji schematu co magazyn.",
      "`anubis store prune --older-than DNI` (ręcznie, na próbę bez `--yes`) usuwa stare uruchomienia, ale zachowuje najnowszy wynik każdego repozytorium i pakietu wraz ze strzałką oraz każdą przyjętą linię bazową.",
    ],
  ),
  release(
    "0.28.0",
    "2026-12-09",
    [
      "a sturdier runner",
      "Two runs can no longer both take over a lock left by a killed run: the takeover happens under a guard of its own.",
      "The runner refuses to start with a git older than 2.43.0, and `scripts/schedule.sh status` shows the image's commit, whether it was built from uncommitted changes, and the git version.",
      "No single file the runner writes can grow past 1 GiB, and the workspace is cleaned only when it carries Anubis's own marker, so a wrong `ANUBIS_WORKSPACE` cannot lose anyone's files.",
    ],
    [
      "solidniejszy runner",
      "Dwa uruchomienia nie mogą już razem przejąć blokady po zabitym uruchomieniu: przejęcie odbywa się pod osobną strażą.",
      "Runner nie wystartuje z gitem starszym niż 2.43.0, a `scripts/schedule.sh status` pokazuje commit obrazu, to, czy zbudowano go z niezatwierdzonych zmian, i wersję gita.",
      "Żaden plik zapisywany przez runner nie urośnie ponad 1 GiB, a przestrzeń robocza jest sprzątana tylko wtedy, gdy nosi znacznik Anubisa, więc błędne `ANUBIS_WORKSPACE` nie usunie niczyich plików.",
    ],
  ),
  release(
    "0.27.0",
    "2026-12-09",
    [
      "a complexity pack, incubating",
      "`complexity.v1` measures how long and how branchy the functions of each repo's own main code are, in Kotlin and in TypeScript, test code excluded.",
      "It counts the functions over the family's own limits (Kotlin: 100 lines or 25 decision points; TypeScript: 360 lines or 50) and keeps those counts from growing, and it bars the 90th percentile of function length at 30 lines.",
      "It is incubating: the daily sweep and the overview show it, no ADR can adopt it yet, and its bars are provisional until you confirm them on its page, `/packs/complexity.v1`.",
    ],
    [
      "pakiet złożoności, w inkubacji",
      "`complexity.v1` mierzy, jak długie i jak rozgałęzione są funkcje własnego kodu głównego każdego repozytorium, w Kotlinie i w TypeScripcie, bez kodu testów.",
      "Liczy funkcje ponad limity, które rodzina już stosuje (Kotlin: 100 linii albo 25 punktów decyzji; TypeScript: 360 linii albo 50), pilnuje, żeby tych funkcji nie przybywało, i ogranicza 90. percentyl długości funkcji do 30 linii.",
      "Jest w inkubacji: codzienny przegląd i zestawienie go pokazują, żaden ADR nie może go jeszcze przyjąć, a jego progi są tymczasowe, dopóki ich nie potwierdzisz na jego stronie, `/packs/complexity.v1`.",
    ],
  ),
  release(
    "0.26.0",
    "2026-12-09",
    [
      "the runner's health on the overview",
      "Every hourly run records its attempt in the store, including a run where nothing was due and one that failed, so the app knows when the runner last ran.",
      "The overview shows a Runner line: when the last due run and the last sweep ran. It turns into a warning when the runner is late (no due run for two loop intervals, 2 hours by default, or no sweep kept that long past its own interval) or keeps failing (3 runs in a row with an error, even when a result also failed).",
      "`scripts/schedule.sh status` starts with a summary: the last run's exit code, or a warning when the last 3 runs ended in an error.",
      "A CI budget that names a step inside a job, such as `ci.server-tests`, now says that Anubis measures whole jobs only.",
    ],
    [
      "kondycja runnera w zestawieniu",
      "Każde cogodzinne uruchomienie zapisuje swoją próbę w magazynie, także takie, w którym nic nie było należne, i takie, które się nie powiodło, więc aplikacja wie, kiedy runner ostatnio działał.",
      "Zestawienie pokazuje wiersz Runner: kiedy był ostatni przebieg należnych i ostatni przegląd. Zmienia się w ostrzeżenie, gdy runner się spóźnia (brak przebiegu należnych przez dwa interwały pętli, domyślnie 2 godziny, albo brak zapisanego przeglądu tak długo po jego terminie) albo stale kończy się błędem (3 uruchomienia z rzędu z błędem, nawet gdy jakiś wynik też nie przeszedł).",
      "`scripts/schedule.sh status` zaczyna od podsumowania: kodu wyjścia ostatniego uruchomienia albo ostrzeżenia, gdy ostatnie 3 uruchomienia zakończyły się błędem.",
      "Budżet CI, który nazywa krok wewnątrz zadania, na przykład `ci.server-tests`, mówi teraz, że Anubis mierzy tylko całe zadania.",
    ],
  ),
  release(
    "0.25.0",
    "2026-12-08",
    [
      "light and dark themes, and this changelog",
      "An account menu in the header holds the language, the theme and Sign out. The theme is light, dark or system, and this browser remembers the choice.",
      "Every page reads in dark mode: the trend colours, the sparklines and the dimmed text keep their contrast in both themes.",
      "This changelog lists every release, newest first, in English and Polish. A dot on the account menu marks a release you have not read, and the version in the sidebar opens it.",
      "A new logo, the jade medallion, with a light and a dark version, and a new favicon.",
    ],
    [
      "jasny i ciemny motyw oraz ta historia zmian",
      "Menu konta w nagłówku zawiera język, motyw i wylogowanie. Motyw jest jasny, ciemny albo systemowy, a ta przeglądarka zapamiętuje wybór.",
      "Każda strona dobrze wygląda w trybie ciemnym: kolory zmian, wykresiki i przygaszony tekst zachowują kontrast w obu motywach.",
      "Ta historia zmian wymienia każde wydanie, od najnowszego, po angielsku i po polsku. Kropka przy menu konta oznacza wydanie, którego jeszcze nie przeczytano, a numer wersji na pasku bocznym je otwiera.",
      "Nowe logo, jadeitowy medalion, w wersji jasnej i ciemnej, oraz nowa ikona karty.",
    ],
  ),
  release(
    "0.24.0",
    "2026-12-08",
    [
      "the pack catalogue pages",
      "`/packs` lists every pack version this release ships, newest first, with its status, dimension and the rules that adopted it.",
      "`/packs/<id>`, for example `/packs/docs.v1`, is the page of one version: its checks, what each measures, where it applies and its bars. It is the page an ADR links.",
      "“Adopted by” is derived from the pairs Toadie has listed, never declared. The pages show even when the store does not answer; adoption is then unknown.",
      "The overview’s pack headers link to their pages. New API: `GET /api/v1/packs` and `/api/v1/packs/{id}`.",
    ],
    [
      "strony katalogu pakietów",
      "`/packs` wymienia każdą wersję pakietu z tego wydania, od najnowszej, z jej statusem, wymiarem i regułami, które ją przyjęły.",
      "`/packs/<id>`, na przykład `/packs/docs.v1`, to strona jednej wersji: jej sprawdzenia, to, co każde mierzy, gdzie się stosuje, i jej progi. To strona, którą linkuje ADR.",
      "„Przyjęty przez” jest wyprowadzane z par, które wymienił Toadie, nigdy deklarowane. Strony działają nawet wtedy, gdy magazyn nie odpowiada; przyjęcie jest wtedy nieznane.",
      "Nagłówki pakietów w zestawieniu prowadzą do ich stron. Nowe API: `GET /api/v1/packs` i `/api/v1/packs/{id}`.",
    ],
  ),
  release(
    "0.23.0",
    "2026-12-08",
    [
      "a daily advisory sweep",
      "After each hourly run, the runner sweeps every repo of `targets.yaml` with every pack, incubating ones included, once a day. Nothing goes to Toadie. `ANUBIS_SWEEP_HOURS` sets the interval and `off` disables it.",
      "The sweep is kept like any run: the overview, the trends and the run list fill daily, and it sets and advances ratchet baselines.",
      "Measured on 2026-12-08: 8 repos × 5 packs, 40 results in about 5 minutes.",
    ],
    [
      "codzienny przegląd doradczy",
      "Po każdym cogodzinnym przebiegu runner raz dziennie przegląda każde repozytorium z `targets.yaml` każdym pakietem, także tymi w inkubacji. Nic nie trafia do Toadie. `ANUBIS_SWEEP_HOURS` ustawia odstęp, a `off` wyłącza przegląd.",
      "Przegląd jest zapisywany jak każdy przebieg: zestawienie, trendy i lista przebiegów zapełniają się codziennie, a przegląd ustawia i przesuwa bazy odniesienia zapadek.",
      "Pomiar z 2026-12-08: 8 repozytoriów × 5 pakietów, 40 wyników w około 5 minut.",
    ],
  ),
  release(
    "0.22.0",
    "2026-12-08",
    [
      "known pairs, assessed at least weekly",
      "Every hourly run remembers each (rule, repo) pair Toadie lists as due (store migration V4).",
      "It also re-assesses the pairs last tried 7 or more days ago, at most 16 repos a run, so a waived or fresh repo keeps its numbers. `ANUBIS_DUE_KNOWN_DAYS` and `--known-older-than` set the age.",
      "A pair Toadie says is gone (`NOT_IN_SCOPE`, `RULE_NOT_ACTIVE`, `UNKNOWN_ENTITY`, `UNKNOWN_RULE`) is forgotten.",
      "The hourly run now always opens the store: a store that is down makes it an `ERROR`, even when nothing is due.",
    ],
    [
      "znane pary, oceniane co najmniej raz w tygodniu",
      "Każdy cogodzinny przebieg zapamiętuje każdą parę (reguła, repozytorium), którą Toadie podaje jako zaległą (migracja magazynu V4).",
      "Ocenia też ponownie pary, które ostatnio próbowano ocenić 7 lub więcej dni temu, z najwyżej 16 repozytoriów na przebieg, więc repozytorium z wyjątkiem albo ze świeżym wynikiem zachowuje swoje liczby. Wiek ustawiają `ANUBIS_DUE_KNOWN_DAYS` i `--known-older-than`.",
      "Para, o której Toadie mówi, że jej już nie ma (`NOT_IN_SCOPE`, `RULE_NOT_ACTIVE`, `UNKNOWN_ENTITY`, `UNKNOWN_RULE`), jest zapominana.",
      "Cogodzinny przebieg zawsze otwiera teraz magazyn: gdy magazyn nie działa, kończy się błędem `ERROR`, nawet jeśli nic nie jest zaległe.",
    ],
  ),
  release(
    "0.21.0",
    "2026-12-08",
    [
      "four packs available, and a baseline can be re-accepted",
      "`deps.v1`, `buildtime.v1`, `docs.v1` and `conventions.v1` are available: an ADR may adopt them, and `--due` then reports them to Toadie. Their bars are unchanged.",
      "The hourly run skips a pack the report key is not bound to, with one line in `scripts/schedule.sh status`, instead of ending in `ERROR`.",
      "`scripts/schedule.sh baseline accept …` re-accepts a ratchet’s baseline after a justified regression, with a reason the store keeps (migration V3). `baseline list` shows every baseline.",
      "`docs.v1` reads `~/Sources/<repo>/path` as another repo’s file. The overview dims a pair last kept over 30 days ago.",
    ],
    [
      "cztery pakiety dostępne i ponowne przyjęcie bazy odniesienia",
      "`deps.v1`, `buildtime.v1`, `docs.v1` i `conventions.v1` są dostępne: ADR może je przyjąć, a `--due` raportuje je wtedy do Toadie. Ich progi się nie zmieniły.",
      "Cogodzinny przebieg pomija pakiet, do którego klucz raportowy nie jest przypisany, i zapisuje jedną linię w `scripts/schedule.sh status` zamiast kończyć się błędem `ERROR`.",
      "`scripts/schedule.sh baseline accept …` przyjmuje ponownie bazę odniesienia zapadki po uzasadnionym pogorszeniu, z powodem, który magazyn zachowuje (migracja V3). `baseline list` pokazuje każdą bazę.",
      "`docs.v1` czyta `~/Sources/<repo>/path` jako plik innego repozytorium. Zestawienie przygasza parę, której wynik zapisano ponad 30 dni temu.",
    ],
  ),
  release(
    "0.20.0",
    "2026-12-08",
    [
      "everything runs in a container",
      "The hourly `anubis run --due` runs in the `anubis-runner` container (`scripts/schedule.sh up | status | run-now | down`). The launchd agent is gone, and nothing of Anubis runs on the host.",
      "Local credentials are fixed values, like the sibling apps: sign in as `admin@anubis.local` / `changeme` unless `ANUBIS_APP_EMAIL` and `ANUBIS_APP_PASSWORD` say otherwise.",
      "The https keystore is a Docker volume made by `keytool` in a one-off container. The CLI reads `ANUBIS_*` variables when no flag names a setting.",
      "The runner is hardened: a read-only filesystem, no capabilities, capped memory. The real Toadie key only goes to the real network.",
    ],
    [
      "wszystko działa w kontenerze",
      "Cogodzinne `anubis run --due` działa w kontenerze `anubis-runner` (`scripts/schedule.sh up | status | run-now | down`). Agenta launchd już nie ma, a nic z Anubisa nie działa na hoście.",
      "Lokalne dane logowania mają stałe wartości, jak w pozostałych aplikacjach rodziny: loguj się jako `admin@anubis.local` / `changeme`, chyba że `ANUBIS_APP_EMAIL` i `ANUBIS_APP_PASSWORD` mówią inaczej.",
      "Magazyn kluczy https to wolumen Dockera, który tworzy `keytool` w jednorazowym kontenerze. CLI czyta zmienne `ANUBIS_*`, gdy żadna flaga nie podaje ustawienia.",
      "Runner jest utwardzony: system plików tylko do odczytu, bez uprawnień (capabilities), z limitem pamięci. Prawdziwy klucz Toadie trafia tylko do prawdziwej sieci.",
    ],
  ),
  release(
    "0.19.0",
    "2026-12-08",
    [
      "`anubis new pack`, sample repos and goldens",
      "`anubis new pack <name>.v<N>` writes a pack manifest’s skeleton: incubating, never overwriting a file, and the next version starts from the newest one’s checks.",
      "Two sample repos with known flaws: `slow-ci` and `neglected`.",
      "Golden measurements (`fixtures/expected`) pin what each of the eight checks measures on the sample repos, compared byte for byte on every build.",
      "What the released packs decide about the sample repos is pinned by hand: a change that moves a verdict belongs in the pack’s next version.",
    ],
    [
      "`anubis new pack`, przykładowe repozytoria i wzorce",
      "`anubis new pack <nazwa>.v<N>` zapisuje szkielet manifestu pakietu: w inkubacji, bez nadpisywania pliku, a następna wersja zaczyna od sprawdzeń najnowszej.",
      "Dwa przykładowe repozytoria ze znanymi wadami: `slow-ci` i `neglected`.",
      "Wzorcowe pomiary (`fixtures/expected`) utrwalają to, co każde z ośmiu sprawdzeń mierzy w przykładowych repozytoriach; przy każdym buildzie porównuje się je bajt po bajcie.",
      "To, co wydane pakiety orzekają o przykładowych repozytoriach, jest utrwalone ręcznie: zmiana, która przesuwa werdykt, należy do następnej wersji pakietu.",
    ],
  ),
  release(
    "0.18.1",
    "2026-12-08",
    [
      "no certificate authority for the app’s https",
      "`scripts/app.sh cert` makes a self-signed certificate for `anubis.localhost` only, with the JDK’s `keytool`. mkcert and its certificate authority are no longer needed.",
      "The certificate is not a CA and is valid only for https servers, for 825 days. Trusting it in your keychain is optional: one command, which `cert` prints with its undo.",
      "An existing keystore is kept, so a trust you already gave stays valid.",
    ],
    [
      "bez urzędu certyfikacji dla https aplikacji",
      "`scripts/app.sh cert` tworzy samopodpisany certyfikat wyłącznie dla `anubis.localhost`, za pomocą `keytool` z JDK. mkcert i jego urząd certyfikacji nie są już potrzebne.",
      "Certyfikat nie jest urzędem certyfikacji i obowiązuje tylko dla serwerów https, przez 825 dni. Zaufanie mu w pęku kluczy jest opcjonalne: to jedno polecenie, które `cert` wypisuje razem z poleceniem cofającym.",
      "Istniejący magazyn kluczy zostaje, więc zaufanie, które już nadałeś, pozostaje ważne.",
    ],
  ),
  release(
    "0.18.0",
    "2026-12-08",
    [
      "the cross-repo overview and the pair trend",
      "The overview is the app’s home (`/`): repos by packs, each cell the newest kept result of that pair from whichever run kept it, with its verdict, score, trend arrow and age.",
      "`/trend?repo=…&pack=…` charts one pair’s scores and lists its kept results, newest first, each linking to its card.",
      "The runs list moved to `/runs`; every `/runs/<id>#<repo>/<pack>` link works as before. New API: `GET /api/v1/overview` and `/api/v1/trend`.",
    ],
    [
      "zestawienie repozytoriów i trend pary",
      "Zestawienie to strona główna aplikacji (`/`): repozytoria według pakietów, a w każdej komórce najnowszy zapisany wynik danej pary z dowolnego przebiegu, z werdyktem, wynikiem, strzałką trendu i wiekiem.",
      "`/trend?repo=…&pack=…` rysuje wykres wyników jednej pary i wymienia jej zapisane wyniki, od najnowszego, każdy z linkiem do swojej karty.",
      "Lista przebiegów przeniosła się pod `/runs`; każdy link `/runs/<id>#<repo>/<pack>` działa jak dawniej. Nowe API: `GET /api/v1/overview` i `/api/v1/trend`.",
    ],
  ),
  release(
    "0.17.1",
    "2026-12-08",
    [
      "dependency updates",
      "Postgres 19 for the history store. A Postgres 18 data volume cannot be opened by 19, and later major updates need a dump and restore.",
      "Node 26.14.0 LTS and Temurin 21.0.13.1 everywhere; kaml 0.104.0, kotlinx-serialization 1.13.0, Exposed 1.6.1 and actions/setup-node 7.2.0.",
      "No new features and no schema change.",
    ],
    [
      "aktualizacje zależności",
      "Postgres 19 dla magazynu historii. Wolumenu danych Postgresa 18 nie da się otworzyć w wersji 19, a kolejne duże aktualizacje wymagają zrzutu i odtworzenia.",
      "Node 26.14.0 LTS i Temurin 21.0.13.1 wszędzie; kaml 0.104.0, kotlinx-serialization 1.13.0, Exposed 1.6.1 i actions/setup-node 7.2.0.",
      "Bez nowych funkcji i bez zmiany schematu.",
    ],
  ),
  release(
    "0.17.0",
    "2026-12-08",
    [
      "the report app and evidence links",
      "A read-only web app over the history store, on loopback only: the kept runs, and a run’s report with a card per repo and pack (verdict, score, the change since last, thresholds with margins, measurements with sparklines, findings, checks), in English and Polish.",
      "One account signs in; sessions live in memory: access tokens last 15 minutes, a session ends after 12 hours at most, and repeated failures lock the sign-in. The app reads the store with the SELECT-only role `anubis_report`.",
      "`anubis run --due` gives each result Toadie gets a link to its card, `…/runs/<run>#<repo>/<pack>`, once the report URL is set.",
      "`scripts/app.sh cert | up | status | down` runs the app in a hardened container: non-root, read-only, no capabilities.",
    ],
    [
      "aplikacja z raportami i linki do dowodów",
      "Aplikacja webowa tylko do odczytu nad magazynem historii, dostępna wyłącznie na loopbacku: zapisane przebiegi i raport przebiegu z kartą na każde repozytorium i pakiet (werdykt, wynik, zmiana od ostatniego, progi z marginesami, pomiary z wykresikami, znaleziska, sprawdzenia), po angielsku i po polsku.",
      "Loguje się jedno konto; sesje żyją w pamięci: tokeny dostępu ważą 15 minut, sesja kończy się najpóźniej po 12 godzinach, a kolejne nieudane próby blokują logowanie. Aplikacja czyta magazyn jako rolę `anubis_report`, która ma tylko prawo SELECT.",
      "`anubis run --due` dodaje do każdego wyniku wysyłanego do Toadie link do jego karty, `…/runs/<przebieg>#<repo>/<pakiet>`, gdy adres raportów jest ustawiony.",
      "`scripts/app.sh cert | up | status | down` uruchamia aplikację w utwardzonym kontenerze: bez roota, tylko do odczytu, bez uprawnień (capabilities).",
    ],
  ),
  release(
    "0.16.0",
    "2026-12-07",
    [
      "the report’s detail in the store",
      "Schema V2 keeps every check (duration, error, provenance), every threshold outcome with its bound, value and margin, and the first 200 findings of each check.",
      "Toadie’s message carries the score’s change: `score 82 (−3 since last)`, `(+3 since last)` or `(no change since last)`.",
      "`anubis run --due` keeps the run, then reports. A store problem is one `store:` note, and Toadie still gets every result.",
    ],
    [
      "szczegóły raportu w magazynie",
      "Schemat V2 zachowuje każde sprawdzenie (czas, błąd, pochodzenie), każdy wynik progu z jego granicą, wartością i marginesem oraz pierwsze 200 znalezisk każdego sprawdzenia.",
      "Komunikat dla Toadie niesie zmianę wyniku: `score 82 (−3 since last)`, `(+3 since last)` albo `(no change since last)`.",
      "`anubis run --due` zapisuje przebieg, a dopiero potem raportuje. Problem z magazynem to jedna notatka `store:`, a Toadie nadal dostaje każdy wynik.",
    ],
  ),
  release(
    "0.15.0",
    "2026-12-07",
    [
      "the history store and ratchets",
      "A pack threshold can be a ratchet (`ratchet: true`): no worse than the repo’s accepted baseline. The first kept run sets it, and only a strictly better value moves it. `conventions.v1` ratchets the suppression count.",
      "Postgres runs in a container of its own (`scripts/store.sh up | status | down`) and keeps runs, results, measurements and baselines, on R2DBC with Flyway.",
      "`--due` and `--all` keep their runs; `--repo` only reads baselines; `--no-store` skips the store. A store problem never stops a run.",
      "The JSON report is now `anubis.run.v3`, and the text report shows each ratchet’s baseline and margin.",
    ],
    [
      "magazyn historii i zapadki",
      "Próg pakietu może być zapadką (`ratchet: true`): nie gorzej niż przyjęta baza odniesienia repozytorium. Pierwszy zapisany przebieg ją ustawia, a przesuwa ją tylko wartość ściśle lepsza. `conventions.v1` ma zapadkę na liczbie wyłączeń.",
      "Postgres działa we własnym kontenerze (`scripts/store.sh up | status | down`) i przechowuje przebiegi, wyniki, pomiary i bazy odniesienia, przez R2DBC i Flyway.",
      "`--due` i `--all` zapisują swoje przebiegi; `--repo` tylko czyta bazy odniesienia; `--no-store` pomija magazyn. Problem z magazynem nigdy nie zatrzymuje przebiegu.",
      "Raport JSON to teraz `anubis.run.v3`, a raport tekstowy pokazuje bazę odniesienia i margines każdej zapadki.",
    ],
  ),
  release(
    "0.14.0",
    "2026-12-07",
    [
      "`conventions.v1`, the suppression count",
      "A new incubating pack. Its `suppressions` check counts `@Suppress`, `eslint-disable…` and `@ts-ignore`-style directives in a repo’s own Kotlin, TypeScript and JavaScript sources.",
      "A suppression with no comment saying why is unjustified: the comment can be on the same line, on the line above or below, or eslint’s `-- reason`. The bar is none.",
      "The scanners are linear and hand-written, and Kotlin is lexed, so a `@Suppress` inside a string or a comment is not counted. A repo over a bound is an `ERROR`, never a partial count.",
    ],
    [
      "`conventions.v1`, liczba wyłączeń",
      "Nowy pakiet w inkubacji. Jego sprawdzenie `suppressions` liczy `@Suppress`, `eslint-disable…` i dyrektywy w rodzaju `@ts-ignore` we własnych źródłach repozytorium w Kotlinie, TypeScripcie i JavaScripcie.",
      "Wyłączenie bez komentarza, który mówi dlaczego, jest nieuzasadnione: komentarz może być w tej samej linii, w linii powyżej lub poniżej albo jako `-- powód` eslinta. Poprzeczka to zero.",
      "Skanery są liniowe i napisane ręcznie, a Kotlin jest analizowany leksykalnie, więc `@Suppress` w łańcuchu znaków albo komentarzu nie jest liczony. Repozytorium ponad limitem to `ERROR`, nigdy liczba częściowa.",
    ],
  ),
  release(
    "0.13.0",
    "2026-12-07",
    [
      "hardening and polish",
      "Every answer read over HTTP is bounded: GitHub at 16 MiB, Toadie at 8 MiB (64 KiB for an error body).",
      "GitHub’s answers are remembered for a run, so `buildtime.v0` and `buildtime.v1` ask GitHub once.",
      "The text report rounds to two decimals and names the commit each repo was assessed at (`repo @ 0123456789ab`).",
    ],
    [
      "utwardzenie i szlify",
      "Każda odpowiedź czytana przez HTTP ma limit: GitHub 16 MiB, Toadie 8 MiB (64 KiB dla treści błędu).",
      "Odpowiedzi GitHuba są pamiętane przez jeden przebieg, więc `buildtime.v0` i `buildtime.v1` pytają GitHuba raz.",
      "Raport tekstowy zaokrągla do dwóch miejsc po przecinku i podaje commit, na którym oceniono każde repozytorium (`repo @ 0123456789ab`).",
    ],
  ),
  release(
    "0.12.0",
    "2026-12-07",
    [
      "`anubis run --all`, the advisory sweep on demand",
      "`targets.yaml` lists the eight repos; `--targets FILE` sweeps another list.",
      "`anubis run --all` runs every pack that is not deprecated, incubating ones included, over every target, as one run with one report. Nothing goes to Toadie.",
      "The first sweep, 8 repos × 4 packs, took 3–4 minutes, and two runs gave identical results.",
    ],
    [
      "`anubis run --all`, przegląd doradczy na żądanie",
      "`targets.yaml` wymienia osiem repozytoriów; `--targets PLIK` przegląda inną listę.",
      "`anubis run --all` uruchamia każdy pakiet, który nie jest wycofany, także w inkubacji, na każdym celu, jako jeden przebieg z jednym raportem. Nic nie trafia do Toadie.",
      "Pierwszy przegląd, 8 repozytoriów × 4 pakiety, trwał 3–4 minuty, a dwa przebiegi dały identyczne wyniki.",
    ],
  ),
  release(
    "0.11.0",
    "2026-12-07",
    [
      "`docs.v1`, do the docs still match the repo?",
      "`doc-references` checks that relative links, path-shaped code spans and `path:line` references in a repo’s own Markdown name files and lines that exist.",
      "`always-loaded-docs` measures root `CLAUDE.md` with its `@` imports in bytes, the missing imports and the largest nested `CLAUDE.md`.",
      "Provisional bars: no broken reference, at most 36,000 bytes, no missing import. A repo is read from its snapshot only, and its docs are treated as untrusted input.",
    ],
    [
      "`docs.v1`, czy dokumentacja nadal zgadza się z repozytorium?",
      "`doc-references` sprawdza, czy względne linki, fragmenty kodu w kształcie ścieżki i odwołania `path:line` we własnym Markdownie repozytorium wskazują istniejące pliki i linie.",
      "`always-loaded-docs` mierzy w bajtach główny `CLAUDE.md` wraz z importami `@`, brakujące importy i największy zagnieżdżony `CLAUDE.md`.",
      "Tymczasowe progi: brak zepsutych odwołań, najwyżej 36 000 bajtów, brak brakujących importów. Repozytorium jest czytane tylko z migawki, a jego dokumentacja jest traktowana jako dane niezaufane.",
    ],
  ),
  release(
    "0.10.0",
    "2026-12-07",
    [
      "`buildtime.v1`, how CI behaves over time",
      "`ci-job-times` takes each CI job’s median and p90 over the newest 20 successful runs on the default branch, against the repo’s own alarm and the job’s `timeout-minutes`.",
      "Provisional bars: a budgets file, no job’s p90 over its alarm, p90 at most 50% of the time-out, and no unreadable time-out.",
      "`buildtime.v0` and the hourly run are unchanged. Per-test times wait for JUnit XML in the siblings’ CI.",
    ],
    [
      "`buildtime.v1`, jak CI zachowuje się w czasie",
      "`ci-job-times` bierze medianę i p90 każdego zadania CI z 20 najnowszych udanych przebiegów na domyślnej gałęzi i porównuje je z alarmem samego repozytorium oraz z `timeout-minutes` zadania.",
      "Tymczasowe progi: plik budżetów, p90 żadnego zadania powyżej jego alarmu, p90 najwyżej 50% limitu czasu i brak nieczytelnego limitu czasu.",
      "`buildtime.v0` i cogodzinny przebieg się nie zmieniają. Czasy pojedynczych testów czekają na JUnit XML w CI pozostałych repozytoriów.",
    ],
  ),
  release(
    "0.9.0",
    "2026-12-07",
    [
      "`NOT_APPLICABLE` reaches Toadie",
      "A pack that applies to none of a repo’s checks is reported to Toadie as `NOT_APPLICABLE`, with the reason in the message, instead of as no result.",
      "The record stops being due every hour; after `freshnessDays` it goes `STALE` and is assessed again.",
      "The contract file and its fixture are byte-identical copies of Hammurabi’s and Toadie’s.",
    ],
    [
      "`NOT_APPLICABLE` dociera do Toadie",
      "Pakiet, który nie dotyczy żadnego sprawdzenia repozytorium, jest zgłaszany do Toadie jako `NOT_APPLICABLE`, z przyczyną w komunikacie, zamiast braku wyniku.",
      "Rekord przestaje być zaległy co godzinę; po `freshnessDays` przechodzi w `STALE` i jest oceniany ponownie.",
      "Plik kontraktu i jego fikstura są kopiami bajt w bajt z Hammurabiego i Toadie.",
    ],
  ),
  release(
    "0.8.0",
    "2026-12-07",
    [
      "`deps.v1`, the dependency update gap",
      "`gradle-update-gap` compares the version catalog’s libraries and plugins, and imported catalogs, with Maven Central: libyears, majors behind, outdated and unresolved.",
      "`npm-update-gap` compares direct dependencies at their `package-lock.json` versions with the npm registry. `dependabot-bumps` counts open Dependabot pull requests and the age of the oldest.",
      "Two fixed https hosts, bounded and memoised, 1,000 requests a run. A registry failure is an `ERROR`, never a partial result.",
      "The pack is incubating, so `--due` skips it, and its bars are provisional.",
    ],
    [
      "`deps.v1`, zaległości w aktualizacji zależności",
      "`gradle-update-gap` porównuje biblioteki i wtyczki z katalogu wersji oraz katalogi importowane z Maven Central: libyears, zaległe wersje główne, nieaktualne i nierozpoznane.",
      "`npm-update-gap` porównuje bezpośrednie zależności w wersjach z `package-lock.json` z rejestrem npm. `dependabot-bumps` liczy otwarte pull requesty Dependabota i wiek najstarszego.",
      "Dwa stałe hosty https, z limitami i pamięcią podręczną, 1000 zapytań na przebieg. Awaria rejestru to `ERROR`, nigdy wynik częściowy.",
      "Pakiet jest w inkubacji, więc `--due` go pomija, a jego progi są tymczasowe.",
    ],
  ),
  release(
    "0.7.0",
    "2026-12-06",
    [
      "what a repo is, and where a check applies",
      "`anubis facts --repo <path|url>` shows what Anubis detects: traits (kotlin, gradle, npm, react…), languages, modules, OpenAPI specs, e2e suites, docs and CI files.",
      "A check can declare `appliesTo: [gradle, kotlin]`. A threshold that does not apply is `NOT_APPLICABLE` and stays out of the verdict and the score.",
      "Repos are read without being built: a shallow https download once per commit into the workspace, kept for a day. The JSON report is now `anubis.run.v2`.",
    ],
    [
      "czym jest repozytorium i gdzie stosuje się sprawdzenie",
      "`anubis facts --repo <ścieżka|url>` pokazuje, co Anubis wykrywa: cechy (kotlin, gradle, npm, react…), języki, moduły, specyfikacje OpenAPI, zestawy e2e, dokumentację i pliki CI.",
      "Sprawdzenie może zadeklarować `appliesTo: [gradle, kotlin]`. Próg, który się nie stosuje, jest `NOT_APPLICABLE` i nie wchodzi do werdyktu ani do wyniku.",
      "Repozytoria są czytane bez budowania: płytkie pobranie przez https raz na commit do przestrzeni roboczej, trzymane przez dobę. Raport JSON to teraz `anubis.run.v2`.",
    ],
  ),
  release(
    "0.6.0",
    "2026-12-06",
    [
      "packs are files",
      "Each pack is a YAML file, `packs/<name>/<version>/pack.yaml`, with its status, checks, thresholds and changelog, changed by pull request. The files are read strictly: an unknown key or a file in the wrong place is refused, not guessed.",
      "`anubis validate` checks every manifest. With `--since <tag>` it also refuses a material change to a released pack, which needs a new pack version; CI runs it against the last release.",
      "`anubis try <pack|check> --repo <path|url>` runs one pack or check and prints the result, storing and reporting nothing. `--packs <dir>` tries edited manifests.",
    ],
    [
      "pakiety są plikami",
      "Każdy pakiet to plik YAML, `packs/<nazwa>/<wersja>/pack.yaml`, ze statusem, sprawdzeniami, progami i dziennikiem zmian, zmieniany przez pull request. Pliki są czytane ściśle: nieznany klucz albo plik w złym miejscu zostaje odrzucony, a nie zgadnięty.",
      "`anubis validate` sprawdza każdy manifest. Z `--since <tag>` odrzuca też istotną zmianę wydanego pakietu, która wymaga nowej wersji pakietu; CI uruchamia to wobec ostatniego wydania.",
      "`anubis try <pakiet|sprawdzenie> --repo <ścieżka|url>` uruchamia jeden pakiet albo sprawdzenie i wypisuje wynik, niczego nie zapisując ani nie raportując. `--packs <katalog>` pozwala wypróbować zmienione manifesty.",
    ],
  ),
  release(
    "0.5.0",
    "2026-12-06",
    [
      "the hourly schedule on the Mac",
      "`scripts/schedule.sh install` sets up a launchd agent that runs `anubis run --due` every hour against Toadie, from a copy of the built launcher, so rebuilding or switching branches never changes what runs.",
      "`status` shows the agent and the end of its log, `run-now` starts a run, and `uninstall` removes the agent and keeps the logs. Each run is logged with a timestamp and its exit code.",
      "Release 0.20.0 replaced the agent with the runner container.",
    ],
    [
      "cogodzinny harmonogram na Macu",
      "`scripts/schedule.sh install` instaluje agenta launchd, który co godzinę uruchamia `anubis run --due` wobec Toadie, ze skopiowanego zbudowanego programu, więc przebudowa ani zmiana gałęzi nie zmienia tego, co działa.",
      "`status` pokazuje agenta i koniec jego dziennika, `run-now` uruchamia przebieg, a `uninstall` usuwa agenta i zostawia dzienniki. Każdy przebieg jest zapisany ze znacznikiem czasu i kodem wyjścia.",
      "Wydanie 0.20.0 zastąpiło agenta kontenerem runnera.",
    ],
  ),
  release(
    "0.4.0",
    "2026-12-06",
    [
      "the Toadie client",
      "`anubis run --due` asks Toadie which records are due for each pack, assesses those repos and reports each verdict back to its record. `--pack` limits it, and `--no-report-to-toadie` assesses without reporting.",
      "Toadie is `http://localhost:8081` unless `--toadie-url` says otherwise. The `report` key is read from `~/.config/anubis/toadie-report.key`, readable by its owner only.",
      "Toadie sees the verdict and a one-line message, for example `score 0 · 1 of 2 thresholds break: ci-durations.jobs_over_alarm`.",
      "`anubis run --repo … --pack …` stays local and sends nothing.",
    ],
    [
      "klient Toadie",
      "`anubis run --due` pyta Toadie, które rekordy są zaległe w każdym pakiecie, ocenia te repozytoria i odsyła każdy werdykt do jego rekordu. `--pack` zawęża wybór, a `--no-report-to-toadie` ocenia bez raportowania.",
      "Toadie to `http://localhost:8081`, chyba że `--toadie-url` mówi inaczej. Klucz `report` jest czytany z `~/.config/anubis/toadie-report.key`, czytelnego tylko dla właściciela.",
      "Toadie widzi werdykt i jednowierszowy komunikat, na przykład `score 0 · 1 of 2 thresholds break: ci-durations.jobs_over_alarm`.",
      "`anubis run --repo … --pack …` pozostaje lokalne i niczego nie wysyła.",
    ],
  ),
  release(
    "0.3.0",
    "2026-12-06",
    [
      "the first pack, `buildtime.v0`",
      "`anubis run --repo https://github.com/<owner>/<repo> --pack buildtime.v0` compares each CI job’s median time over its last successful runs with the repo’s own budget in `scripts/timings/budgets.json`.",
      "A job whose median is over its alarm fails the pack, and so does a repo with no budgets file. Jobs over their target are listed but do not fail it.",
      "The GitHub token is read from `~/.config/anubis/github.token`, readable by its owner only. Without it Anubis calls GitHub anonymously and can check about one repo an hour.",
    ],
    [
      "pierwszy pakiet, `buildtime.v0`",
      "`anubis run --repo https://github.com/<właściciel>/<repo> --pack buildtime.v0` porównuje medianę czasu każdego zadania CI z jego ostatnich udanych przebiegów z budżetem samego repozytorium w `scripts/timings/budgets.json`.",
      "Zadanie, którego mediana przekracza alarm, nie zalicza pakietu, tak samo repozytorium bez pliku budżetów. Zadania powyżej celu są wymienione, ale nie powodują niezaliczenia pakietu.",
      "Token GitHub jest czytany z `~/.config/anubis/github.token`, czytelnego tylko dla właściciela. Bez niego Anubis łączy się z GitHubem anonimowo i może sprawdzić mniej więcej jedno repozytorium na godzinę.",
    ],
  ),
  release(
    "0.2.0",
    "2026-12-06",
    [
      "the engine and `anubis run`",
      "`anubis run --repo <path|url>… --pack <id>… [--format text|json]` runs packs of checks over repos and prints a report, as text or as JSON (`anubis.run.v1`). Nothing goes to Toadie yet.",
      "A threshold that breaks makes the verdict `FAIL`; one that cannot be measured makes it `ERROR`; otherwise it is `PASS`. The score is the share of thresholds that hold, and only a full pass scores 100.",
      "Exit codes: 0 all pass, 1 a fail, 2 a wrong command line, 3 an error.",
    ],
    [
      "silnik i `anubis run`",
      "`anubis run --repo <ścieżka|url>… --pack <id>… [--format text|json]` uruchamia pakiety sprawdzeń na repozytoriach i wypisuje raport, tekstowy albo JSON (`anubis.run.v1`). Nic nie trafia jeszcze do Toadie.",
      "Przekroczony próg daje werdykt `FAIL`, próg, którego nie da się zmierzyć, daje `ERROR`, a w pozostałych przypadkach jest `PASS`. Wynik to odsetek spełnionych progów, a 100 daje tylko pełne zaliczenie.",
      "Kody wyjścia: 0 wszystko zaliczone, 1 niezaliczenie, 2 błędne wywołanie, 3 błąd.",
    ],
  ),
  release(
    "0.1.0",
    "2026-12-06",
    [
      "the scaffold",
      "A Kotlin library (`core`) and a command line (`cli`) in the family’s shape: strict dependency locking and checksums, detekt with zero findings, and 100% line and branch coverage.",
      "`scripts/gates.sh` and CI run the same gates, and the first design note, `DESIGN.md`, records the decisions so far.",
      "The command line knows `--help` and `--version`; there are no packs yet.",
    ],
    [
      "szkielet projektu",
      "Biblioteka w Kotlinie (`core`) i wiersz poleceń (`cli`) w kształcie rodziny projektów: ścisłe blokowanie zależności i sumy kontrolne, detekt bez uwag i 100% pokrycia linii oraz gałęzi.",
      "`scripts/gates.sh` i CI uruchamiają te same bramki, a pierwsza notatka projektowa, `DESIGN.md`, zapisuje dotychczasowe decyzje.",
      "Wiersz poleceń zna `--help` i `--version`; pakietów jeszcze nie ma.",
    ],
  ),
];
