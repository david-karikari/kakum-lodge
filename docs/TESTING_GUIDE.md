# Testing Guide

How to build, run and test the Kakum Lodge Cabins API, and what to expect.

## 1. Prerequisites

| Tool | Version | Notes |
| --- | --- | --- |
| JDK | **21** | The POM sets `<java.version>21</java.version>`. Maven uses the JDK in `JAVA_HOME`, which may differ from the `java` on your `PATH`; check with `./mvnw -v`. |
| Maven | 3.10.1 via the wrapper | No Maven install is needed. `./mvnw` (macOS/Linux/Git Bash) or `mvnw.cmd` (Windows) downloads Maven 3.10.1 from Maven Central on first use and caches it in `~/.m2/wrapper`. An installed Maven 3.9+ also works (`mvn` instead of `./mvnw`). |
| PostgreSQL | tested with 18 | Running on `localhost:5432`, with the role and databases below. Both the application and the tests need it. |
| Network | First build only | To download Maven and the dependencies. After that, `-o` (offline) works. |
| curl | optional | For the example requests. On Windows PowerShell use `curl.exe` or the `Invoke-WebRequest` examples below. |

Check the toolchain:

```bash
./mvnw -v          # expect: Apache Maven 3.10.1 … Java version: 21
```

### Database set-up (once)

Create a login role `kakum_lodge` and two databases it owns, in psql or pgAdmin, connected as a superuser (for example `postgres`), choosing a password for the role:

```sql
CREATE ROLE kakum_lodge LOGIN PASSWORD '<password>';
CREATE DATABASE kakum_lodge OWNER kakum_lodge;
CREATE DATABASE kakum_lodge_test OWNER kakum_lodge;
```

Then put that password in a file `config/application.properties` in the project folder, containing the single line
`spring.datasource.password=<password>`. Spring Boot reads that file automatically when started from the project
folder (tests included), and Git ignores it, so the password never enters the repository.

In pgAdmin's query tool, run each `CREATE DATABASE` on its own: it cannot run inside the transaction that pgAdmin uses for several statements at once. Nothing else is created by hand. On the first start, Flyway runs `src/main/resources/db/migration/V1__create_schema.sql`, which creates the tables and the `btree_gist` extension (a trusted extension, so the database owner may create it).

`kakum_lodge` is for the running application; `kakum_lodge_test` is wiped and re-seeded by the tests over and over, so never point the tests at a database whose data you want to keep. To use another server or credentials, set `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME` and `SPRING_DATASOURCE_PASSWORD`.

## 2. Run the application

```bash
./mvnw spring-boot:run                                              # http://localhost:8080
./mvnw spring-boot:run -Dspring-boot.run.arguments=--server.port=8081   # another port
```

Windows: `mvnw.cmd spring-boot:run`.

On first start against an empty `kakum_lodge` database, the application loads the seed data: cabins 1 Canopy (sleeps 2, 650.00), 2 Riverside (sleeps 4, 900.00), 3 Forest Family (sleeps 6, 1200.00); bookings 1 (cabin 2, 2026-12-20 → 2026-12-23) and 2 (cabin 1, 2026-12-27 → 2026-12-29). Data, history and idempotency keys are kept across restarts; the seed is loaded only into an empty database.

Configuration (`application.properties`, environment variables, or `--name=value` on the command line):

| Property | Default | Meaning |
| --- | --- | --- |
| `server.port` | `8080` | HTTP port |
| `spring.datasource.url` / `.username` / `.password` | `jdbc:postgresql://localhost:5432/kakum_lodge`, `kakum_lodge`; the password is not in the repository but in the git-ignored `config/application.properties` | Database connection; environment variables `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD` |
| `lodge.seed.mode` | `if-empty` | `if-empty` seeds only an empty database; `none` never seeds |
| `lodge.idempotency.ttl` | `PT24H` | How long an `Idempotency-Key` is remembered (ISO-8601 duration). Must be positive, or the application refuses to start. |

## 3. Swagger UI and OpenAPI

- Swagger UI: <http://localhost:8080/swagger-ui.html> (redirects to `/swagger-ui/index.html`)
- OpenAPI JSON: <http://localhost:8080/v3/api-docs>

The document (info version 1.2.0) lists all 12 operations under `/api/v1` with their real status codes (200/201/204/400/404/409), the `ApiError` schema, the `Idempotency-Key` request header, the `Location` and `Idempotent-Replayed` response headers, `nights`/`totalPrice`, and the history endpoint.

