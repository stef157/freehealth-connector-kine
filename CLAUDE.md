# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What this is

Freehealth Connector (FHC) is a Spring Boot middleware that exposes the Belgian **eHealth / MyCareNet** SOAP web
services as a REST API. It is a "massively multi-user" rewrite of the official eHealth connector: instead of running
one connector instance per healthcare professional with a locally installed keystore, it keeps many users' keystores
and SAML tokens in memory (Hazelcast) and serves them concurrently.

Everything downstream (SAML/STS authentication, end-to-end encryption, sealing, timestamping, KMEHR payloads) is
imposed by the eHealth platform specifications — the code mirrors those specs closely, which explains the volume of
generated JAXB classes and XSD/WSDL resources.

## Toolchain and build

Gradle 9.3.0 (wrapper) · Kotlin 2.2.10 · Spring Boot 3.5.13 · Jetty 12 (Tomcat is excluded globally) ·
**Java 21 target, virtual threads on**. The build is `build.gradle.kts` with its versions in `libs.versions.toml`.

Build with a JDK 21:

```bash
export JAVA_HOME=$(/usr/libexec/java_home -v 21)
./gradlew bootRun          # starts on port 8090 (the README's 8080 is stale — see application.properties)
./gradlew build            # compile + test
./gradlew test             # integration tests, see caveats below
./gradlew test --tests "org.taktik.freehealth.middleware.web.controllers.STSControllerTest"
./gradlew test --tests "*.STSControllerTest.requestToken"
./gradlew ktlint           # style check (not wired into `check`)
./gradlew ktlintFormat     # auto-fix
./gradlew dockerize        # local image docker.taktik.be/icure/freehealth-connector:<version>
./gradlew dockerize -PgitVersion=3.5.0   # …tagged 3.5.0 instead of the default 0.0.1-SNAPSHOT
```

**Since 07/09/2026 the image is named `kinedesk/fhc`, never upstream's name again** — the tag is
`kinedesk/fhc:0.3.<n>-<sha10>`, and it applies from the next release; the image in production still carries
the old name, which is why the compose pin does too until it is bumped.

`dockerize` is defined in `build.gradle.kts` here, not by a plugin: it runs `bootJar` and then `docker build` on the
repo's own `Dockerfile` (`eclipse-temurin:21-jre`, **shell** entrypoint so `JAVA_OPTS` still reaches the JVM — see the
licence section, that is where the CIN credentials travel). `dockerPush` pushes the same tag. Upstream instead builds
`build.Dockerfile` + `package.Dockerfile` onto `gcr.io/distroless/java21-debian12` from `ci/cloudbuild.yaml`; those
files are left in place for its CI but are not what this deployment uses — the distroless entrypoint is
`["java","-jar",…]` with no shell, so it would silently drop `JAVA_OPTS`.

The image is now **arm64-native** (588 MB): no more `InvalidBaseImagePlatform`, no more amd64 emulation. It boots in
**~7.5 s**, where the emulated Java 8 image took ~28 s.

`./gradlew compileKotlin` under JDK 21 succeeds from a clean state in ~3 min (first run also downloads from the
repositories below) and emits a long tail of harmless Kotlin warnings — unnecessary `!!`, useless elvis operands,
shadowed names, deprecations. They are pre-existing; don't treat them as something your change introduced.

**The build no longer reads `maven.taktik.be`** (upstream PR #139 on `main`, #138 on `master`, merged here
02/12/2026): that repository answers **401** to anonymous reads since 12/2026, so a build that still pointed at it
only worked from a warm Gradle cache. `settings.gradle.kts` now resolves Taktik's artifacts from GCP Artifact
Registry — `europe-west1-maven.pkg.dev/taktik-icure/maven-icure` and `…/maven-icure-public` — plus
`www.e-contract.be/maven2` (commons-eid) and `repo.spring.io/milestone`, restricted to `org.springframework.cloud`.
**Measured from an empty cache, 02/12/2026, on `9b331c045`**: `GRADLE_USER_HOME=<empty dir> ./gradlew compileKotlin
--refresh-dependencies --no-daemon -Dmaven.repo.local=<empty dir>` → `BUILD SUCCESSFUL` in 2 min 39 s, zero
`maven.taktik.be` request, no `Could not resolve`, no 401/403. `maven-icure` served, without credentials, the three
`com.taktik.boot` starters (`micrometer` and `gke-logging` `3.4.34-g3238a3228e`, `hazelcast` `2.1-0-g4d5d84ad53`),
their parent poms and the Helm plugin of `pluginManagement` (`gradle-plugin-helm-repository:0.2.24-g9f69211aad`);
`e-contract.be` the `commons-eid-*:1.2.0` jars; `repo.ehealth.fgov.be` `etee-crypto-lib-2.3.0.jar`. The
`-Dmaven.repo.local` is what makes such a measurement honest: `mavenLocal()` comes first in `settings.gradle.kts` and
`~/.m2/repository` is populated. **Not covered**: `compileTestKotlin`, `bootJar` and `dockerize` were not run from an
empty cache, so what only those tasks pull is not proven yet.

The project version is `gitVersion ?: "0.0.1-SNAPSHOT"`, where `gitVersion` is a Gradle property the CI passes
(`-PgitVersion=…`); the old `git-version` plugin and its `fatal: not a git repository` noise are gone.

When no `-PgitVersion` is passed, `build.gradle.kts` computes it itself: `0.3.<commits since the 0.3.0 tag>-<sha10>`,
plus `-dirty` if the tree has uncommitted changes. Measured on the image that is in service:
`git rev-list --count 0.3.0..cf7cb2d7b` = **863** and `git rev-parse cf7cb2d7b | cut -c1-10` = **cf7cb2d7b9**, hence
`0.3.863-cf7cb2d7b9`. `n` counts **all** merged history, upstream included, so it dates a build but names nobody's
work; **only the `<sha10>` designates code**, and a `-dirty` tag must never be deployed.

**How the image in service was produced and how it reached its host** — the only deployment chain the connector has.
The local half is measured (02/09/2026, this repo, arm64 Mac):

