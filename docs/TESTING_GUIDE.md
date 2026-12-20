# Testing Guide

How to build, run and test the Kakum Lodge Cabins API, and what to expect.

## 1. Prerequisites

| Tool | Version | Notes |
| --- | --- | --- |
| JDK | **21** | The POM sets `<java.version>21</java.version>`. Maven uses the JDK in `JAVA_HOME`, which may differ from the `java` on your `PATH`; check with `./mvnw -v`. |
| Maven | 3.10.1 via the wrapper | No Maven install is needed. `./mvnw` (macOS/Linux/Git Bash) or `mvnw.cmd` (Windows) downloads Maven 3.10.1 from Maven Central on first use and caches it in `~/.m2/wrapper`. An installed Maven 3.9+ also works (`mvn` instead of `./mvnw`). |
| Network | First build only | To download Maven and the dependencies. After that, `-o` (offline) works. |
| curl | optional | For the example requests. On Windows PowerShell use `curl.exe` or the `Invoke-WebRequest` examples below. |

Check the toolchain:

```bash
./mvnw -v          # expect: Apache Maven 3.10.1 … Java version: 21
```

## 2. Run the application

```bash
./mvnw spring-boot:run                                              # http://localhost:8080
./mvnw spring-boot:run -Dspring-boot.run.arguments=--server.port=8081   # another port
```

Windows: `mvnw.cmd spring-boot:run`.

The application starts with seed data: cabins 1 Canopy (sleeps 2, 650.00), 2 Riverside (sleeps 4, 900.00), 3 Forest Family (sleeps 6, 1200.00); bookings 1 (cabin 2, 2026-12-20 → 2026-12-23) and 2 (cabin 1, 2026-12-27 → 2026-12-29). Everything is in memory and resets on restart.

Configuration (`application.properties` or `--name=value` on the command line):

| Property | Default | Meaning |
| --- | --- | --- |
| `server.port` | `8080` | HTTP port |
| `lodge.idempotency.ttl` | `PT24H` | How long an `Idempotency-Key` is remembered (ISO-8601 duration). Must be positive, or the application refuses to start. |

## 3. Swagger UI and OpenAPI

- Swagger UI: <http://localhost:8080/swagger-ui.html> (redirects to `/swagger-ui/index.html`)
- OpenAPI JSON: <http://localhost:8080/v3/api-docs>

The document lists all 12 operations with their real status codes (200/201/204/400/404/409), the `ApiError` schema, the `Idempotency-Key` request header, the `Location` and `Idempotent-Replayed` response headers, `nights`/`totalPrice`, and the history endpoint.

## 4. Run the tests

```bash
./mvnw test                 # all 180 tests (≈ 1 minute)
./mvnw clean test           # from a clean build
```

Expected ending:

```
[INFO] Tests run: 180, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

### Individual tests

```bash
./mvnw test -Dtest=LockRetryTest                                    # one class
./mvnw test -Dtest='BookingRulesApiTest#backToBackBookingsAreAccepted'   # one method
./mvnw test -Dtest='BookingServiceTest$StayLength'                  # one nested group
./mvnw test -Dtest='BookingConcurrencyTest,HttpConcurrencyRestAssuredTest'   # several classes
```

In PowerShell keep the single quotes around patterns containing `$` or `#`.

### What the suite contains

| Kind | Classes (tests) | Spring context? |
| --- | --- | --- |
| Original regression tests (unchanged since the baseline) | `BookingApiTest` (9), `CabinApiTest` (5) | MockMvc |
| Unit | `BookingOverlapTest` (15), `BookingPriceCalculatorTest` (7, including a weekend-surcharge `NightlyRatePolicy`), `BookingMapperTest` (3, including phone masking), `CabinLockRegistryTest` (6), `IdempotencyRegistryTest` (10), `BookingHistoryRepositoryTest` (6), `BookingRepositoryTest` (4: cabin index, concurrent ids), `CabinRepositoryTest` (2), `BadRequestExceptionTest` (3), `SeedDataTest` (1) | no |
| Service (real components wired by hand in `support/ServiceFixture`) | `BookingServiceTest` (26: Overlaps 6, Capacity 4, StayLength 4, Pricing 5, History 6, Compensation 1), `LockRetryTest` (3), `BookingLocksTest` (4: which cabin locks each write takes), `AvailabilityServiceTest` (8) | no |
| Concurrency | `BookingConcurrencyTest` (9) | no |
| API integration | `BookingRulesApiTest` (10), `BookingIdempotencyApiTest` (7), `BookingHistoryAndPricingApiTest` (8, including phone masking in history), `ErrorContractApiTest` (13, including YAML → 415, Accept YAML → 406 and empty bodies naming every missing field), `InputLimitsApiTest` (7, including phone characters, rates above 0 and two-decimal rates), `UnexpectedErrorApiTest` (1, a `@WebMvcTest` slice with a mocked `BookingService` that throws), `CabinAvailabilityApiTest` (9, including the literal-path precedence), `OpenApiDocumentationTest` (1), `OpenApiSnapshotTest` (1, the committed `docs/openapi.json` matches the generated spec) | MockMvc |
| Real HTTP concurrency | `HttpConcurrencyRestAssuredTest` (2) | embedded Tomcat on a random port + REST Assured |

