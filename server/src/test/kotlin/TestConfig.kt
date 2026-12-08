package ch.nokillswit.anubis.server

import ch.nokillswit.anubis.store.StoreUrl

const val TEST_APP_PASSWORD = "app-secret-of-24-or-more-characters"

/** A configuration for tests that build servers: the plain connector on a free port, no https, no web app. */
fun testConfig(): AppConfig = AppConfig(
    storeUrl = StoreUrl.onComposeNetwork("jdbc:postgresql://anubis-store:5432/anubis"),
    reportPassword = "report-secret",
    email = "me@anubis.test",
    account = Account.of("me@anubis.test", TEST_APP_PASSWORD),
    httpPort = 0,
    tls = null,
    webStaticDir = null,
)