## 4. Run the tests

The tests need PostgreSQL running and the `kakum_lodge_test` database (§1).

```bash
./mvnw test                 # all 184 tests (≈ 3 minutes)
./mvnw clean test           # from a clean build
```

Expected ending:

```
[INFO] Tests run: 184, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

### Individual tests

```bash
./mvnw test -Dtest=BookingTransactionTest                           # one class
./mvnw test -Dtest='BookingRulesApiTest#backToBackBookingsAreAccepted'   # one method
./mvnw test -Dtest='BookingServiceTest$StayLength'                  # one nested group
./mvnw test -Dtest='BookingConcurrencyTest,HttpConcurrencyRestAssuredTest'   # several classes
```

In PowerShell keep the single quotes around patterns containing `$` or `#`.

### How the test database is managed

- `src/test/resources/config/application.properties` points the tests at `kakum_lodge_test`, turns start-up seeding off (`lodge.seed.mode=none`) and sets the test-only `lodge.test.reset-database=true`. It also keeps the connection pool small (several Spring test contexts can be cached at once) and sets `synchronous_commit = off` on test connections, which makes the concurrency tests much faster and does not change locking.
- `support/ResetDatabaseListener`, registered for every test in `src/test/resources/META-INF/spring.factories`, truncates all tables, restarts the ids and reloads the seed before every Spring test method, so each test starts from cabins 1–3 and bookings 1–2. It does nothing unless `lodge.test.reset-database` is `true`, and skips contexts without a database (the `@WebMvcTest` slice). Before its first reset it takes a PostgreSQL advisory lock and holds it until the test JVM exits, so a second run against the same database (for example IntelliJ while Maven is running) waits for the first instead of failing it.
- `@DatabaseTest` (in `support`) is `@SpringBootTest(webEnvironment = NONE)` plus `ServiceFixture`, an injectable bean that gives a test the real services and repositories, a `MutableClock` in place of the system clock, `reset()` to reseed inside one test method (used between rounds of a race), and two lock probes: `isRowLockedElsewhere(table, id)`, which tries `SELECT … FOR UPDATE NOWAIT` from a second transaction, and `sessionsWaitingForALock()`, which counts sessions waiting in `pg_stat_activity`.
- Surefire loads Mockito's agent with `-javaagent` (see the POM), so the JVM prints no warning about a dynamically loaded agent.

### What the suite contains

| Kind | Classes (tests) | Spring context? |
| --- | --- | --- |
| Original regression tests (only their URLs changed, to `/api/v1`) | `BookingApiTest` (9), `CabinApiTest` (5) | MockMvc |
| Unit | `BookingOverlapTest` (15), `BookingPriceCalculatorTest` (7, including a weekend-surcharge `NightlyRatePolicy`), `BookingMapperTest` (3, including phone masking), `BadRequestExceptionTest` (3) | no |
| Repository, against PostgreSQL | `BookingRepositoryTest` (7, including the exclusion constraint refusing an overlap without the service check), `CabinRepositoryTest` (3), `BookingHistoryRepositoryTest` (6), `SeedDataTest` (3: reseeding, `if-empty` keeping data on restart, `if-empty` and `none` on an empty database) | `@DatabaseTest` |
| Service, against PostgreSQL | `BookingServiceTest` (24: Overlaps 6, Capacity 4, StayLength 4, Pricing 5, History 5), `BookingLocksTest` (5: which rows each write locks, refusal outside a transaction), `BookingTransactionTest` (4: a history failure rolls back create, update and cancel; a rolled-back keyed creation stores no key), `IdempotencyRegistryTest` (11, including keys surviving a restart), `AvailabilityServiceTest` (8) | `@DatabaseTest` |
| Concurrency | `BookingConcurrencyTest` (9) | `@DatabaseTest` |
| API integration | `BookingRulesApiTest` (10), `BookingIdempotencyApiTest` (7), `BookingHistoryAndPricingApiTest` (8, including phone masking in history), `ErrorContractApiTest` (13, including YAML → 415, Accept YAML → 406 and empty bodies naming every missing field), `InputLimitsApiTest` (7, including phone characters, rates above 0 and two-decimal rates), `UnexpectedErrorApiTest` (1, a `@WebMvcTest` slice with a mocked `BookingService` that throws), `CabinAvailabilityApiTest` (9, including the literal-path precedence), `ApiVersioningTest` (3: every resource under `/api/v1`, unversioned paths and `/api/v2` are 404, OpenAPI lists only v1 paths), `OpenApiDocumentationTest` (1), `OpenApiSnapshotTest` (1, the committed `docs/openapi.json` matches the generated spec) | MockMvc |
| Real HTTP concurrency | `HttpConcurrencyRestAssuredTest` (2) | embedded Tomcat on a random port + REST Assured |