## 5. How the concurrency tests work

- **Start together.** `support/ConcurrentRunner.runTogether` submits every task to a thread pool; each task signals "ready" and then waits on a shared start latch, so all threads begin the race at the same moment. Each task's result or exception is collected as an `Outcome`.
- **No sleeps.** Nothing waits a fixed time. Every wait is bounded (30 s) and fails the test with a timeout instead of hanging; pools are shut down in `finally`.
- **Many rounds.** A single passing race proves little, so `BookingConcurrencyTest` repeats each race 100 times with 16 threads on fresh state, and the HTTP test repeats 20 rounds of 12 parallel HTTP requests.
- **Assert on final state.** Tests check the repository afterwards: exactly one booking stored for overlapping requests, no two bookings in a cabin overlap, the right cabin after concurrent moves, one booking and one CREATED event for concurrent same-key requests.
- **Deadlock detection.** Opposite-order multi-cabin moves must all finish within the bounded wait.
- **Deterministic interleavings.** Some orderings are too rare to hit by chance, so they are forced:
  - `LockRetryTest` moves the booking to another cabin exactly between the unlocked read and the lock, proving that update/cancel retry under the correct lock and give up with 409 after 10 attempts.
  - `BookingConcurrencyTest.aCabinRateUpdateWaitsWhileAnotherWriteHoldsTheCabinLock` holds cabin 2's lock and proves a rate update waits for it.
- **Evidence the tests can fail.** During Phases 2–4, removing each piece of coordination (all cabin locks, the idempotency lock, the rate-update lock, the re-check, `addSuppressed`) made the corresponding tests fail; each experiment was reverted.

To repeat the concurrency tests yourself:

```bash
for i in 1 2 3 4 5 6 7 8 9 10; do
  ./mvnw -q test -Dtest='BookingConcurrencyTest,LockRetryTest,HttpConcurrencyRestAssuredTest,CabinLockRegistryTest,IdempotencyRegistryTest' || echo "run $i FAILED"
done
```

## 6. Example requests and expected responses

Run against a freshly started application (ids depend on order). Responses below were captured from the running application; timestamps will differ.

**List cabins**

```bash
curl -i http://localhost:8080/api/cabins
```
```
HTTP/1.1 200
[{"id":1,"name":"Canopy","sleeps":2,"nightlyRate":650.00},{"id":2,"name":"Riverside","sleeps":4,"nightlyRate":900.00},{"id":3,"name":"Forest Family","sleeps":6,"nightlyRate":1200.00}]
```

**Create a booking with an Idempotency-Key**

```bash
curl -i -X POST http://localhost:8080/api/bookings \
  -H "Content-Type: application/json" -H "Idempotency-Key: demo-key-1" \
  -d '{"cabinId":3,"checkIn":"2027-03-01","checkOut":"2027-03-04","guests":4,"guestName":"Ama Mensah","phone":"0241234567"}'
```
```
HTTP/1.1 201
Location: http://localhost:8080/api/bookings/3
{"id":3,"cabinId":3,"checkIn":"2027-03-01","checkOut":"2027-03-04","guests":4,"guestName":"Ama Mensah","phone":"0241234567","nights":3,"totalPrice":3600.00}
```

**Send exactly the same request again (a retry)** → same status, `Location` and body, nothing new created:

```
HTTP/1.1 201
Location: http://localhost:8080/api/bookings/3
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
curl -i -X PUT http://localhost:8080/api/cabins/3 -H "Content-Type: application/json" \
  -d '{"name":"Forest Family","sleeps":6,"nightlyRate":1500.00}'
curl -i http://localhost:8080/api/bookings/3        # still "totalPrice":3600.00
```

**Changing the dates re-prices at the current rate** (2 nights × 1500.00):

```bash
curl -i -X PUT http://localhost:8080/api/bookings/3 -H "Content-Type: application/json" \
  -d '{"cabinId":3,"checkIn":"2027-03-01","checkOut":"2027-03-03","guests":4,"guestName":"Ama Mensah","phone":"0241234567"}'
```
```
HTTP/1.1 200
{"id":3, … "checkOut":"2027-03-03", … "nights":2,"totalPrice":3000.00}
```

**Cancel, then read history**

```bash
curl -i -X DELETE http://localhost:8080/api/bookings/3      # 204
curl -i http://localhost:8080/api/bookings/3                # 404 "Booking 3 not found"
curl -i http://localhost:8080/api/bookings/3/history        # 200
```
```
[{"eventId":1,"bookingId":3,"type":"CREATED","occurredAt":"…","before":null,"after":{… "totalPrice":3600.00}},
 {"eventId":3,"bookingId":3,"type":"UPDATED","occurredAt":"…","before":{… "checkOut":"2027-03-04" …},"after":{… "checkOut":"2027-03-03" …}},
 {"eventId":4,"bookingId":3,"type":"CANCELLED","occurredAt":"…","before":{… "totalPrice":3000.00},"after":null}]
```