| step | what happened |
|---|---|
| build | `./gradlew dockerize` with a clean tree, so no `-PgitVersion` and no `-dirty` — `bootJar` wrote `build/libs/freehealth-connector-0.3.863-cf7cb2d7b9.jar` (247 573 578 B) at **21:46**, and `docker build` on this repo's own `Dockerfile` tagged the image the same minute (`Created=2026-09-02T19:46:59Z`) |
| image | `eclipse-temurin:21-jre`, **arm64 native**, 588 MB, `COPY <jar> /app/fhc.jar`, `VOLUME [/opt/ehealth,/tmp]`, shell entrypoint `sh -c exec java $JAVA_OPTS -jar /app/fhc.jar` — the shell is what lets the CIN licence and `package.name` travel through `JAVA_OPTS` |
| transport to the local host | **none**. `docker image inspect … --format '{{.RepoDigests}}'` is **empty**, which is only true of an image that was neither pushed nor pulled: `docker.taktik.be/icure/…` is a tag string here, not a registry it transited. The Docker daemon that built it is the one that runs it |
| run | not `docker run`, but Compose — `docker compose -f deploy/fhc/docker-compose.yml up -d` from the **kine-data** repo (the container's own labels name that file). The container in service was created **07/09/2026 13:17** from the 02/09 image, `restart: unless-stopped`, published on `127.0.0.1:8090` only, with `fhc-ehealth` and `fhc-tmp` as external named volumes |

`dockerPush` exists and has never been used: **no image of this fork has ever transited a registry.**

**The production chain is established — 07/09/2026, by Stéphane, and it is a cross-build.** The workstation
is arm64 and the host is amd64, so the image `dockerize` builds natively here **would not start there**, and
nothing in the tag would say so. The chain that runs is: `./gradlew dockerize -x test` (the workstation's own
arm64 image), then `docker buildx build --platform linux/amd64 … --output type=docker,dest=fhc-<tag>-amd64.tar`
— an explicit tar, **not** `--load`, which would overwrite the arm64 image under the same tag — then `scp` into
`~sys_kinedesk/` on the host, `docker load`, `docker compose up -d`, and two controls: the md5 of the jar the
JVM actually opened (`/proc/1/fd/*`) against the md5 of the jar built here, and `/actuator/health`. The tar is
removed afterwards. **The deployed tag is not recorded here**: it is the `image:` line of kine-data's
`deploy/fhc/docker-compose.yml`, whose comment block logs every bump with its jar md5. A sha quoted there before
07/09/2026 (e.g. `c75b7bc271`, the old 897) may no longer resolve — history was rewritten to remove real
identifiers from fixtures; that comment maps old numbers to current shas.

The whole thing is scripted in the kine-data repository, `deploy/release-image.sh`, in two halves —
`poste` (build, cross-build, save, copy) and `hote` (load, up, controls, cleanup) — because `docker` is
absent from the SSH jail and root plays the second half. Read that script rather than retyping the commands:
it carries the four traps that were paid for once (the session `DOCKER_CONFIG` must keep `currentContext`;
`--output` and not `--load`; the default `docker` driver refuses that export, hence a `docker-container`
builder; gzip buys 0.6 % and is not worth a step).

API docs are served by **springdoc** (OpenAPI 3): UI at `/swagger-ui.html`, descriptor at `/v3/api-docs`. SpringFox and
its `/api/index.html` / `/v2/api-docs` are gone. `WHATSNEW.md`, upstream's API changelog (one entry per merged PR),
still points at `/api/index.html`; it is left as upstream writes it, to keep merging it conflict-free.

### What the Spring Boot 3.5 / Java 21 migration cost (upstream branch `spring-boot-3.5.5-virtual-threads`)

**On 02/10/2026 upstream renamed that branch `main` and made it its default branch.** Sync from
**`upstream/main`** (merged up to `3fb2b58ac`, 02/12/2026) — **and still watch `upstream/master`**: it was
thought dead since 24/09, yet PR #120 landed there on 05/10/2026 and not on `main`, PR #123 again on
13/10 before upstream carried it over (#124), and PR #137 (MS-15755) on `master` only; `master` merged up to
`5dac30bc8`, 02/12/2026. A commit from that branch is `javax`, so a clean merge of it is not a compiling one.

The migration merged upstream's branch, which had forked **before** the current master and was five months stale: it
was missing PR #104 (eAttest kiné), the record 52 EID / zone 17 work and MS-15407. Merging it *into* our master
(which already had all of those) kept our side and replayed the branch's mechanical transforms on top. Read
`MIGRATION_TO_SPRING_3_5_5.md` for upstream's own account. What bit, and is worth remembering:

- **`javax` → `jakarta` is not a global rename.** JAXP stayed `javax` (see the conventions section). The eAgreement v2
  JAXB wrappers, the whole `mediprimaUma` package and a handful of Kotlin services reached the merge without conflict
  and therefore without conversion — a clean merge is not a compiling merge.
- **`application.properties` gained a duplicate key.** The branch's Actuator block repeated
  `management.endpoint.health.show-details` with `never`. Properties are last-one-wins, so the uptime details silently
  vanished. `grep -vE '^\s*#|^\s*$' … | cut -d= -f1 | sort | uniq -d` catches that class of merge damage.
- **`LocalServerPort` moved** to `org.springframework.boot.test.web.server.LocalServerPort`.
- **Two response-contract regressions, both measured against the Spring Boot 2 container side by side, both
  fixed here** — they would have broken clients silently, not loudly:
  - A request sending **no `Accept` header** got `application/cbor` — a binary body where Spring Boot 2 sent
    `application/json;charset=utf-8`. `jackson-dataformat-cbor` and `-smile` are both on the classpath through
    an Elasticsearch transitive dependency; `WebMvcConfigurer.extendMessageConverters` dropped only Smile.
    Fixed by dropping CBOR too and setting `defaultContentType(APPLICATION_JSON)`.
  - **`java.util.Date` rendered as an ISO string** instead of epoch millis, Spring Boot 3 having flipped that
    default. Visible on `ExceptionDto.timestamp`, and the same rule governs `MemberDataListDto.date`,
    `MemberDataAckDto.date` and `EAgreementList.date` — the async MDA and eAgreement channels. Restored with
    `spring.jackson.serialization.write-dates-as-timestamps=true`. The Joda serializers
    (`yyyyMMdd` / `yyyyMMddHHmmss` numbers) are explicit in `MapperConfiguration` and were never at risk.
- Not a migration regression, identical on both versions: a missing mandatory query parameter answered **500**,
  not 400 (`Required request parameter 'hcpNihii' … is not present`). **Fixed since `141d441a2`** — see
  *Status codes* in the conventions section.
- **The riskiest change is not covered by any offline test.** The branch's last three commits replace `SOAPConnection`
  with `java.net.http.HttpClient` (to avoid pinning virtual threads) — i.e. the SOAP transport itself — and they
  postdate the test baseline `MIGRATION_TO_SPRING_3_5_5.md` reports. Only a real acceptance call exercises it, sealing
  and timestamping included. The earlier SAAJ 3.0.4 upgrade already broke that path once with `WRONG_DOCUMENT_ERR`.
  **It was exercised, and it holds** — smokes run 31/08/2026 against acceptance from the container, with the CIN
  licence and `-Dpackage.name=Kine-Desk`, on the acceptance test certificate (token: NIHII `99007334527`,
  physiotherapist — a `99…` platform test number, not a practitioner's; the bearer's SSIN is deliberately
  not written here):

  | call | result |
  |---|---|
  | `POST /sts/keystore` → `GET /sts/token/physiotherapist?ssin=…` | 200, full SAML assertion (WS-Trust, sealing) |
  | `GET /ab/hcp/nihii/…` | 200, real identity, `PHYSIOTHERAPIST`, eHealthBox address |
  | `GET /ehboxV3` | 200, real box summary |
  | **`POST /mda/{ssin}`** (insurability facet) | **200, insurer assertions** (`urn:be:cin:io:500`) — e2e encryption both ways |
  | `GET /efact/{nihii}/fr` | 200 `[]`, empty mailbox as expected |
  | `POST /eagreement/consultList` | `SOA-01002` — expected, and **no `SOA-03004`**: the v2 message is still conformant |
  | `POST /eagreement/askAgreement` | `INVALID_DETAIL_REQUEST: processing` — MyCareNet decrypted and processed it, then refused invented FHIR content; the operation itself is authorised |
  | **`POST /eattestv3/send/{ssin}/verbose`** | **200, signed acknowledgement**, XAdES seal of ~9.5 kB, error uid 51 / code 156 on the author NIHII — the known test-certificate limitation, not a transport failure. The full entry (`uid`, `path`, `value`) already came back on image `0.3.803-ef12354464`, 26/08/2026, i.e. **before** the error-rendering batch — see the eAttest paragraph below |

  So KMEHR building, eTEE encryption, XAdES sealing, timestamping and the MyCareNet round trip all work under Java 21
  with the new transport. Two request-shape traps met on the way, unchanged by the migration: MDA needs **`hcpSsin`**
  (without it MyCareNet answers `INCORRECT_INSS_PHYSIOTHERAPIST_SAML` naming an empty SSIN), and
  `askAgreement` dereferenced `prescription1!!`, so a `prescription1` attachment was mandatory despite the signature
  saying the body is optional — a bare `NullPointerException`. Fixed in `00a0294f5`: without a prescription the
  Bundle carries no ServiceRequest and no `Claim.referral` (CIN step 6.1.1, `EagreementAskWithoutPrescriptionOfflineTest`).

## Tests are live integration tests

Nearly every `*ControllerTest` boots the whole application (`@SpringBootTest(webEnvironment = RANDOM_PORT)`), uploads a
real PKCS#12 keystore and calls the **eHealth acceptance platform** over the network. They are not unit tests.

Prerequisites, none of which are in the repo (all gitignored):

- `src/test/resources/test.properties` — copy `test.template.properties` and fill in the SSIN / NIHII / password /
  name / CBE / IBAN of each test certificate. `EhealthTest` injects ~7 keystore slots (`keystore1..6`, `vaccinet`);
  a test referencing a slot you did not fill will fail on `@Value` resolution.
- Acceptance keystores named `<ssin>.acc-p12` (or `<nihii>.acc-p12` for medical houses / guard posts) in
  `src/test/resources/org/taktik/freehealth/middleware/`.
- MyCareNet license credentials (`mycarenet.license.username` / `.password`) in the technical properties file.

Consequence: **red tests do not imply a regression.** Compare against a baseline before concluding — that is what
`scripts/parse-test-results.sh` is for: run `./gradlew test --continue`, then the script parses
`build/test-results/test/*.xml` into a sorted `PASS/FAIL/ERROR/SKIP` list per branch for diffing.

The genuinely offline tests — measured, not assumed:

| test | tests | needs |
|---|---|---|
| `AddressbookControllerOfflineTest` | 5 | nothing; boots the app, hits `/ab/search/hcp` and `/v3/api-docs` |
| `AddressbookServiceImplTest` | 4 | nothing (Mockito); upstream's, MS-15755 — `/ab/search/org` identifier type |
| `EfactFlatcoreOfflineTest` | 17 | nothing; renders the 920000 flat file |
| `Record52AgreementNumberTest` | 20 | nothing; pure ET 52 zone rules |
| `ValidatorTest` | 3 | nothing |
| `EagreementServiceUtilsTest` | 19 | nothing (measured without `test.properties`, 01/12/2026) |

Beyond those, every `*OfflineTest`, every `Record*Test`, `Segment300SenderRequiredTest`, `ErrorLocationPathTest`,
`ErrorCatalogueReachabilityTest` and `ObservedErrorLocationsTest` run with no network and no certificate:
**33 suites, 206 tests, all green** on 03/11/2026 (one `./gradlew test --tests '*.<Name>' …` per suite, ~45 s).
**Remeasured 02/12/2026 on `9b331c045`**: 49 suites (the offline ones added since, plus `AddressbookServiceImplTest`),
**319 tests, 0 failure, 0 error, 2 skipped**, in one `cleanTest test --continue` run (18 s). Both skips were JUnit
assumptions on a missing official XSD, read from the kine-data repository: `EagreementGetConformityOfflineTest`
needs `GenericAsync.xsd` v1.5 (`new-docs/Sharepoint/eAgreementV2/Level 2/NIPPIN HV - genericAsync V1.5/`, its old
`docs/officiel/cin/eAgreementV2/` default no longer existed), `EagreementV1BridgeOfflineTest` needs
`mycarenet-agreement-protocol-1_1.xsd` (`docs/ehealth/eAgreement/MyCareNet-eAgreement_v1_1/…`). Both now default to
those paths (03/12/2026): on this workstation **0 skipped** (15/15 and 3/3); elsewhere they still skip. Override with
`EAGREEMENT_V1_XSD` (env) and `-Dcin.genericasync.xsd` — the latter through `JAVA_TOOL_OPTIONS`, Gradle not
forwarding its own `-D` to the test JVM.
From zsh, build the `--tests` list as an array — a space-joined string reaches Gradle as one task name.

Those two Addressbook/Efact suites are the quickest way to check the app still boots (~20 s together). Two traps:

- **`InferPrescTypeTest` and `CreatePrescriptionTest` are not offline**, despite living next to the others: their
  `@Before` calls `stsService.uploadKeystore(…"$ssin.acc-p12"…)` and then `requestToken`, so they need a real
  acceptance certificate and the network. Without `test.properties` they fail even earlier, on
  `FileNotFoundException: class path resource [test.properties]` while the Spring context loads — an error that names
  neither the certificate nor the test.
- **`EagreementServiceUtilsTest` had 3 permanently red tests**: `getInsurance`, `getParameter`, `getServiceRequest`.
  They contradicted the code they test — `getInsurance` fills `preAuthRef` only `if (requestType != ASK)` while the
  test passed `ASK` and asserted the value was there. Upstream's stale tests, not a regression; fixed by upstream's
  `97567bc36`. Expect 19/19 (measured 01/12/2026).

## Architecture

Three stacked layers, all under `src/main`:

**1. `org.taktik.freehealth.middleware` (Kotlin) — the REST middleware.**
One trio per eHealth domain: `web/controllers/XxxController.kt` → `service/XxxService.kt` (interface) →
`service/impl/XxxServiceImpl.kt`. Controllers are thin: they read the auth headers, delegate, and let
`web/ExceptionHandlers.kt` map exceptions to status codes (`TechnicalConnectorException` → its own category status,
missing keystore/token → 401, `SOAPFaultException` → 502). Route prefixes: `/sts`, `/recipe`, `/hub`, `/ehbox`,
`/ehboxV3`, `/efact`, `/eattest`, `/eattestv2`, `/eattestv3`, `/chap4`, `/mda`, `/mediprima`, `/mediprimaUma`,
`/eagreement`, `/genins`, `/tarif`, `/therlink`, `/gmd`, `/consultrn`, `/rnconsult`, `/consent`, `/vaccinnet`,
`/daas`, `/mhm`, `/ab`, `/apb`, `/crypto`, `/schematron`, `/rsw/fhir`, `/admin`.

**2. `org.taktik.connector` (mostly Java) — the connector itself, forked from the official eHealth connector.**
`technical/` = the plumbing every domain shares: `service/sts` (WS-Trust SAML), `service/etee` (end-to-end
encryption), `service/kgss`, `service/keydepot` (ETK), `service/seals`, `service/timestamp`, `service/sso`,
`ws/` (`GenericWsSender`), `config/` (`ConfigFactory`), `beid/`.
`business/` = one package per domain (`recipe`, `hubv3`, `chapterIV`, `mycarenet`, `genericasync`, `dmg`,
`consultrn`, `vaccinnet`, …), each exposing a `ServiceFactory` that builds the port for a given SOAP action.

**3. `be.*` (Java, ~8000 files) — generated JAXB bindings** for the eHealth/KMEHR/CIN XSDs, plus `be.apb.gfddpp`
(pharmacy/medication-scheme code). Treat these as generated artifacts: don't hand-edit or refactor them.

The typical call chain, e.g. sending an attestation:

```
EattestV3Controller → EattestV3ServiceImpl (Kotlin: builds the KMEHR/JAXB request, encrypts, signs)
  → org.taktik.connector.business.eattest.impl.EattestServiceImpl
    → business ServiceFactory.getAttestPort(samlToken, soapAction)
      → technical ws.ServiceFactory.getGenericWsSender().send(...)  → XmlResponse.asObject(...)
```

### Authentication and session state

There is no user database in the request path. Clients:

1. `POST /sts/keystore` with a PKCS#12 file → returns a `keystoreId` UUID. The keystore bytes live only in the
   Hazelcast `KEYSTORES` map (18 h TTL), never on disk.
2. `GET /sts/token/{quality}?ssin=…` with headers `X-FHC-keystoreId` + `X-FHC-passPhrase` → obtains a SAML token from
   the eHealth STS, cached in the `TOKENS` map (12 h TTL) → returns a `tokenId`.
3. Every business call carries `X-FHC-keystoreId`, `X-FHC-tokenId`, `X-FHC-passPhrase`.

`STSServiceImpl` also keeps a local Guava cache of decrypted `KeyStore` objects keyed by `(keystoreId, passPhrase)`.
Hazelcast maps (`HazelcastConfiguration.kt`) also cache ETKs and KGSS keys. Spring Security
(`SecurityConfig.kt`) currently permits all paths — the real access control is possession of a valid keystore.

`RemoteKeystoreService` / `pkcs11/` support signing with a keystore that stays on the client side (eID / remote
PKCS#11) instead of being uploaded.

### Environment configuration (acceptance vs production)

The connector's own configuration is *not* Spring configuration. `ConfigFactory` loads a classpath properties file,
default `/acpt/org.taktik.connector.technical.properties`, overridable with the system property
`org.taktik.connector.technical.config.location` (e.g. `-Dorg.taktik.connector.technical.config.location=/prod/org.taktik.connector.technical.properties`).
`src/main/resources/acpt/` and `prod/` each hold that file plus the trust stores. `STSService.isAcceptance()` simply
tests whether `endpoint.sts` contains `-acpt`.

`acpt/org.taktik.connector.technical.properties` is **tracked** (inherited from upstream, so its `.gitignore` entry
does nothing) and carries upstream's placeholder `mycarenet.license.username=phytaktik` — not a real licence;
`*.template.properties` sits next to it. The real credentials travel as `-D` (see the licence section), never here.

`MiddlewareApplication.main` creates `/opt/ehealth/{acpt,prod}/` at startup and extracts the truststores there
(`KEYSTORE_DIR=/opt/ehealth/`), so that path must be writable before the first run. On macOS `/opt` is root-owned, so
running the jar directly dies with `FileNotFoundException: /opt/ehealth/acpt/caCertificateKeystore.jks` unless you
`sudo mkdir -p /opt/ehealth && sudo chown $(whoami) /opt/ehealth`. To avoid that, run the Docker image with named
volumes instead:

```bash
docker volume create fhc-ehealth && docker volume create fhc-tmp
docker run -d --name fhc -p 8090:8090 -v fhc-ehealth:/opt/ehealth -v fhc-tmp:/tmp \
  docker.taktik.be/icure/freehealth-connector:<version>
```

`fhc-tmp` matters: the connector caches the BCP endpoint list and TSL state in `/tmp`
(`…bcp.EndpointUpdater.xml`, `…tsl.TrustStoreUpdater.properties`), and the Dockerfile otherwise mounts an anonymous
volume there that is discarded on every run. With it persisted, the second startup no longer logs
`Unable to load endpoints`. It boots in **~7.5 s** and `/actuator/health` returns `{"status":"UP"}` with, for each
indicator, a `details` block: `uptime` (`UptimeHealthIndicator` — JVM uptime, human readable and in millis, plus the
start time), `diskSpace`, `hazelcast`, `ssl` and `ping`. That nesting comes from
`management.endpoint.health.show-details=always`; drop the property and the answer collapses back to the bare status.
`management.endpoints.web.exposure.include=health` restricts the web-exposed actuators to that one endpoint.
`/actuator/**` is `permitAll`, so those details are unauthenticated.

Spring-side config is `src/main/resources/application.properties` (port 8090, `spring.application.name=fhc`) plus
`icure.hazelcast.*` and CouchDB properties for the admin/login side.

### Sentry

`sentry/SentryConfiguration.kt` starts the plain `io.sentry:sentry` SDK (**not** the Spring Boot starter, which
would ship the request) when `SENTRY_DSN` is set, and logs `Sentry disabled: no SENTRY_DSN` otherwise; the DSN
lives in kine-data's `deploy/fhc/.env` (`FHC_SENTRY_DSN`), never in this public repo. Events go to
`fisco/kinedesk-satellite` (DE region), tagged `component=fhc`. `ExceptionHandlers` reports **5xx** only — 4xx
and 401 stay out, request-binding failures included now that they answer their own 4xx — tagged with the route **template** (`/mda/{ssin}`), method and status.
**One capture sits outside `ExceptionHandlers`**: since upstream PR #120 an async MDA or eAgreement message that
cannot be decoded no longer fails the call — it comes back as one entry carrying `genericErrors` =
`DECODING_ERROR` among the readable ones, HTTP 200 — so `SentryReporter.asyncDecodingFailure` reports it from the
two `catch` blocks, tagged `channel` (`mda-async` / `eagreement-async`) and `stage` (the decoding step that
failed). That entry still carries its `reference`: **a client that confirms everything it receives acknowledges
the unreadable message and loses it.**
`SentryScrubber` drops request, user, breadcrumbs and extras, and rewrites every exception message in the cause
chain: quoted segments → `'[value]'` (XSD validation quotes the offending value), UUIDs → `[uuid]`, formatted SSIN
and any run of 8+ digits → `[digits]`. The SDK's default uncaught-exception handler also reports, through the same
scrubber. Environment is derived from
`endpoint.sts` (`-acpt` → `acceptance`) — i.e. from the platform FHC talks to, not the host it runs on, so set
`SENTRY_ENVIRONMENT` explicitly per host. `SentryReportingOfflineTest` pins all
of it. No tracing: transaction names would come from URIs.

### New Relic logs and `X-Request-Id`

`newrelic/NewRelicLogAppender.kt`, declared in `logback.xml`, ships **INFO and above** to New Relic's Log API when
`NEW_RELIC_LICENSE_KEY` is set, and is inert otherwise (the key lives in kine-data's `deploy/fhc/.env`, never here).
The region follows the key (`eu…` → `log-api.eu.newrelic.com`), `NEW_RELIC_LOG_ENDPOINT` overrides it. Each line
carries `service.name=fhc` and `environment` = `NEW_RELIC_ENVIRONMENT`, else `SENTRY_ENVIRONMENT` — set it per
host (`dev` / `production`): other sources (kine-data's PHP, the apps) are meant to share the account under their
own `service.name`. **Not the New Relic Java agent**: it names transactions after URIs, and `/mda/{ssin}` puts the
SSIN in the path.

Message and stack trace go through `SentryScrubber`; no argument, and of the MDC only `request.id`. That scrubber
was written for exception text — it misses a name in a KMEHR element — so a statement that prints a request or a
response belongs at **DEBUG**: the eAttest `Request is:` lines, MHM, RnConsult, the STS `SAMLResponse` and the
Recipe XML were lowered for that. Keep it so when adding logs. The queue is bounded and drops rather than
blocks; `stop()` lets the worker drain instead of interrupting the POST in flight (`NewRelicLogAppenderOfflineTest`).

`web/RequestIdFilter.kt` reads `X-Request-Id`, echoes it on the response and puts it in the MDC; an absent value,
or one that could carry an identifier (anything `SentryScrubber` would alter, beyond a UUID), is replaced by a
fresh UUID. Search `request.id:<id>` in New Relic to get every line of one call (`RequestIdFilterOfflineTest`).

### MyCareNet / CIN licence

Every MyCareNet domain needs a CIN licence (a username + password pair). Services resolve it in this order
(`Chapter4ServiceImpl.kt:190`, same shape in Dmg / Tarification / Eattest / Mhm):

```kotlin
username = principal?.mcnLicense ?: config.getProperty("mycarenet.license.username")
```

and `config.getProperty` goes through `SystemOverridenProperties`, which reads `System.getProperty(key)` **before** the
file. So: authenticated user › `-D` system property › properties file.

1. **`-D` at runtime** (best for secrets, nothing on disk):
   `-Dmycarenet.license.username=… -Dmycarenet.license.password=…`. In Docker, pass them through `-e JAVA_OPTS="…"`,
   since the entrypoint runs `exec java $JAVA_OPTS … -jar`.
2. **The properties file**, line 238 of `{acpt,prod}/org.taktik.connector.technical.properties`. **Do not put the
   licence here**: this file is *tracked* in the upstream repo (the `.gitignore` entry only covers files git does not
   already follow), so a real licence would be published on the next push. Use option 1 instead. All the derived keys
   (`chapterIV.`, `dmg.`, `genins.`, `mcn.tarification.`, `genericasync.*`) already interpolate
   `${mycarenet.license.*}`, so one pair covers every domain. Note these files live in `src/main/resources`, so the
   licence is **baked into the jar at build time** — change it and you must rebuild the jar *and* the image.
   **Both `acpt/` and `prod/…properties` are tracked and public**, so never put a real password in either.
3. **Tests**: `src/test/resources/org/taktik/freehealth/middleware/mycarenet.license` holds the *password only*, as raw
   text, read by `EattestV2/V3ControllerTest` into the `mycarenet.license.password` system property. Write it with no
   trailing newline (`printf '%s' …`): `readText()` does not trim, and only the `McnConfigUtil` path trims later.
4. **Per user** (multi-tenant): `User.mcnLicense` / `mcnPassword` / `mcnPackageName`, from a CouchDB document, or from
   `freehealth.authentication.mcn-license` / `.mcn-password` for the single configured user.

The CIN ties the licence to a registered package name — `package.name=Freehealth-Connector` / `package.id=fhc`
(line 236). A mismatch gets calls rejected even with valid credentials.

**A forgotten licence is visible at boot.** `CinLicenceHealthIndicator` logs a WARN at startup
(`CIN licence missing…`, `package.name is still the connector's default…`) and reports
`cinLicence.details` in `/actuator/health`: `licence` = `configured|missing`, `packageName` = `custom|default`.
The status stays **UP** (the licence may come from the user) and no value is reported, the endpoint being
unauthenticated. It reads `ConfigValidator.getProperty(key)` — **never the two-argument form**, whose default is
resolved as another key: `getProperty(k, "")` throws `key can't be empty` on an absent key. `apb.license.*` and `ftm.license.*` (pharmacy,
`prod` only) are separate licences and are **not** used in this deployment.

### Calling eAttest v3 (verified against acceptance)

The full chain works: `POST /sts/keystore` → `GET /sts/token/physiotherapist` → `POST /eattestv3/send/{patientSsin}/verbose`.
Hard-won details:

- The token's SAML attributes already carry the practitioner's identity — `nihii:physiotherapist:nihii11`, `givenname`,
  `surname`. Read them instead of asking the user for the NIHII.
- The `date` **query parameter** is `yyyyMMddHHmmss` (14 digits), unlike `date` inside each `Eattest.EattestCode`,
  which is `yyyyMMdd`. Passing 8 digits fails with `Value 0 for monthOfYear must be in the range [1,12]`.
- **eAttest v3 dates are Belgian wall-clock time (13/11/2026, `EattestV3Clock`).** kine-data sends `date` and
  `inputReference` as the same Belgian `yyyyMMddHHmmss`; `now` (fallback `refDateTime`, `Routing/ReferenceDate`)
  is read on the `Europe/Brussels` clock, not the JVM's UTC one — measured: a send at 00:09 Belgian time went out
  with `request/date` on the previous day (CE 191), and a Belgian `date` against a UTC `ReferenceDate` is CE 155
  (`BE-KERR-EAT3-ALL v03r04`, cases 12-14). The fields are carried **floating, in a UTC-zoned DateTime**:
  `XmlTimeNoTzAdapter` prints no offset only for UTC, so a Brussels-zoned DateTime would turn `<time>` into
  `00:09:00+01:00`. Local to eAttest v3; no `-Duser.timezone`. `EattestV3ClockOfflineTest`.
- **`Routing/ReferenceDate` of a send follows `request/date` (13/11/2026,
  `EattestV3Clock.routingReferenceDate`).** It is `refDateTime`, i.e. the `date` parameter when supplied, Belgian
  `now` otherwise. A duplicate keeps the first attempt's `date`; read on the clock, `ReferenceDate` put a duplicate
  that crosses midnight on another day than `request/date` (CE 155, `cross check eAttest v3.docx`). This avoids the
  155, not the 191. Side effect on a normal send with `date`: `ReferenceDate` is the first attempt's stamp (seconds
  earlier) rather than the call's clock. Cancellation sets no `ReferenceDate` and is unchanged.
  The bullet below predates `inputReference` (DUP1, 02/09/2026) and is kept as written.
- **Prefer omitting `date` entirely.** The KMEHR `request/id` is `<nihii>.<refDateTime>` where
  `refDateTime = dateTime(date) ?: now` (`EattestV3ServiceImpl.kt:654`), while `CommonInput.inputReference` is always
  `now` on the server clock (`InputReference()`). Supplying a `date` from another clock/timezone desynchronises them and
  MyCareNet answers `/SendTransactionRequest/request/id — La valeur de l'identification de la requête est incohérente
  avec celle du Web Service`.
- A 500 `Error while executing web service call` with `Activating switch mechanism` in the logs hides the real cause:
  the eHealth ESB returned a `SOA-01001/01002/02001/02002` fault, the connector failed over to the BCP endpoint
  (`pilot.mycarenet.be`), which is inactive and answers 404, and only that 404 surfaces.
  **Disable the failover to see the actual fault** — it is worth doing routinely in development:
  `-Dbe.ehealth.technicalconnector.handler.message.level.retry.activated=false` turns the opaque 500 into e.g.
  `502 — SOA-02001: Service is not available. Please contact service desk.` (platform outage, nothing to fix locally).
  Raising log levels does not help: the SOAP body is not logged even at DEBUG.

**The amount charged to the patient is `codes[].patientPaid`** (`97baff51d`, a `BigDecimal`: send it as a string,
`"23.63"`). It is written as the CGD's `patientpaid` item, and the CGA's is their sum — never a figure of its own,
since CE 264 rejects any gap. Absent, the connector writes what it always did, `reimbursement + reglementarySupplement`
rounded to the cent, which is why kine-data used to carry the patient's amount in `reimbursement`. A negative or
sub-cent amount is a 400 before the request is built. **kine-data sends both** (`2af02305`): images older than
`97baff51d` ignore `patientPaid`, so `reimbursement` must keep the amount until `deploy/fhc/docker-compose.yml`
pins one that has it — zeroing it earlier writes `patientpaid = 0.00` into a signed attestation.

**Reading an eAttest error.** The catalogue entries carry the CIN message, the `uid`, `locFr` and a readable
`path` (`/SendTransactionRequest/kmehrmessage/folder/transaction[cga]/author/hcparty/id`), plus `value`, the
offending node **of your own request** — an SSIN, a NIHII, a date, so don't show it to the practitioner
unintentionally. An error absent from the 183 entries keeps the insurer's own `description` (`234f6e302`).
`EattestV3ErrorRenderingOfflineTest` measures the rendering offline, and `f770a0e42` / `08a5771b6` stopped it
handing back the shared catalogue entry itself.

**A reply that decrypts to nothing is a named 502, `EMPTY_BUSINESS_CONTENT`** (send and cancel). On acceptance,
12-13/11/2026, OA 900 answered nine sends with a sealed reply whose `BusinessContent` was empty, and the very same
requests, sent again, got readable CE 267 / 274 refusals: it stood for a refusal the insurer did not render, nothing
was recorded. It used to be a bare 500 `Unable to (un)marchall class … Premature end of file` (Sentry
KINEDESK-SATELLITE-H). `EmptyBusinessContentException` carries `mycarenetConversation` (both envelopes, the
`transactionRequest`, and as `transactionResponse` what the reply decrypted to) and the message names `inputReference`
/ `nipReference`. **The message keeps both old phrases on purpose**: kine-data's `FhcFault::EMPTY_REPLY_MARKERS`
matches them; drop them once it matches the code (`EmptyBusinessContentOfflineTest`).

**A reply that is there but cannot be read is a named 502, `UNREADABLE_REPLY`** (lot FHC-CLAIR, 17/11/2026): the send
detail does not unseal (`UnsealConnectorException`), or JAXB fails on a non-empty content (`MarshallingException`, send
and cancel). `UnreadableReplyException` carries the conversation like the empty case; its message starts with the code
and **never quotes its cause** — a truncated XML may say `Premature end of file`, which kine-data reads as an empty
reply. kine-data's `FhcFault` classes the code as an unknown outcome, never as a proof of no send.

**A send reply whose detail is in clear is read as is** (same lot). HR-Rail (OA 900, acceptance, 14/11/2026) showed a
CE 267 with the `SendTransactionResponse` in the `Detail`, no `ContentEncryption`, no XAdES — where the CIN workbook
wants it sealed. ⚠️ That piece is a CIN GenSync envelope (`urn:be:cin:nip:sync:generic`, KMEHR as XML children of
`Detail`), not what this connector receives: `EattestV3HrRailPieceShapeOfflineTest` reads it as no `return`, or as an
empty `Detail`. This path covers a cleartext detail **encoded in base64**, never observed; it does not explain the
loss of that 267, which stays open until a 502 conversation is read. `EattestV3SendReplyReader.isCleartext` decides on the bytes, before any unseal: no
`contentEncryption` attribute **and** a root element `{…/messageservices/protocol/v1}SendTransactionResponse`
(hardened StAX). The signature is then the envelope's `Xades-T`, verified as `cancelAttest` does
(`SIGNATURE_NOT_PRESENT` when absent). Never "try unseal, catch, read as XML". Measured offline only
(`EattestV3SendReplyReaderOfflineTest`, `EattestV3ErrorRenderingOfflineTest.aRefusalAnsweredInClearReachesTheCallerAsARefusal`),
on a piece that is probably a decoded, pretty-printed view and was compacted for the test: no real cleartext reply
has crossed this code yet.

**The catalogue's source is `BE-KERR-EAT3-ALL … v03r04.xlsx`** (CIN, 225 rows, with an XPath column), on disk under
`~/Desktop/Kine-Desk/eAttestV3 & Cancellation/level 3/`. `1ea369d2d` took from it the CE it lacked — 230-232,
246-247, 264-283 — among which the physiotherapist's rejections: CE 267-271, 274, 279 on the decision reference,
`…/item[decisionreference]/content/id[OAreferencesystemname]` (`nodeDescr` writes an id carrying an `SL` as
`id[SL]`), and CE 280-282 on the prescription. CE 239-241, 244, 245 are ours and absent from v03r04; they stay.
v03r04 writes a missing element as a **`[not(…)]` predicate on the last step**, not a `not(…)` step:
`ErrorLocationPath.namesAMissingElement` covers both, so `value` stays empty — it used to carry the whole
transaction's text.

**On the one kmehr `url` MyCareNet is observed to send, none of that resolution runs — and it never did.**
`connector-packaging-*-5.1.0-java/config/kmehrcommons/examples/kmehrResponseWithError.xml` publishes the only
kmehr acknowledgement location there is — a **Chapter IV** one, error 141 — and two measured facts follow
(`ObservedErrorLocationsTest`):

- MyCareNet writes it **already namespace-agnostic** — `*[local-name()='x' and namespace-uri()='y']`, with
  sub-predicates pinning `id`/`cd` values — so `ErrorLocationPath.namespaceAgnostic` is a **no-op** on it.
  The rewrite neither helps nor harms here; it is MDA's `*:name` form that needed it.
- It carries **101 operators**, one over the JDK's `jdk.xml.xpathExprOpLimit` default of 100.
  `XPathFactory.newInstance()` — what nine of the ten domains get, Saxon-HE declaring no service file —
  refuses it with `JAXP0801002`, before the resolution work and after. **Saxon compiles the same string** and
  resolves it to the author's `id`, exactly what error 141 designates; only `MemberDataServiceImpl`
  instantiates Saxon explicitly.

So on **that** location the blocker was never the namespaces, and `dd28eb602`/`c6ea7e740`'s framing of it was
wrong. What a caller gets for it today is Chapter4's **code-only bypass**: the compile throws, `base` stays
null, and the filter returns every entry carrying that code — one, for code 141, so the answer looks right by
accident. Only Chapter4 and Dmg have that bypass.

**The eAttest url is now observed, and it resolves.** Captured from
`mycarenetConversation.transactionResponse` on scenario 8 of the CIN physiotherapist procedure — 26/08/2026
and again 07/09/2026, identical — the `kmehr:url` of error 156 is:

```
*[local-name() = 'SendTransactionRequest']/*[local-name() = 'kmehrmessage']/*[local-name() = 'folder']
 /*[local-name() = 'transaction'][*[local-name() = 'cd'][.="cga"]]
 /*[local-name() = 'author']/*[local-name() = 'hcparty']/*[local-name() = 'id'][@S="ID-HCPARTY"]
```

Namespace-agnostic on arrival, like the Chapter IV one — but pinning **no** `namespace-uri()`, so it stays far
under the operator cap and `XPathFactory.newInstance()` compiles it. It resolves to the author's `id`, and both
`ErrorLocationPath` steps are **no-ops** on it. So the tension `5cb8800f3` recorded is **closed by
observation**: on eAttest nothing was ever broken, and the namespace rewrite `dd28eb602` added is not what
makes this location work. `theUrlObservedOnAcceptanceResolvesToTheCatalogueEntry` and
`theRewritesAreNoOpsOnTheObservedUrl` hold the url and a committed synthetic request carrying the three real
namespaces (identifiers faked — a real capture carries a patient SSIN).

**The 07/09/2026 smoke is a measured non-regression of the whole batch.** Same request as 26/08, replayed
against acceptance from a container built on HEAD: HTTP 200, one error, and the error object identical
**field for field** to the archived one — `uid 51`, `code 156`,
`path=/SendTransactionRequest/kmehrmessage/folder/transaction[cga]/author/hcparty/id`,
`value=99007334527` — with no `unresolved location` / `uncompilable location` / `no entry for resolved path`
WARN in the container log, i.e. no fallback branch fired.

The Chapter IV location remains uncompilable under the JDK, and that is left alone: **Chapter IV is out of
active scope**. Raising the cap (`-Djdk.xml.xpathExprOpLimit`) or giving that domain Saxon would both work; if
it ever matters, note that Saxon is not the one-line switch it looks like — EattestV3, EattestV2, Eattest and
Mhm bind a `ns1` `NamespaceContext` and evaluate `ns1:cd[…]` inside their own `nodeDescr`, so the change drags
those along, in XPath 2.0, on domains that are in service.

What the audit **confirmed** rather than overturned: the official examples independently validate the
catalogue path corrections — `kmehrResponseWithError.xml` and `mha-request-detail.xml` show `request`,
`folder`, `author`, `transaction`, `item`, `agreementtype`, `cga`, `cgd` all lowercase and
`SendTransactionRequest/kmehrmessage` directly nested, which is what the nine catalogues were aligned on;
MDA's uid 5 location is observed **verbatim** in the packaging's synchronous scenario
(`careprovider-response-happy.xml`); `namespaceAgnostic` is measured idempotent on the real url; and the
`#text` / `@name` notations hold on both channels.

Still unobserved, and labelled as such: the `not(…)` step that `resolvableSteps` handles appears in no
published document, in neither packaging, and **not in the two observed eAttest captures** — it is
inferred from the catalogues' own `regex` column (`not.+Issuer`), which can only match a location
containing `not(`. Attribute-step locations, labelled the same way for one day, are
**observed** since 07/09/2026 — see the MDA section. Both fallback branches log the raw
location at WARN (`eattestv3: error … unresolved location` / `uncompilable location`) — read those to settle
what really arrives.

### Calling MDA (Member Data)

`GET /mda/{ssin}` requests four default facets (`MemberDataServiceImpl.kt:829`), including
`urn:be:cin:nippin:referencePharmacy` — which a physiotherapist is **not authorised to read**. The call then fails with
a SAML `AttributeQueryError` / `UNAUTHORIZED_FACET`. Use `POST /mda/{ssin}` instead and pass only the facets the
profession may read; for insurability that is:

```json
[{"id":"urn:be:cin:nippin:insurability",
  "dimensions":[{"id":"requestType","value":"information"},{"id":"contactType","value":"other"}]}]
```

This returns `Success` with the `patientData`, `period` (CT1/CT2, mutuality, registrationNumber) and `payment`
assertions. Verified against scenario 1 of the CIN test procedure.

Two traps when reading an MDA failure:

- **Facet ids must be the full URN.** `MemberDataServiceImpl.kt:829` is `facets ?: listOf(defaults)` — a client-supplied
  facet id goes into the `AttributeQuery` verbatim, with no prefixing. Sending `"insurability"` instead of
  `urn:be:cin:nippin:insurability` gets the whole query rejected.
- **Read `detailCode`, never `msgFr`** — on MDA, unlike eAttest above. The error text is rendered locally
  from `be/errors/MemberDataErrors.json`
  against the `detailCode` MyCareNet returned, and that catalogue is a translation of the CIN table, not the CIN's own
  words — upstream, uid 23 (`UNKNOWN_FACET`, *"A requested facet does not exist"*) carries a French message
  copy-pasted from uid 25 (`UNAUTHORIZED_FACET`), so an unknown facet reads as an access-rights refusal and the only
  tell is the article. That one entry is fixed here, but the same class of mistranslation may sit in the others.
  `MycarenetError` also carries `path` — the catalogue indexes nine entries per facet and per dimension, e.g.
  `/AttributeQuery/Extensions/Facet[urn:be:cin:nippin:insurability]/Dimension[requestType]` — and `value`, the
  offending node from your own request. Those name what the message never does.

**How much of this actually changed, measured form by form** on the four published locations, before the batch
(`68010d38f~`) and after. Three of the four are identical, which is the short answer to "does this move what a real
MDA call returns":

| published `Location` | before | after |
|---|---|---|
| `*:AttributeQuery/*:Subject/*:NameID` | uid 62, `value` = the SSIN | identical |
| …the same + `[@Format='urn:be:cin:nippin:member:ssin@mut']` | generic entry, `uid` null | identical (the predicate legitimately does not match an `ssin` query) |
| …the same, leading slash, trailing `text()` | **empty set — nothing at all** | one entry, resolved path `…/NameID/#text`, `value` = the SSIN |
| empty element | uid 75 | identical |

So the `*:name` form the CIN sends **did** resolve before: Saxon matches it against a non-namespace-aware DOM. What
did not resolve is an **unprefixed** location — `/AttributeQuery`, and the parent of a truncated `not(…)` step, which
is unprefixed by construction — because `isNamespaceAware = false` leaves `localName` null and every node answers only
to its prefixed `nodeName`. `c6ea7e740` says "no MDA location resolved, ever"; that is too wide, and this table is
what it should have said. Four consequences to know:

**The `Location` shapes are documented, not guessed** — `FR-EXEM-MEMD-ALL Données du membre Async - exemples de
réponses.pdf` (April 2021) publishes six examples carrying **four** distinct values, and they are the only observed
ones: `*:AttributeQuery/*:Subject/*:NameID`
(`UNKNOWN_NISS_ROUTING`), the same plus `[@Format='urn:be:cin:nippin:member:ssin@mut']` (`BO_INVALID_REGNBR`), the same
again with a leading slash and a trailing `text()` (`BO_UNKNOWN_REGNBR`), and an **empty** element for
`IOSM_EXCEPTION` / `BO_EXCEPTION` / `NO_FACET`. So the form is `*:name` — which is exactly what the rewrite handles,
the URN in the predicate surviving because it sits between quotes. `MemberDataErrorRenderingOfflineTest` runs all four.

- **A `Success` call is untouched.** It never enters the function without a `statusDetail`, and the `PartialAnswer`
  warning example in `FR-MPTI-MEMD-ALL … R9.pdf` p. 14 carries `DetailCode` / `DetailSource` / `Message` and **no
  `Location`**, which returns on `errorUrl?.let`. So uid 68 `MUTATION` and uid 96 `ONLY_FIVE_PERIODS_RETURNED` were
  not rendered before and are not rendered now. Should MyCareNet ever send one with a location, it will now come back
  as its real entry instead of the generic one — and `value` would then hold the **whole serialised
  `AttributeQuery`**, SSIN included (`:939`, `childNodes.length > 1`), which is a reason not to show `value` blindly.
- **An error whose resolved path matches no entry used to vanish.** The CIN puts `BO_INVALID_REGNBR` and
  `BO_UNKNOWN_REGNBR` at path `/`, which a rebuilt `base` never equals, and MDA was the one copy with no "nothing
  matched" branch, so the error returned an empty set. `f95492b2a` calls that a consequence of the resolution work;
  the table above shows it was **pre-existing** — the `text()` form already returned `[]` before the batch. MDA now
  falls back to one entry carrying the code, the `detailCode` and the resolved path, like the nine other copies, and
  logs `mda: error … no entry for resolved path` at WARN.
- **An uncompilable location no longer fails the whole call** (`6dadc3fc8`). None of the published forms raises,
  so this is uniformity: MDA was one of four copies with no try/catch, and there the exception travelled up through
  `errors.forEach` and answered 500 with no message.
- **`value` is empty when the location named a missing element**, since only the parent resolved. Same rule as eAttest.

**A text step is written `#text`, not `text()`** — `nodeDescr` produces that (a text node has no `localName`,
its `nodeName` is `#text`), and it is the notation `GenInsErrors.json` uses for its 21 text entries, whose paths
are right against `ehealth-genins-core-1_1.xsd`. `MemberDataErrors.json` uid 5 `CROSSCHECK_ISSUER` was the one
entry in the repository written `text()`, so it matched on the **async** channel — which compares the location
textually — and never on the synchronous one. Fixed in `261cd1708`, both halves together: the entry becomes
`#text`, and `ErrorLocationPath.resolvedTextStep` teaches the async overload the same translation, without which
the correction would have broken the channel where the entry already worked. `resolvedTextStep` is not XPath and
must never reach `xpath.compile`.

Two things that stay as they are. § 3 of the published examples (`BO_UNKNOWN_REGNBR`) does end in `text()`, but
its entry uid 78 sits at path `/`, which no compared path equals: it stays in the fallback on both channels. And
a `text()` step is deliberately **not** made to fall back on the element that carries it — that would reach the
value entries (uid 39, 40, 45, 46, all at `/AttributeQuery/Subject/NameID`) at the cost of making GenIns's 21
correct entries unreachable. The two readings exclude each other.

**An attribute step is written `@name`, and `MemberDataErrors.json` indexes eleven entries that way** — which
is the opposite of what this file said one commit earlier ("no catalogue is written that way" — one more claim
this work has had to withdraw). uid 6 `@ID`, uid 15 and 38/43/44 `@Format`, uid 20
`@xsi:type`, uid 49 `@Method`, and **uid 53/54/55/57 on `@NotBefore` / `@NotOnOrAfter`** — the coverage window
`getAttrQuery` writes `date` and `endDate` into. A DOM attribute has no `parentNode`, so the climb in
`extractError` never ran and `base` came out as the bare name: `@Format` gave `/Format`, `@NotBefore` gave
`/NotBefore`. Fixed in `5c9c6d3aa` — `nodeDescr` writes an `Attr` as `@` plus its qualified name and the climb
starts from the `ownerElement`.

The synchronous channel now reaches **eleven of eleven**, uid 20 included: Saxon binds `xsi` in its default
static context, so `@xsi:type` compiles and resolves. The async overload reaches **ten** — it already matched
these paths, comparing the location textually, but its `*`/`:` stripping turns `@xsi:type` into `@xsitype`.
That is the one place where the async channel is behind the synchronous one; everywhere else in this section it
is the other way round. uid 58 `INVALID_PERIOD_FOR_SECTOR` and uid 59 `PERIOD_TOO_FAR_IN_PAST` sit on the
**element** and were always reachable — uid 59 is what `date=20210101` really returns.

**The async channel** (`POST /mda/async/messages`) has its **own** `extractError` overload, and it works
differently: no request document travels with an acknowledgement, so there is nothing to resolve against and the
path is compared textually, every `*` and `:` stripped — which turns the `*:name` form into exactly the
catalogue's path. It got the same treatment in `84c0eb6db`; **five of the six published examples** — three of the four
distinct forms — rendered nothing there before, which the commit title undercounts. Two differences to keep in mind:

- **It renders a warning that names no node, and the synchronous channel does not.** A missing `Location` leaves
  the compared path null, which matches uid 68 `MUTATION` and uid 96 `ONLY_FIVE_PERIODS_RETURNED` — where the
  synchronous overload returns on `errorUrl?.let`. The asymmetry is on the right side, so it was pinned rather
  than removed.
- **A detail with no location and no catalogue entry renders nothing, on purpose.** The published `PartialAnswer`
  carries `BO_MISSING_FACET` and three `FACET_EXCEPTION`, none of which the catalogue holds; a fallback there
  would have put four lines reading *"Erreur …status:Success"* on a partially successful answer. The fallback
  only fires when a location was sent. The raw `FaultType` — `detailCode` and `Message` included — is returned
  beside `myCarenetErrors` either way, so nothing is lost.

Its filter is also **strict** on `subCode` and `detailCode` where the synchronous one is permissive
(`detailCode == null || …`). That is why the `regex` clause does no separating work there: uid 13 and uid 21 share
path and code but differ by `detailCode`. It cannot widen the match, and it narrows it only for a `MISSING_*` error
whose location arrives without the `not(…)` the CIN's xpath column gives it — a case no published example settles.
The strictness is deliberately not aligned: it is the tighter of the two forms.

`requestType` and `hcpQuality` do not affect this. The `requestType` query parameter is only consumed by the default
facet list (line 834) — passing a `facets` body ignores it — and `hcpQuality` goes into `CommonInput`/`origin`
(`buildOriginType`, line 546), never into the `AttributeQuery`, which identifies the practitioner solely through
`issuer` = `urn:be:cin:nippin:nihii11` + the NIHII padded to 11 digits.

**Two locations MyCareNet really sent, measured 07/09/2026 — the first real MDA errors this work has
seen**, next to the six published examples. Both render, both through the fixes of this batch, and neither
logged a fallback WARN:

| what was called | location on the wire | rendered |
|---|---|---|
| `GET /mda/{ssin}` with a physiotherapist token (default facets include `referencePharmacy`) | `*:AttributeQuery/*:Extensions/*:Facet[@id="urn:be:cin:nippin:referencePharmacy"]` | uid 25 `UNAUTHORIZED_FACET`, path `/AttributeQuery/Extensions/Facet` |
| `POST /mda/{ssin}` with `date=20210101&endDate=20210102` (the yyyyMMdd trap) | `*:AttributeQuery/*:Subject/*:SubjectConfirmation/*:SubjectConfirmationData/@NotOnOrAfter` | **uid 55 `INVALID_PERIOD`**, full path with the `@`, `value=1970-01-01T06:36:50.102+01:00` |

The second one **withdraws the "unobserved" label** this file carried for a day: the CIN does send an
attribute step, and `5c9c6d3aa` is exactly what makes it resolve — before it, an `Attr` had no `parentNode`,
the climb never ran, and `base` came out as the bare `/NotOnOrAfter`, matching none of the eleven entries.
The facet one adds a **fifth** observed form, a predicate on `@id` holding the facet URN, which no published
example carries. `theTwoLocationsAcceptanceReallySentBothRender` pins both.

The same run measured the `Success` path unchanged: the six CIN test NISS with the insurability facet answer
`Success` with the same non-empty fields as the 26/08 baseline, key for key. Only `not(…)` remains inferred.

**The coverage window is `date` / `endDate`, in epoch milliseconds.** Unlike `requestType`, those two query parameters
are honoured whether the facets come from the body or from the defaults: `getAttrQuery` always writes them to
`Subject/SubjectConfirmation/SubjectConfirmationData/@NotBefore` and `@NotOnOrAfter`
(`MemberDataServiceImpl.kt:877-889`) — the XPath the catalogue indexes uid 53 to 59 on. There is no facet `Dimension`
for the period.

The trap is the unit. `MemberDataController.kt:78` does `Instant.ofEpochMilli(date)`, on all six MDA routes — while
eAttest v3 takes `yyyyMMddHHmmss` and `MapperConfiguration` serializes JSON dates as `yyyyMMdd` numbers. So a
`yyyyMMdd` value lands ~20 million ms after the epoch, i.e. **1970-01-01**: `date=20210101` returns
`PERIOD_TOO_FAR_IN_PAST` (uid 59, *"Request more than 5 years in the past"*) and `date=20260801&endDate=20260831` asks
for a **30 ms** window in 1970, answering `Success` with zero assertions and no error at all. Pass real millis
(`2021-08-25` = `1629849600000`), and pass **both**: the `endDate` default is `truncate(startDate to day) + 1 day`
(`MemberDataController.kt:90`), so a lone `date` five years back asks for one day five years ago, not the last five years.

The bounds come back on the same assertions, as `Assertion/Conditions/@NotBefore` / `@NotOnOrAfter` — no extra facet.
Two `Success` / `PartialAnswer` warnings matter once the window widens and must not be read as plain success: uid 96
`ONLY_FIVE_PERIODS_RETURNED` (more than five insurability periods exist, five were returned) and uid 68 `MUTATION`
(the member changed mutuality during the window).

Test data for physiotherapists lives in the CIN test procedure PDFs (scenario 8 is the nominal accepted case:
NISS2 + accord REF2 + codes `567011` and `567033`).

### eAgreement: v1 is the physiotherapists' version, v2 is the speech therapists'

> ⚠️ This title quotes eHealth's service page. It is not a measured fact. Physiotherapy requests *did* go through
> the v2 port and were answered by OA 100 in acceptance. One `askAgreement` v1 has been measured since, on 03/11/2026
> (`a438899d9`), and v1 is the default from that commit on: see the 03/11/2026 notes further down this section.

**Correction, 03/11/2026 (Stéphane): eAgreement v1 is meant for physiotherapists — requests for physiotherapy
care — and eAgreement v2 is meant, initially, for speech therapists (logopèdes).** Everything below up to the
async paragraph was written on the opposite premise ("physiotherapists belong to v2"), and kine-data's backend
was built on it too; `EagreementServiceImpl` was routed to v2 until `a438899d9`, and defaults to v1 since
(`agreementVersionOf`, `EagreementServiceImpl.kt:139`). So the measurements stand as measurements,
but their reading changes: the `SOA-01002` on `/eAgreement/v1` is an authorisation the licence still lacks
for v1, **not** the sign of a wrong version, and the v2 port serves speech therapists, not the physiotherapy
path. Before touching the eAgreement routing, reread the CIN's v1 physiotherapist documentation and check
what kine-data actually calls.

`AgreementServiceImpl.kt:94` hard-codes the SOAP actions
`urn:be:fgov:ehealth:mycarenet:agreement:protocol:**v1**:AskAgreement` / `:ConsultAgreement`, and
`endpoint.agreement` points at `.../MyCareNet/eAgreement/v1`, with a FHIR-based payload builder
(`Bundle`, `Claim`, `agreement-types`, `nihdi-physiotherapy-pathologysituationcode`) — read at the time as v2
vocabulary, which the correction above withdraws. Measured against acceptance with a physiotherapist certificate:

- against `/eAgreement/v1` → `SOA-01002: Service call not authorized` (fault `Origin: Consumer`)
- against `/eAgreement/v2` (overridden via `-Dendpoint.agreement=…`) → `SOA-03004: WS-I compliance failure`,
  i.e. the endpoint exists but rejects the v1 SOAP action/namespace.

eAgreement **v2** needs the v2 protocol binding, not just a URL change (this paragraph called v2 "the version the
CIN physiotherapist test procedure targets" — wrong, see the correction above). The port is small and every ingredient is already here (measured against the official
`connector-packaging-generic-5.1.0-java`, which ships `business-mycareneteagreementv2`):

- v2 keeps the **same two operations** (`askAgreement`, `consultAgreement`); only these change:
  SOAP actions `…agreement:protocol:**v2**:{Ask,Consult}Agreement`, config key **`endpoint.agreement2`**
  (UDDI default `$uddi{uddi:ehealth-fgov-be:business:mycareneteagreement:v2}`), and the payload types move from
  `commons.protocol.v3` to `commons.protocol.**v4**`.
- `be.fgov.ehealth.mycarenet.commons.protocol.v4` / `commons.core.v4` are **already in this repo** (eAttest v3 uses
  them), so nothing has to be generated for them.
- The five JAXB wrappers (`{Ask,Consult}Agreement{Request,Response}`, `ObjectFactory`) are 11-line classes extending
  `SendRequestType`/`SendResponseType` — write them from `mycarenet-agreement-protocol-2_0.xsd` using the existing v1
  files as the template. Official package name is `be.fgov.ehealth.mycarenet.agreement.protocol.v2` (note: v1 here
  lives under `be.fgov.ehealth.agreement.protocol.v1`, without `mycarenet`).

**The port is done** (`org.taktik.connector.business.agreementv2`, JAXB wrappers under
`be.fgov.ehealth.mycarenet.agreement.protocol.v2`, `EagreementServiceImpl` routed to it). Measured result on
`consultList` against acceptance:

| binding sent | endpoint | answer |
|---|---|---|
| v1 SOAP action | `/eAgreement/v1` | `SOA-01002` not authorized |
| v1 SOAP action | `/eAgreement/v2` | `SOA-03004` WS-I compliance failure |
| **v2 SOAP action** | `/eAgreement/v2` | **`SOA-01002` not authorized** |

`SOA-03004` is gone, so the v2 message is accepted as conformant. One more fix was needed: mycarenet commons v4 adds a
mandatory `MessageVersion` attribute on the Detail element which the v4 `BlobMapper` never copied — without it the
service answers `INVALID_DETAIL_REQUEST: messageVersion invalid (mandatory)`. eAgreement sets it to `V4`
(`EagreementServiceImpl.MESSAGE_VERSION`), the value the CIN message definition mandates.

**askAgreement then completes end to end**: HTTP 200, `acknowledged: true`, a NIP reference in `commonOutput`, and a
signed FHIR `be-eagreementdemandreply` from the insurer. No decision comes back synchronously — per the CIN scenarios
the medical adviser's ruling arrives over the async channel.

`consultAgreement` answered `SOA-01002` while `askAgreement` succeeded, so **authorisation is granted per
operation**: the CIN has to enable ConsultAgreement for the licence.

> ⚠️ **03/11/2026: `SOA-01002` on ConsultAgreement is not an authorisation answer, on v1 or on v2.** Both eHealth
> cookbooks (v1 §5.2, l. 345-346 of `pdftotext -layout`; v2 §5.2, l. 342-343) say it means **no therapeutic link**
> between the practitioner and the patient, which the ESB checks for a consult. So this paragraph and the correction at
> the top of the section read it wrong. v1 has only been tried on consult: the operation is named by the table above
> (`401dcc966`, "Measured result on `consultList`"). The earlier wording, "against `/eAgreement/v1`", did not name
> it. **`askAgreement` v1 had never been sent** — until later that day: `a438899d9` records a physiotherapy
> `askAgreement` measured end to end over v1, OA 100 answering what the MPTI manual expects for 6.1.1.
>
> The correction at the top of the section also says "the v2 port serves speech therapists, not the physiotherapy
> path". **That is not established either.** Physiotherapy requests (`be-eagreementclaim-kine`) did go through the v2
> port, and OA 100 answered them in acceptance: the MPTI physiotherapist campaign of October 2026. Whether v2 is *the*
> physiotherapists' service is open until one `askAgreement` v1 has been measured (kine-data,
> `docs/rapports/2026-11-03-eagreement-v1-ou-v2-pour-le-kine.md` §5-§6, §11).
>
> **Switch, `c72537e9b`: `endpoint.agreement.version`** (`v1` | `v2`, read per call; default `v1` since `a438899d9` —
> absent, blank or unknown all mean `v1`, only an explicit `v2` selects v2).
> - `v1` sends the request the middleware builds with the v2 types through `AgreementV1Bridge`. The bridge rewrites
>   the three namespaces (agreement v2→v1, commons core and protocol v4→v3) and reads the result back into the v1
>   JAXB classes; the response takes the same road back.
> - The endpoint key follows the switch: `endpoint.agreement` for v1, and the baked `acpt` profile already points it
>   at `…/eAgreement/v1`.
> - **`MessageVersion` is v2-only**: commons v3 has no such attribute, so it is set only on the v2 path.
> - The bridge **refuses** any v4-only content rather than drop it: `MessageVersion`, Detail `Reference`/`Issuer`,
>   `Actor`, CommonInput `Reference`/`Attribute`, Routing `Subject`.
> - `EagreementV1BridgeOfflineTest` validates the v1 request against the official XSD when `EAGREEMENT_V1_XSD` names
>   `mycarenet-agreement-protocol-1_1.xsd`, or when kine-data's copy is in place (its default).
>
> **Read in a fork, not measured here (03/11/2026): a physiotherapy vendor runs v1 in production.** CGM-BE's fork
> (`fork-cgm/main`, a physiotherapy software whose tickets say *in productie*) has **no** v2 port at all. It sends
> `urn:be:fgov:ehealth:mycarenet:agreement:protocol:v1:AskAgreement` (`AgreementServiceImpl.kt:94` there) to
> `https://services.ehealth.fgov.be/MyCareNet/eAgreement/v1` (`prod/org.taktik.connector.technical.template.properties:540`
> there), with the same FHIR Bundle builder as ours and no `MessageVersion`, consistent with commons v3. That supports
> v1 as the physiotherapists' service; it says nothing about their licence, and it replaces no measurement.

The bundle's internal references are fixed: they were relative (`PractitionerRole/PractitionerRole1`…) while every
`fullUrl` is a `urn:uuid:…`, which MyCareNet reported reference by reference. `157d44ec6` rewrites every reference to
its entry's `fullUrl`, and `a184b19aa` gives each resource the uuid of its `fullUrl` as id — without that, OA 100
rejected every claim-ask with `MISSING_MESSAGEHEADER_DESTINATION_NAME` (`EagreementResourceIdsOfflineTest`).

The **async** channel (`/eagreement/async/*`, GenAsync `genericasync.eagreement.v1`) is wired: `19bfd0bf0` made
`getMessages` answer 200 (it read the DMG package name and required a principal's licence), and `7eec8e89b` sends
the empty `wsa:To` the CIN catalogue requires and stops asking for tACKs — eAgreement posts synchronously, so the
channel holds none of ours, and asking without confirming hits the *Repetitive call limitation*. The official
packaging ships a distinct `business-mycareneteagreementasyncv2` module for reference.

**Each async message carries the insurer's seal** (`549c5aa2f`): `xades` (`EncryptedKnownContent.xades`) and
`xadesT` (the genericAsync `MsgResponse.xadesT`), base64, unverified. That is the proof of the medical adviser's
decision, which arrives on this channel; the decoder used to drop it (`AsyncPayloadDecoder.decodeDetailWithSeal`
now keeps it — `decodeDetail`, which MDA calls, is unchanged). The CIN workbook gives EAGREEMENT-RSP "Xades-T without
Manifest", but **which of the two fields MyCareNet fills is not observed yet**: read the first real relève.
kine-data's registry entry `fhc:eagreement_inbound_xades_not_exposed` names the gap this closes.

### eFact

Transport works: `GET /efact/{nihii}/{language}` (GenAsync message pull) returns `200 []` with a physiotherapist
token — no SOA fault, the mailbox is simply empty until something is sent.

`POST /efact/flat/test` renders the 920000 flat file locally, with no network call and no auth headers — the fastest
way to validate an `InvoicesBatch` before sending it. Some fields are effectively mandatory although the DTO types
them nullable:

- `sender.lastName`, `.firstName`, `.phoneNumber` (ET 300 Z 305-307) — a **named 400** since `78818c944`
  (`requireNotNull`, `Segment300SenderRequiredTest`); they used to be `!!` and a bare 500.
- `invoice.reason` — an `InvoicingTreatmentReasonCode`, use `"Other"` for ordinary care. A **named 400**
  (`One of the invoices has an empty reason`) since 26/10/2026, checked up front with `invoiceNumber`, `invoiceRef`,
  `ioCode` and `patient` in both `makeFlatFile` and `makeFlatFileCoreWithMetadata`; it was the one field of that
  list left to the `!!` at `EfactServiceImpl.kt:167`, a bare 500 (`anInvoiceWithoutReasonIsANamed400`).
- `ioFederationCode` (`/flat`, `/batch`: the ET 96 footer), the item dates `dateCode`, `endDateCode`,
  `insuranceRefDate` (with an `insuranceRef`) and `eidItem.readDate`, and `sender.ssin` (`/batch`) — **named 400s**
  since `389f3a888`; a date is also refused when impossible (`20261345`), without echoing it.
- **A patient may have no `ssin`** when identified by `insurabilities[0].identificationNumber`: ET 20 / ET 80 Z 32
  then write `0`. That was meant all along — Z 8a handles it — but `patient.ssin!!.isNullOrBlank()` dereferenced
  before testing, so such an invoice was a bare 500.

`isTest = true` stamps field 304 with `9991999` instead of `1999`, which is how the OA tells a test batch apart.

**`ET 52 Z 15` used to carry the batch sender, not the provider of the line — fixed here.** Measured 31/08/2026,
reproduced twice before (lots D1, NC2), then reduced to a minimal case. Annexe 26.4 (p. 204) prescribes
`15  Identification dispensateur  = ET 50 Z 15`, and ET 50 Z 15 (p. 468) is *"le numéro d'identification du
dispensateur de soins qui a réellement effectué la prestation"*, *"toujours précédé d'un zéro dans la première
position"*. `writeEid` wrote `invoiceSender.nihii.padEnd(11, '0')` while the two neighbouring records read the
item — **two defects on one line**: the wrong source, and a completion **on the right**, which turns a ten
position identification into a different, larger number (`1478761004` → `014787610040` instead of
`001478761004`) without malforming anything.

Two batches identical but for `items[0].doctorIdentificationNumber`, through `/efact/flat`:

| batch | ET 50 Z 15 | ET 52 Z 15 before | ET 52 Z 15 now |
|---|---|---|---|
| provider = sender | `054123456789` | `054123456789` | `054123456789` |
| provider ≠ sender | `011478761004` | **`054123456789`** | `011478761004` |

The defect was **invisible for a solo practitioner** — the two numbers coincide and every ET 52 was right by
accident — and **wrong the moment a substitute bills through the practice's batch**. It was verbatim in
`upstream/master` (line 627 there), not a local regression, and it **did** bite the real batch, whose sender
(`…501`) and line provider (`…527`) differ by the qualification suffix already noted above.

The rule now lives in one place, `providerIdentification`, read by **both** ET 50 and ET 52, so the equality the
annexe states cannot drift — the medical house exception (109594 / 400396 under the house's own number) included.
One consequence to know: an invoice whose items carry **no** `doctorIdentificationNumber` now writes zeroes in
ET 52 Z 15, because that is what ET 50 Z 15 already held. **ET 51 was not touched**: the cited source states the
equality for ET 52 only.

A reproduction — the two payloads, the two flat files, their sha256, a one-command `reproduce.sh` and an English
note citing the annexe — sits in `out/et52-z15-repro/` (untracked, `.gitignore:11:out/`; it carries NISS). Its
archived `B-substitute-provider.flat` is the *pre-fix* output and no longer matches what the writer produces.

**ET 80 Z 17 repeats ET 20 Z 17** — reject `801712`, nature F, *"Contenu différent de celui dans l'ET 20 Z 17"*.
The footer did not write the zone at all, so it went out as `0000`: right by accident for `reason = Other`, which
is all kine-data sends today, and a rejected invoice for any other reason. Verbatim in `upstream/main`; the fix was
read in Rosa's fork (upstream PR #119). `OtherAccident(90)` joins the enum, `801703` listing 0050, 0060, 0070,
0080, 0090 and 0000 as the authorised values. `Record80TreatmentReasonTest` holds it.

**`InvoiceSender.isMedicalHouse` is not a settable flag**, despite being a `var`: its getter is computed from the
NIHII (starts with `8`, last three digits in a published list), so assigning it does nothing. A test fixture that
sets it is testing the non-medical-house branch.

`/efact/flat` needs two things `/efact/flatcore` does not: a `fileRef` (`EfactServiceImpl.kt:72`, else 400
`FileRef cannot be null`) and an explicit `Accept: text/plain` — without it the endpoint answers
**406** (500 `No acceptable representation` until `141d441a2`), since `defaultContentType(APPLICATION_JSON)` and `produces = TEXT_PLAIN` do
not meet. `sender.phoneNumber` is also capped at 10 positions by ET 300 Z 307.

**Confirming what a pull returned: hashes or references.** `hcpfac_12` is genericAsync **v1.2**, where the
catalogue (§3.3.2, §3.3.7) replaces `MsgHashValues` / `TAckContents` by `MsgRefValues` / `TAckReferences`. Each form
has its own route: `/efact/confirm/msgs/` and `/efact/confirm/acks/` send hashes, `/efact/confirm/msgs/refs/` and
`/efact/confirm/acks/refs/` send references (a message's `messageReference`, a tACK's `reference`). The tACK one is
measured (07/10/2026, `6ab65286a`); the message one is not yet. **Upstream PR #129 switched the two hash routes to
references in place**, keeping the `valueHashes` name and confirming messages with `isMediprima = true` (the
Mediprima package and licence). It merged cleanly here and was neutralised in the merge commit (`bad5e5a78`):
kine-data sends hashes on those routes, and a clean merge would have changed what they mean without a sound.

### Addressbook and eHealthBox (read paths verified)

Both work out of the box with a physiotherapist token, no special configuration:

- `GET /ab/hcp/nihii/{nihii}` and `GET /ab/hcp/ssin/{ssin}` return the practitioner with `professionCodes`
  (`PHYSIOTHERAPIST`, authentic source `EHP`) and, keyed by NIHII, their `ehealthBoxes` entry — that is how you resolve
  a colleague's eHealthBox address before sending. `GET /ab/search/hcp/{lastName}` returns `[]` for acceptance test
  practitioners: they are not in the search index, so do not read an empty list as a failure.
- `GET /ab/search/hcp` is the broad search: every criterion is a query parameter and all are optional —
  `lastName`, `firstName`, `profession`, `nihii`, `ssin`, `zipCode`, `city`, `email`, `offset`, `limit`. The eHealth
  XSD declares `NIHII|SSIN` and `City|ZipCode` as `xs:choice`, so each pair is mutually exclusive (400 otherwise), and
  only the empty query is rejected — beyond that **the eHealth service decides**, see the table below. Omitting
  `profession` (or passing `ALL`) leaves the element out — the older `GET /ab/search/hcp/{lastName}` silently defaults
  it to `PHYSICIAN`. Names accept a `*` wildcard (`Steeman*`). The search response carries identity,
  `nihii`, `professionCodes` and `speciality` only — **no address and no eHealthBox**: `SearchProfessionalsResponse`
  returns `aa:HealthCareProfessional`, which has no address. Resolve those with `GET /ab/hcp/nihii/{nihii}` once the
  user picks a result.
- **What the addressbook actually accepts** (measured on acceptance with a physiotherapist token, 2026-08-24 — the
  XSD makes everything optional, the service does not). A refusal surfaces as
  `Requester - This combination of search criteria is not supported.`:

  The rule is `profession` **plus** either a name or a location, or else an identifier on its own:

  | criteria | result |
  |---|---|
  | `lastName` (+ `firstName`) + `profession` | OK |
  | `profession` + `zipCode` or + `city` | OK |
  | `nihii` alone, `ssin` alone | OK |
  | `profession` alone | refused |
  | `lastName` alone, `zipCode` alone (no profession) | refused |
  | name **and** location together | refused |
  | `firstName` without `lastName` | refused |
  | `email` | refused |

  So "search by name anywhere" and "search by zip code across professions" both need one call **per profession**;
  valid profession codes are `PHYSICIAN`, `DENTIST`, `PHARMACIST`, `PHYSIOTHERAPIST`, `NURSE`, `MIDWIFE`,
  `AUDIOLOGIST`, `DIETICIAN`, `LOGOPEDIST`, `ORTHOPEDIST`, `ORTHOPTIST`, `PODOLOGIST`, `PSYCHOLOGIST` — the eHealthBox
  `QualityType` list also holds `AUDICIEN`, `PRACTICALNURSE`, `OPTICIEN`, `LABO`, which the addressbook refuses.
  `maxElements` is capped at **100** (`The maxElements paging attribute is too high.` above that) and the protocol
  returns **no total**, so page with `offset` until a page holds fewer than `limit` rows (1150 has 311
  physiotherapists over 4 pages).
- `GET /ab/search/org/{name}` (organisations) fills `cbe`, `ehp` or `nihii` from the organisation's AddressBook
  **quality** — its `organizationTypeCodes` entry of type `code`, looked up by
  `QualityType.forAddressBookOrganization` — no longer from `id.type`; an unknown or absent quality falls back to
  `nihii` (upstream PR #137, medispring MS-15755, merged 02/12/2026; `AddressbookServiceImplTest`). kine-data does not
  call that route: its addressbook gateway only uses `/ab/hcp/nihii/…` and `/ab/search/hcp`.
- `GET /ehboxV3` returns the box summary (`boxId`, `quality`, `nbrMessagesInStandBy`, `currentSize`/`maxSize`);
  `GET /ehboxV3/{boxId}?limit=n` lists messages, with `boxId` one of `INBOX`, `SENTBOX`, `BININBOX`. Errors surface in
  the response's own `error` field rather than as an HTTP status. **A listed message is never dropped**
  (`d2c2a7e90`): one that cannot be read comes back as an `ErrorMessage` carrying its `id` and an `errorCode` —
  `READ_ERROR`, `UNSUPPORTED_MESSAGE` or `DECRYPT_ERROR` — so it can still be moved or deleted; the failure is
  logged with the id only and reported to Sentry (`channel=ehbox-list`).

**NIHII mismatch to be aware of**: the SAML token advertises `…501` in `nihii:physiotherapist:nihii11` while the
address book returns `…527` for the same person (same 8-digit root, different qualification suffix). eAttest accepted
the token's value. Do not assume the two sources agree.

### Active scope

Only these domains are in use: **eAttest**, **eAgreement**, **eFact**, and **MDA / Member Data**. Planned later:
**eHealthBox (read-only)** and **Addressbook**. No pharmacy licence, so anything under `/apb`, FTM, or the
`be.apb.gfddpp` Java tree is out of scope.

End users are **physiotherapists**, so every call needs `quality=physiotherapist` — both when requesting the token
(`/sts/token/physiotherapist`) and as `hcpQuality` on the business call. **A missing `hcpQuality` now resolves to
the quality the token was requested with** (`samlToken.quality`), on eAttest v3 (send and cancel), MDA (both
channels) and the eAgreement async confirm — it used to degrade silently into `"doctor"` or `"medicalhouse"`.
The cancel is where it bit: `DELETE /eattestv3/send/…` hard-coded `doctor` / `persphysician`, so a
physiotherapist's cancellation left as a physician's and answered `SAML_VALIDATION_ERROR` (09/09/2026).
**That the quality was the cause is measured** (13/10/2026, A/B on acceptance, same request, no `hcpQuality`):
an image before the fix reproduces `SAML_VALIDATION_ERROR`, HEAD gets a signed 200 carrying only the known
test-certificate CE 156 — the archive is `~/ehealth/eattestv3-cancel-2026-10-13/`. Both `DELETE` routes now take
an optional `hcpQuality`. **Upstream PR #123 is merged, its `"doctor"` fallback is not**: we kept the token's
quality and took its guard post half — `guardPostNihii/Ssin/Name` on both `DELETE` routes, the cancellation then
authored by the guard post as its send is (NIHII padded to 11, `CD-HCPARTY=guardpost`, the transaction author
staying the signing physician). **No profession is a default, multi-quality**: on eAttest v3, send and cancel,
the quality — explicit or the token's — must be an individual STS quality (`doctor`, `physiotherapist`,
`dentist`, `nurse`, `midwife`, `logopedist`, `dietician`, `podologist`, `clinicalpsychologist`, `optician`) or
`guardpost`, each mapped to its own `pers*` code (`HCPARTY_CODES`); an organisation's token (`medicalhouse`…),
an unknown value, a value that contradicts the token (`guardpost` excepted, it signs under a physician's token)
or `guardpost` without `guardPostNihii` is a **400** before anything leaves — those used to be written as
`persphysician` or die on a bare `!!` (`EattestV3HcpQualityOfflineTest`). Still `"doctor"` by default: the domains out of scope (EattestV2, GenIns,
`POST /sts/token`).
eFact is the exception: it carries no `hcpQuality`, the profession is encoded in `InvoiceSender.professionCode` /
`nihii` in the batch payload. Prioritise accordingly — a change touching `/eattest*`, `/eagreement`,
`/efact` or `/mda` is load-bearing; the other controllers are not exercised today.

## Conventions and gotchas

- `compiled/` and `decompiled/` (~1.3 GB) are **reference copies of released official eHealth connector versions**
  (3.13.1 … 4.7.3, RECIPE.1.7 … 1.9.1), kept to diff behaviour when eHealth ships a new connector. They are not build
  output and not on the classpath — never scan, modify, or grep them wholesale.
- Kotlin style: 4 spaces, 120 columns (`.editorconfig`); `ktlint` is available but deliberately not part of `check`,
  and much of the existing code would not pass it. Match the surrounding file rather than reformatting.
- **New code is jakarta and Jackson.** Java 21 / Spring Boot 3 mean `jakarta.xml.bind`, `jakarta.xml.ws`,
  `jakarta.xml.soap`, `jakarta.servlet`, `jakarta.validation`. **JAXP did not move**: `javax.xml.datatype`,
  `.parsers`, `.transform`, `.xpath`, `.namespace`, `.validation` are JDK packages and stay `javax` — converting
  those breaks the build. Gson is gone from the dependencies (use Jackson `ObjectMapper` / `JsonNode` / `ObjectNode`),
  Orika is gone (replaced by `middleware/mapper/MapperFacade.kt`, which wraps Jackson's `convertValue()`), so are
  SpringFox, Lucene and the webjars.
- Legacy dependencies that are still there on purpose: Dozer, Velocity, joda-time, Hibernate/H2 — don't spread them
  further, don't crusade against them.
- Domains are versioned by eHealth, hence parallel `Eattest`/`EattestV2`/`EattestV3`, `Ehbox`/`EhboxV3`,
  `MemberData`/`memberdatav2`, `Mediprima`/`mediprimav2`/`mediprimaUma`. A fix usually belongs in one specific
  version — check which one the caller uses before touching all of them.
- JSON dates are serialized as `yyyyMMdd` / `yyyyMMddHHmmss` **numbers** (`MapperConfiguration.kt`), not ISO strings.
- **Status codes: below 500 means nothing was sent.** kine-data (`src/Service/Fhc/FhcFault.php::provesNoSend`)
  reads any status < 500 as proof the write never left, and may replay it. So an `IllegalArgumentException`
  (`ExceptionHandlers` → 400) must only be thrown **before** the network call: validate client input with
  `requireNotNull(x) { "<json path> is required (<zone>)" }` up front, never on a reply. A JAXB failure is a
  `MarshallingException` — still an `IllegalArgumentException` for DMG, which catches it, but answered **500**
  (`a57dbc912`): `MarshallerHelper` reads every SOAP response, and it used to answer 400 after the send. A
  controller's own `@ExceptionHandler(IllegalArgumentException)` wins over the advice, so a new one must delegate
  `MarshallingException` back to it. Since upstream's `fix/eagreement-json-errors` (merged 16/11/2026),
  `/eagreement`, `/mhm` and `/rnconsult` have no handler of their own: every error there is the advice's JSON
  `ExceptionDto` — their 400 and 401 used to be a bare string under a JSON route. Spring's binding and routing failures
  answer their own 4xx (`ErrorResponse.statusCode`, `TypeMismatch`/`HttpMessageNotReadable`/`Multipart` → 400;
  `RequestBindingStatusOfflineTest`). Still open: `RetryStrategy` re-POSTs on the next endpoint after an
  `IOException` reading a reply — a server-side duplicate risk, not yet measured.
- **A per-endpoint timeout key is suffixed with the last two segments of the endpoint URL**
  (`ConnectionTimeOutHandler.endpointProperty`): `…/GenAsync/eagreement` reads
  `connector.soaphandler.connection.request.timeout.GenAsync.eagreement`. A key matching no endpoint is ignored
  silently and the default **60 s** applies — which is what the GenAsync keys, written `generic.<domain>`, did until
  10/2026 (Sentry KINEDESK-SATELLITE-5), and what upstream's switch of invoicing to `hcpfac_12` did to eFact's.
- **`mycarenetConversation.soapRequest` is the envelope that left, and it carries the CIN licence in clear.**
  `AbstractWsSender.call()` hands the sent `SOAPMessage` to `GenericResponse`, and `asObject` passes it to every
  `SoapConversationLogger`. Until 10/2026 it did not (dropped in `2ecfc2748`, 2020), so every service that writes
  `response.soapRequest` — the MDA routes of `712cfcbfa` included — answered `null`. Since the fix that field holds
  the signed envelope, `CommonInput/Origin/Package/License` with it: a client that stores the answer must redact
  `<License>`. **A SOAP fault now keeps both envelopes (09/11/2026)**: `GenericResponse.getSOAPException()`
  throws a `SoapConversationFaultException` — a `SOAPFaultException` subclass, so every existing `catch` holds —
  carrying the request that left and the fault that came back, and `ExceptionDto` returns them as
  `mycarenetConversation` in the error body, wherever the fault sits in the cause chain (eFact rethrows it as
  `IllegalStateException(e)`). eAgreement gets that JSON from the advice too, still a 502;
  it used to answer the fault string alone, so a refused call (SOA-01002) left the client nothing to archive.
  The envelopes never reach `getMessage()` (logs, Sentry); the request carries the licence in clear, as above.
  **The business request too, since the same evening**: measured on the dev, the body had both envelopes and
  `transactionRequest: null`, because each service set it on its success path only. `withTransactionRequest`
  (same package) wraps the send of eAgreement ask (argue, cancel, complete, extend go through it) and consult,
  eAttest V3 send and cancel, eFact `sendBatch` and MemberData post and consult, with the success path's very
  expression; it attaches the piece to the fault found in the cause chain and rethrows the same throwable.
  eAgreement's `transactionRequest` holds the `CommonInput`, licence included. No test goes through a service
  (constructors too heavy): the helper is tested against a loopback fault, wrapped.
  Still uncovered: a fault raised by a handler (`SchemaValidatorHandler`, `SoapActionHandler`), a non-SOAP reply
  and a timeout — no fault envelope exists. `SoapFaultConversationOfflineTest`.
  **eAgreement's clear Bundle is `mycarenetConversation.businessRequest`** (13/11/2026): its `transactionRequest`
  carries the Bundle sealed, so the piece a rejection is about was nowhere — except a `log.info` that printed SSIN and
  prescription PDF into the container log. The field holds the very bytes that were sealed (one `requestXml` feeds
  both), on success and on a fault (`withTransactionRequest(…, businessRequest = …)`), and is absent elsewhere. It
  carries patient data, no licence. The INFO log now says `detailId`, size and `sha256=<8 hex>` of those bytes, the
  Bundle itself only at DEBUG. medispring's MS-15812 (`c66a6b755`) wanted the same piece but wrote it **into
  `soapRequest`**, which would have broken the envelope's meaning — hence not merged as is. Its consult half sets `transactionResponse` to the
  clear Bundle and `soapRequest` to the response XML (upstream's consult already put the response in
  `transactionRequest`), so it was neutralised again in the 12/2026 sync.
  `AbstractWsSenderSoapRequestOfflineTest` checks the bytes the server received.
  `ConnectionTimeOutHandlerOfflineTest` checks the four shipped files, so an endpoint URL changed without its key
  turns it red.
- `genJaxb` exists in `build.gradle.kts` but is dormant (its dependencies are commented out); JAXB classes are
  committed.
- **springdoc / OpenAPI 3**: `@Tag` on the controller class, `@Operation(summary, description)` on the method,
  `@Parameter(description = …)` on the parameters — `io.swagger.v3.oas.annotations.*`, not the old
  `io.swagger.annotations.*`. springdoc derives `required` from Spring's own annotations, so the SpringFox trap
  (a bare `@ApiParam` publishing a mandatory `@RequestHeader` as optional) is gone;
  `AddressbookControllerOfflineTest.searchHcpIsExposedInSwagger` asserts exactly that on `/v3/api-docs`.
  Every controller carries a `@Tag` now, and the descriptor no longer filters paths through a regex.
- **Never a real SSIN or NIHII in a fixture.** This fork is public, so a test that carries one publishes it, and
  git history keeps it after the file is fixed — measured on 07/09/2026, when the bearer's national register number
  (written as `patientSsin`) and a practitioner's real NIHII had to be taken back out of three test files that were
  already pushed. Use synthetic values, and **a distinct one per node** — `11111111111`, `22222222222`,
  `12345678901`, `00000000000` are the ones in use: an assertion that compares `value` to a fixture cannot then pass
  by resolving the wrong node. The same rule covers this file and every report: name the role, not the number.
- Licensed under AGPL v3; keep the existing file headers.