## 5. How the concurrency tests work

- **Start together.** `support/ConcurrentRunner.runTogether` submits every task to a thread pool; each task signals "ready" and then waits on a shared start latch, so all threads begin the race at the same moment. Each task's result or exception is collected as an `Outcome`.
- **No sleeps.** Nothing waits a fixed time. Every wait is bounded (30 s) and fails the test with a timeout instead of hanging; pools are shut down in `finally`.
- **Many rounds.** A single passing race proves little, so `BookingConcurrencyTest` repeats each race 100 times with 16 threads, reseeding the database before each round, and the HTTP test repeats 20 rounds of 12 parallel HTTP requests.
- **Assert on final state.** Tests read the database afterwards: exactly one booking stored for overlapping requests, no two bookings in a cabin overlap, the right cabin after concurrent moves, one booking and one CREATED event for concurrent same-key requests.
- **Deadlock detection.** Opposite-order multi-cabin moves must all finish within the bounded wait.
- **Deterministic interleavings.** Some orderings are too rare to hit by chance, so they are forced:
  - `BookingConcurrencyTest.aCapacityCutWaitsForAnUnfinishedBookingAndThenRefusesToOverbook` holds an uncommitted booking for 5 guests in cabin 3 (its transaction holds the cabin's row lock), sends a cut to 2 beds, checks through `pg_stat_activity` that the cut is waiting for a lock, then commits the booking and expects the cut to be refused with 409.
  - `BookingLocksTest` checks, from a second transaction with `NOWAIT`, which cabin and booking rows are locked while each kind of write runs, and that they are released at commit.
- **Evidence the tests can fail.** Removing the cabin lock from `CabinService.update` makes the deterministic capacity test fail, and letting a cancellation commit despite a failed history write makes `BookingTransactionTest` fail. Each experiment was reverted. (The earlier in-memory design was checked the same way during Phases 2–4.)

To repeat the concurrency and locking tests yourself:

```bash
for i in 1 2 3; do
  ./mvnw -q test -Dtest='BookingConcurrencyTest,BookingLocksTest,BookingTransactionTest,IdempotencyRegistryTest,HttpConcurrencyRestAssuredTest' || echo "run $i FAILED"
done
```

## 6. Example requests and expected responses

The examples assume the seed state: a newly created, empty `kakum_lodge` database that the first start has seeded. On a database that already holds other data, ids differ. Timestamps will differ.

**List cabins**

```bash
curl -i http://localhost:8080/api/v1/cabins
```
```
HTTP/1.1 200
[{"id":1,"name":"Canopy","sleeps":2,"nightlyRate":650.00},{"id":2,"name":"Riverside","sleeps":4,"nightlyRate":900.00},{"id":3,"name":"Forest Family","sleeps":6,"nightlyRate":1200.00}]
```

**Create a booking with an Idempotency-Key**

```bash
curl -i -X POST http://localhost:8080/api/v1/bookings \
  -H "Content-Type: application/json" -H "Idempotency-Key: demo-key-1" \
  -d '{"cabinId":3,"checkIn":"2027-03-01","checkOut":"2027-03-04","guests":4,"guestName":"Ama Mensah","phone":"0241234567"}'
```
```
HTTP/1.1 201
Location: http://localhost:8080/api/v1/bookings/3
{"id":3,"cabinId":3,"checkIn":"2027-03-01","checkOut":"2027-03-04","guests":4,"guestName":"Ama Mensah","phone":"0241234567","nights":3,"totalPrice":3600.00}
```

**Send exactly the same request again (a retry)** → same status, `Location` and body, nothing new created. This also works after restarting the application, because the key is stored in the database:

```
HTTP/1.1 201
Location: http://localhost:8080/api/v1/bookings/3
Idempotent-Replayed: true
{"id":3, … "nights":3,"totalPrice":3600.00}
```

**Same key, different body** (e.g. another guest name):

```
HTTP/1.1 409
{"timestamp":"…","status":409,"error":"Conflict","message":"Idempotency-Key has already been used with a different request","fields":{}}
```

**Overlapping stay in the same cabin** (2027-03-03 → 2027-03-05, no key):

```
HTTP/1.1 409
{"timestamp":"…","status":409,"error":"Conflict","message":"Cabin 3 is already booked from 2027-03-01 to 2027-03-04","fields":{}}
```

**Back-to-back stay** (check-in on the other booking's check-out day, 2027-03-04 → 2027-03-06) is accepted:

```
HTTP/1.1 201
{"id":4,"cabinId":3,"checkIn":"2027-03-04","checkOut":"2027-03-06","guests":2, … "nights":2,"totalPrice":2400.00}
```

**Too many guests** (3 guests in cabin 1, which sleeps 2):

```
HTTP/1.1 400
{"timestamp":"…","status":400,"error":"Bad Request","message":"Too many guests for cabin 1","fields":{"guests":"must not exceed the cabin's capacity of 2"}}
```

**Stay longer than 365 nights** (2027-01-01 → 2207-01-01):

```
HTTP/1.1 400
{"timestamp":"…","status":400,"error":"Bad Request","message":"Stay is too long","fields":{"checkOut":"must be at most 365 nights after check-in"}}
```

**A rate change does not alter existing bookings**

```bash
curl -i -X PUT http://localhost:8080/api/v1/cabins/3 -H "Content-Type: application/json" \
  -d '{"name":"Forest Family","sleeps":6,"nightlyRate":1500.00}'
curl -i http://localhost:8080/api/v1/bookings/3        # still "totalPrice":3600.00
```

**Changing the dates re-prices at the current rate** (2 nights × 1500.00):

```bash
curl -i -X PUT http://localhost:8080/api/v1/bookings/3 -H "Content-Type: application/json" \
  -d '{"cabinId":3,"checkIn":"2027-03-01","checkOut":"2027-03-03","guests":4,"guestName":"Ama Mensah","phone":"0241234567"}'
```
```
HTTP/1.1 200
{"id":3, … "checkOut":"2027-03-03", … "nights":2,"totalPrice":3000.00}
```

**Cancel, then read history**

```bash
curl -i -X DELETE http://localhost:8080/api/v1/bookings/3      # 204
curl -i http://localhost:8080/api/v1/bookings/3                # 404 "Booking 3 not found"
curl -i http://localhost:8080/api/v1/bookings/3/history        # 200
```
```
[{"eventId":1,"bookingId":3,"type":"CREATED","occurredAt":"…","before":null,"after":{… "totalPrice":3600.00}},
 {"eventId":3,"bookingId":3,"type":"UPDATED","occurredAt":"…","before":{… "checkOut":"2027-03-04" …},"after":{… "checkOut":"2027-03-03" …}},
 {"eventId":4,"bookingId":3,"type":"CANCELLED","occurredAt":"…","before":{… "totalPrice":3000.00},"after":null}]
```

Event ids come from one identity column shared by all bookings (event 2 above belongs to booking 4). They are unique and follow each booking's order of changes; across bookings they are not guaranteed to be in order or free of gaps.

**Unversioned path**

```
GET /api/cabins → 404 (only /api/v1/... exists)
```

**Invalid id**

```
GET /api/v1/bookings/abc → 400 {"message":"Invalid request","fields":{"id":"must be a valid Long"}, …}
```

**Cabin that still has bookings**

```
DELETE /api/v1/cabins/2 → 409 {"message":"Cabin 2 has active bookings and cannot be deleted", …}
```

**Cabin capacity cut below an existing booking** (seed booking 1 has 3 guests in cabin 2)

```
PUT /api/v1/cabins/2 {"name":"Riverside","sleeps":2,"nightlyRate":900.00}
→ 409 {"message":"Cabin 2 has a booking for 3 guests; sleeps cannot be lower than 3", …}
```

**Availability search** (seed booking 1 holds cabin 2 for 2026-12-20..23)

```
GET /api/v1/cabins/available?checkIn=2026-12-21&checkOut=2026-12-22&guests=4
→ 200 [{"cabinId":3,"name":"Forest Family","sleeps":6,"nights":1,"totalPrice":1200.00}]

GET /api/v1/cabins/available?checkOut=2027-01-11
→ 400 {"message":"Invalid request","fields":{"checkIn":"is required"}, …}

GET /api/v1/cabins/available?checkIn=2027-1-8&checkOut=2027-01-11
→ 400 {"message":"Invalid request","fields":{"checkIn":"must be a date in YYYY-MM-DD format"}, …}
```

### PowerShell equivalents

```powershell
$body = '{"cabinId":3,"checkIn":"2027-03-01","checkOut":"2027-03-04","guests":4,"guestName":"Ama Mensah","phone":"0241234567"}'
$r = Invoke-WebRequest -Method Post -Uri http://localhost:8080/api/v1/bookings -ContentType 'application/json' -Headers @{ 'Idempotency-Key' = 'demo-key-1' } -Body $body
$r.StatusCode; $r.Headers['Location']; $r.Headers['Idempotent-Replayed']; $r.Content
```

`Invoke-WebRequest` throws on 4xx; read the error body with `$_.ErrorDetails.Message` in a `try/catch`.

## 7. Known environment pitfalls

- **Wrong JDK.** If `./mvnw -v` reports a JDK other than 21, set `JAVA_HOME` to a JDK 21 installation.
- **PostgreSQL not running, or the database missing.** The application and every Spring test fail at start-up with a connection error (`Connection refused`, `database "kakum_lodge_test" does not exist` or `password authentication failed for user "kakum_lodge"`). Start PostgreSQL and create the role and databases (§1).
- **Too many connections.** Each cached Spring test context keeps its own small pool. If PostgreSQL's `max_connections` has been lowered far below its default of 100, the suite can run out of connections.
- **Shared `target/` folder.** An IDE (VS Code Java, IntelliJ) or another build running in the same folder can delete or rewrite `target/classes` mid-run, producing errors such as `Unable to find a @SpringBootConfiguration` or `ClassNotFoundException`. This happened during Phase 4 in a OneDrive-synced folder. Stop the other build, or run `./mvnw clean test` when nothing else is building. Two builds running the tests at once also share `kakum_lodge_test` and would wipe each other's data.

## 8. What the tests do not cover

Stated plainly, so nobody reads more into a green build than it proves:

- **Multiple application instances.** Locks, the overlap constraint and idempotency keys live in PostgreSQL, so they apply across instances, and the concurrency tests use many parallel connections, which is what several instances would be. No test starts two application instances.
- **Restarts.** Restarts are simulated (a new `IdempotencyRegistry` over the same database, `SeedData` running again in `if-empty` mode). A real restart of the jar against the development database was checked by hand: bookings, history and idempotency replay survived it.
- **Real network failures.** A retry is simulated by sending the same request again (including concurrently over real HTTP). No test drops a connection mid-response or uses a client with real timeouts.
- **Races are evidence, not proof.** The concurrency and locking test classes repeat each race many times and passed three repeated runs, and removing a lock makes the corresponding test fail. That shows the coordination works and is tested; it cannot prove that no interleaving anywhere is wrong. The exclusion constraint is a backstop for overlaps, tested directly in `BookingRepositoryTest`.
- **Deadlock handling.** The mapping of a PostgreSQL deadlock or lock failure to 409 is not exercised by a test; the lock order is meant to prevent it.
- **Availability search under concurrent writes.** The search is a lock-free snapshot by design. No test races a search against bookings; the guarantee that matters (no double-booking when the quoted cabin is then booked) is enforced and tested on the booking side.
- **A real history failure.** The rollback path is tested by making `BookingHistoryRepository` throw (a Mockito spy), not with a genuine database failure; the rollback itself is real.
- **Load and memory.** No load or soak tests: availability searches read all bookings, and history and idempotency rows grow until deleted.
- **Rarer framework errors.** `405`, `406`, `415`, unknown URLs and an unexpected `500` are tested; other framework errors go through the same generic branch but have no test of their own.
- **Event-id ordering across bookings.** Tests check that concurrent appends get unique ids and that each booking's events are in id order. There is no global order guarantee to test.
- **Context restarts.** The original `CabinApiTest` and `BookingApiTest` restart the Spring context after every test (`@DirtiesContext`), which slows the suite. Apart from their URLs they are left unchanged on purpose: the brief keeps the original tests as the compatibility guarantee. Several of the newer API tests use the same isolation.
- **Deliberately allowed inputs.** Past check-in dates are accepted, so nothing tests their rejection.
- **Security.** There is no authentication or authorisation, so there is nothing to test beyond input rules and the masking of phone numbers in history.
- **Swagger UI rendering.** The OpenAPI JSON is tested; the Swagger UI page itself was checked by hand only.