Event ids are global across bookings (event 2 above belongs to booking 4).

**Invalid id**

```
GET /api/bookings/abc → 400 {"message":"Invalid request","fields":{"id":"must be a valid Long"}, …}
```

**Cabin that still has bookings**

```
DELETE /api/cabins/2 → 409 {"message":"Cabin 2 has active bookings and cannot be deleted", …}
```

**Cabin capacity cut below an existing booking** (seed booking 1 has 3 guests in cabin 2)

```
PUT /api/cabins/2 {"name":"Riverside","sleeps":2,"nightlyRate":900.00}
→ 409 {"message":"Cabin 2 has a booking for 3 guests; sleeps cannot be lower than 3", …}
```

**Availability search** (seed booking 1 holds cabin 2 for 2026-12-20..23)

```
GET /api/cabins/available?checkIn=2026-12-21&checkOut=2026-12-22&guests=4
→ 200 [{"cabinId":3,"name":"Forest Family","sleeps":6,"nights":1,"totalPrice":1200.00}]

GET /api/cabins/available?checkOut=2027-01-11
→ 400 {"message":"Invalid request","fields":{"checkIn":"is required"}, …}

GET /api/cabins/available?checkIn=2027-1-8&checkOut=2027-01-11
→ 400 {"message":"Invalid request","fields":{"checkIn":"must be a date in YYYY-MM-DD format"}, …}
```

### PowerShell equivalents

```powershell
$body = '{"cabinId":3,"checkIn":"2027-03-01","checkOut":"2027-03-04","guests":4,"guestName":"Ama Mensah","phone":"0241234567"}'
$r = Invoke-WebRequest -Method Post -Uri http://localhost:8080/api/bookings -ContentType 'application/json' -Headers @{ 'Idempotency-Key' = 'demo-key-1' } -Body $body
$r.StatusCode; $r.Headers['Location']; $r.Headers['Idempotent-Replayed']; $r.Content
```

`Invoke-WebRequest` throws on 4xx; read the error body with `$_.ErrorDetails.Message` in a `try/catch`.

## 7. Known environment pitfalls

- **Wrong JDK.** If `./mvnw -v` reports a JDK other than 21, set `JAVA_HOME` to a JDK 21 installation.
- **Shared `target/` folder.** An IDE (VS Code Java, IntelliJ) or another build running in the same folder can delete or rewrite `target/classes` mid-run, producing errors such as `Unable to find a @SpringBootConfiguration` or `ClassNotFoundException`. This happened during Phase 4 in a OneDrive-synced folder. Stop the other build, or run `./mvnw clean test` when nothing else is building. The final Phase 4 results were taken from a copy of the repository outside the synced folder for that reason.

## 8. What the tests do not cover

Stated plainly, so nobody reads more into a green build than it proves:

- **Restarts and multiple instances.** Everything is in memory and coordinated with JVM-local locks, so
  nothing tests durability or two application instances; the design does not support them.
- **Real network failures.** A retry is simulated by sending the same request again (including concurrently
  over real HTTP). No test drops a connection mid-response or uses a client with real timeouts.
- **Races are evidence, not proof.** The concurrency tests repeat each race many times and passed 10 of 10
  repeated runs, and removing each lock makes them fail. That shows the coordination works and is tested; it
  cannot prove that no interleaving anywhere is wrong.
- **Availability search under concurrent writes.** The search is a lock-free snapshot by design. No test
  races a search against bookings; the guarantee that matters (no double-booking when the quoted cabin is
  then booked) is enforced and tested on the booking side.
- **A real history failure.** The undo-on-failure path is tested with a substituted repository that throws,
  not with a genuine storage failure.
- **Load and memory.** No load or soak tests: availability searches scan all bookings, the idempotency registry and history
  grow until expiry or forever respectively, and stripe contention between unrelated keys is untested.
- **Rarer framework errors.** `405`, `406`, `415`, unknown URLs and an unexpected `500` are tested; other
  framework errors go through the same generic branch but have no test of their own.
- **Event-id ordering under concurrency.** The test checks that concurrent appends get unique ids with no gaps
  and that each booking's events are in id order. That ids follow the global append order comes from the single
  append lock and is reasoned, not proven by a test.
- **Context restarts.** The original `CabinApiTest` and `BookingApiTest` restart the Spring context after every
  test (`@DirtiesContext`), which slows the suite. They are left unchanged on purpose: the brief keeps the
  original tests as the compatibility guarantee. The new API tests use the same isolation for simplicity.
- **Deliberately allowed inputs.** Past check-in dates are accepted, so nothing tests their rejection.
- **Security.** There is no authentication or authorisation, so there is nothing to test beyond input rules
  and the masking of phone numbers in history.
- **Swagger UI rendering.** The OpenAPI JSON is tested; the Swagger UI page itself was checked by hand only.
