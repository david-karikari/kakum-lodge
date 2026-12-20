# Kakum Lodge Cabins API — Existing System Assessment (Phase 0)

| | |
| --- | --- |
| **Date** | 2026-12-20 |
| **Scope** | Read-only investigation of the starter repository before any implementation |
| **Changes made to the project** | This document only. No Java source, test, dependency, configuration or build file was modified. Running the tests created the gitignored `target/` build directory. |

Every finding below is labelled with how it was established:

- **[Code]** — read directly from the source file cited.
- **[Run]** — observed by running the test suite or by sending real HTTP requests to the running application (see §11).
- **[Inferred]** — a reasoned conclusion from code that was not exercised at runtime. These are stated as risks, not as confirmed defects.

---

## 1. Executive Summary

The starter is a small, cleanly layered Spring Boot 4.1.2 / Java 21 REST API with two resources (cabins and bookings), in-memory storage, record-based DTOs with Bean Validation, immutable domain classes and a global exception handler. It builds, and **all 14 existing tests pass** (`BUILD SUCCESS`).

The structure is sound, but none of the lab's core booking rules exist yet:

| # | Requirement | Status |
| --- | --- | --- |
| 1 | Prevent overlapping bookings for the same cabin | **NOT IMPLEMENTED** — overlapping booking accepted with `201` [Run] |
| 2 | Booking creation safe against repeated network requests | **NOT IMPLEMENTED** — identical POST twice created two bookings [Run] |
| 3 | Preserve booking history | **NOT IMPLEMENTED** — `DELETE` hard-deletes; `PUT` overwrites [Code][Run] |
| 4 | Support future seasonal pricing without redesign | **NOT IMPLEMENTED** — no pricing logic exists at all [Code] |
| 5 | Preserve existing endpoint compatibility | **IMPLEMENTED (baseline)** — 14 contract tests green; must stay so [Run] |
| 6 | Appropriate HTTP statuses and consistent error responses | **PARTIALLY IMPLEMENTED** — two different error body shapes; no `409` [Run] |

Other confirmed defects: guest count is never checked against cabin capacity, past dates are accepted, and deleting a cabin leaves orphaned bookings. The OpenAPI document is auto-generated only and misstates success codes.

---

## 2. Technology Stack

Source: [pom.xml](../pom.xml), [application.properties](../src/main/resources/application.properties).

| Item | Value | Notes |
| --- | --- | --- |
| Java | `21` (`<java.version>`) | Maven ran on JDK 21 from `JAVA_HOME` (`C:\java\jdk\jdk-21`). The `java` on `PATH` is JDK 25 — a possible source of confusion. |
| Spring Boot | `4.1.2` (parent) | README says "Spring Boot 4.1". |
| Web | `spring-boot-starter-webmvc` | Servlet stack (Spring MVC), embedded Tomcat. |
| Validation | `spring-boot-starter-validation` | Jakarta Bean Validation (Hibernate Validator). |
| OpenAPI | `springdoc-openapi-starter-webmvc-ui` `3.1.1` | Swagger UI at `/swagger-ui.html`, spec at `/v3/api-docs`. |
| Test | `spring-boot-starter-test`, `spring-boot-starter-webmvc-test` | JUnit 5, MockMvc, Hamcrest, AssertJ. |
| Test | `rest-assured` `6.0.1` | **Declared but unused** by any test. |
| JSON | Jackson (via Boot 4 — Jackson 3) | Not declared directly. |
| Persistence | None | In-memory `ConcurrentHashMap`; data resets on restart. |
| Build | Maven, `spring-boot-maven-plugin` | **No Maven wrapper** (`mvnw`) in the repo; `mvn` is not on `PATH` on this machine. |
| Config | `spring.application.name=cabins-api`, `server.port=8080`, `springdoc.swagger-ui.path=/swagger-ui.html` | No profiles. |

---

## 3. Repository Structure

```
kakum-lodge/
├── .gitignore
├── README.md
├── pom.xml
└── src/
    ├── main/
    │   ├── java/com/kakum/lodge/
    │   │   ├── LodgeApiApplication.java          @SpringBootApplication entry point
    │   │   ├── controller/  BookingController, CabinController
    │   │   ├── dto/         BookingRequest, BookingResponse, CabinRequest, CabinResponse (records)
    │   │   ├── exception/   BadRequestException, NotFoundException
    │   │   ├── model/       Booking, Cabin (immutable classes)
    │   │   ├── repository/  BookingRepository, CabinRepository (in-memory)
    │   │   ├── service/     BookingService, CabinService
    │   │   └── web/         GlobalExceptionHandler (@RestControllerAdvice)
    │   └── resources/application.properties
    └── test/java/com/kakum/lodge/
        ├── BookingApiTest.java
        └── CabinApiTest.java
```

- 17 main Java files, 2 test classes, 1 properties file.
- **No lab brief in the repository.** The README defers to an external "lab brief"; this assessment uses the README and the six requirements supplied with the Phase 0 instructions.
- **Not a git repository.** `git rev-parse` → `fatal: not a git repository`. There is no branch, working-tree status or commit history to inspect. (Recommendation in §14.)
- No `docs/` folder existed before this document.

---

## 4. Existing Architecture

### 4.1 Request flow

Requests follow a strict Controller → Service → Repository path. Controllers deal only with HTTP; services hold rules and DTO↔model mapping; repositories hold storage.

```mermaid
sequenceDiagram
    autonumber
    participant C as Client (front desk)
    participant DS as DispatcherServlet
    participant BC as BookingController
    participant V as Bean Validation (@Valid)
    participant BS as BookingService
    participant CR as CabinRepository
    participant BR as BookingRepository
    participant EH as GlobalExceptionHandler

    C->>DS: POST /api/bookings (JSON)
    DS->>BC: Jackson → BookingRequest
    Note over DS: Malformed JSON / bad date / null guests<br/>→ Spring default 400 body (NOT ApiError)
    BC->>V: validate @NotNull/@Min/@NotBlank
    alt constraint violated
        V-->>EH: MethodArgumentNotValidException
        EH-->>C: 400 ApiError {fields:{...}}
    end
    BC->>BS: create(request)
    BS->>CR: existsById(cabinId)
    alt cabin missing
        BS-->>EH: NotFoundException
        EH-->>C: 404 ApiError
    end
    BS->>BS: checkOut.isAfter(checkIn)?
    alt not after
        BS-->>EH: BadRequestException
        EH-->>C: 400 ApiError
    end
    Note over BS: NO overlap check<br/>NO capacity check<br/>NO idempotency check<br/>NO price calculation
    BS->>BR: save(new Booking(null, ...))
    BR->>BR: id = sequence.incrementAndGet(); store.put(id, booking)
    BR-->>BS: saved Booking
    BS-->>BC: BookingResponse (record)
    BC-->>C: 201 Created + Location: /api/bookings/{id}
```

### 4.2 Dependency injection

Constructor injection everywhere, with `final` fields and no `@Autowired` on production code (Spring uses the single constructor):

```java
// src/main/java/com/kakum/lodge/service/BookingService.java:17-23
private final BookingRepository bookings;
private final CabinRepository cabins;

public BookingService(BookingRepository bookings, CabinRepository cabins) {
    this.bookings = bookings;
    this.cabins = cabins;
}
```

Same pattern in [BookingController.java:18-20](../src/main/java/com/kakum/lodge/controller/BookingController.java), [CabinController.java:18-20](../src/main/java/com/kakum/lodge/controller/CabinController.java), [CabinService.java:15-17](../src/main/java/com/kakum/lodge/service/CabinService.java). All beans are concrete classes discovered by component scanning (`@RestController`, `@Service`, `@Repository`). There are no interfaces and no `@Configuration` classes.

### 4.3 Separation of responsibilities

| Layer | Does | Assessment |
| --- | --- | --- |
| Controller | Maps URIs, triggers `@Valid`, builds `201` + `Location`, `204` | Good — thin, no business logic. |
| Service | Existence checks, date rule, model↔DTO mapping (`toResponse`) | Good. Mapping in the service is acceptable at this size. |
| Repository | ID generation, storage, sorting, filtering | Good, but seed data is hard-coded in constructors ([BookingRepository.java:20-23](../src/main/java/com/kakum/lodge/repository/BookingRepository.java), [CabinRepository.java:20-24](../src/main/java/com/kakum/lodge/repository/CabinRepository.java)), mixing fixture data with storage. |
| Exception handler | Maps three exception types to `ApiError` | Good for those types; incomplete coverage (§9). |

`BookingService` depends on `CabinRepository` directly rather than on `CabinService`. That is acceptable (it only needs existence), but cross-aggregate rules such as "can a cabin with bookings be deleted?" have no home today — `CabinService.delete` knows nothing about bookings.

### 4.4 Constructors and immutability

- **Domain models are immutable**: all fields `private final`, getters only, no setters ([Booking.java:5-32](../src/main/java/com/kakum/lodge/model/Booking.java), [Cabin.java:5-22](../src/main/java/com/kakum/lodge/model/Cabin.java)). Updates create a new instance and replace the map entry. This is a strength for thread safety.
- **DTOs are Java records** — immutable, concise.
- Gaps: models do not validate their own invariants (a `Booking` can be constructed with `checkOut` before `checkIn` or `guests = -5`; only the service checks). No `equals`/`hashCode`/`toString` on models (records would provide these). `GlobalExceptionHandler.ApiError` passes `Map.of()` / a `LinkedHashMap` that is not copied defensively — harmless here.

### 4.5 SOLID

| Principle | Assessment |
| --- | --- |
| **S**ingle Responsibility | Largely followed per layer. Repositories also seed data (minor). |
| **O**pen/Closed | Weak for upcoming changes: booking rules are a private `checkRequest` method ([BookingService.java:52-59](../src/main/java/com/kakum/lodge/service/BookingService.java)); adding overlap/capacity rules means editing it. Pricing has no extension point at all. |
| **L**iskov | Not applicable (no inheritance beyond `RuntimeException`). |
| **I**nterface Segregation | Not applicable (no interfaces). |
| **D**ependency Inversion | Not followed: services depend on concrete repository classes. Swapping storage (e.g. to JPA) or mocking in unit tests requires changing the service or using class mocks. Acceptable for a starter, worth noting. |

### 4.6 Collections

`ConcurrentHashMap<Long, T>` keyed by ID, with `AtomicLong` sequences. Reads sort `values()` by ID on every call and return an immutable `Stream.toList()`. `findByCabinId` sorts the whole store and then filters ([BookingRepository.java:29-31](../src/main/java/com/kakum/lodge/repository/BookingRepository.java)) — O(n log n) per call, fine at lodge scale, but there is no per-cabin index to support efficient overlap checks. See §7.

### 4.7 Concurrency

- **Individual operations are thread-safe**: `ConcurrentHashMap.put/get/remove` and `AtomicLong.incrementAndGet` are atomic; models are immutable, so readers never see half-built objects.
- **Compound operations are not atomic** [Inferred]:
  - `update` does `find(id)` then `save(...)` ([BookingService.java:39-45](../src/main/java/com/kakum/lodge/service/BookingService.java)). A concurrent `DELETE` between the two steps lets the `PUT` re-create the deleted booking (lost delete / resurrection). Same in `CabinService.update`.
  - `create` does `existsById(cabin)` then `save(...)`. A concurrent cabin delete produces a booking for a non-existent cabin.
  - Once an overlap check is added, a naive "read bookings → check → save" will let two simultaneous requests for the same dates both pass. **This is the main concurrency hazard for Phase 1**: the overlap check and the insert must be one atomic step per cabin.
- There are no locks, `synchronized` blocks, `compute*` calls or transactions anywhere.

---

## 5. Existing API Contract

All endpoints consume/produce `application/json`. Success bodies are listed in §6. "ApiError" means the custom body from `GlobalExceptionHandler`:
`{timestamp, status, error, message, fields}`. "Default error" means Spring Boot's built-in body: `{timestamp, status, error, path}` (no `message`, no `fields`) [Run].

### 5.1 Cabins — [CabinController.java](../src/main/java/com/kakum/lodge/controller/CabinController.java)

| Method & URI | Input | Success | Errors | Rules |
| --- | --- | --- | --- | --- |
| `GET /api/cabins` | — | `200` `CabinResponse[]` sorted by id | — | Seeded: 1 Canopy (sleeps 2, 650.00), 2 Riverside (4, 900.00), 3 Forest Family (6, 1200.00). |
| `GET /api/cabins/{id}` | path `id: Long` | `200` `CabinResponse` | `404` ApiError; non-numeric id → `400` default error | — |
| `POST /api/cabins` | body `CabinRequest` | `201` + `Location: /api/cabins/{id}` + `CabinResponse` | `400` ApiError with `fields`; malformed JSON → `400` default error | `name` not blank, `sleeps ≥ 1`, `nightlyRate` not null and `≥ 0.00` (zero accepted [Run]). Duplicate names allowed. |
| `PUT /api/cabins/{id}` | path + body `CabinRequest` | `200` `CabinResponse` | `404`, `400` as above | Full replacement. |
| `DELETE /api/cabins/{id}` | path | `204` no body | `404` ApiError | Hard delete. **Does not check for bookings** — bookings for the cabin remain, orphaned [Run]. |

### 5.2 Bookings — [BookingController.java](../src/main/java/com/kakum/lodge/controller/BookingController.java)

| Method & URI | Input | Success | Errors | Rules |
| --- | --- | --- | --- | --- |
| `GET /api/bookings` | optional query `cabinId: Long` | `200` `BookingResponse[]` sorted by id | non-numeric `cabinId` → `400` default error [Inferred] | Unknown `cabinId` returns `200 []`, not `404` [Run]. Seeded: 1 Efua Sarpong, cabin 2, 2026-12-20→23, 3 guests; 2 Kwame Owusu, cabin 1, 2026-12-27→29, 2 guests. |
| `GET /api/bookings/{id}` | path `id` | `200` `BookingResponse` | `404` ApiError; non-numeric → `400` default error [Run] | — |
| `POST /api/bookings` | body `BookingRequest` | `201` + `Location: /api/bookings/{id}` + `BookingResponse` | `400` ApiError (validation, or check-out not after check-in); `404` ApiError (unknown cabin); `400` default error (malformed JSON, bad date format, `guests` null or missing) [Run]; `415` wrong content type [Run] | Order: Bean Validation → cabin exists → `checkOut > checkIn`. **No** overlap, capacity, past-date or duplicate checks [Run]. |
| `PUT /api/bookings/{id}` | path + body `BookingRequest` | `200` `BookingResponse` | `404` (booking, checked first; then cabin), `400` as POST | Full replacement; may move the booking to another cabin. No overlap check. Previous values are lost. |
| `DELETE /api/bookings/{id}` | path | `204` no body | `404` ApiError (including second delete of same id [Run]) | Hard delete ("cancel" in the README). Booking disappears from all listings [Run]. |

Unsupported methods return `405` default error (e.g. `PATCH /api/bookings/1`) [Run].

### 5.3 OpenAPI documentation [Run]

`/v3/api-docs` (OpenAPI 3.1.0) and `/swagger-ui.html` both return `200`. The spec is purely auto-generated:

- Title `"OpenAPI definition"`, version `"v0"` — no `@OpenAPIDefinition`/`OpenAPI` bean, no descriptions or summaries.
- **Every operation documents only `200`** — `POST` actually returns `201`, `DELETE` returns `204`, and `400/404` with `ApiError` are undocumented.
- Operation IDs collide and get suffixed (`get`, `get_1`, `list_1`, `create_1`…), which hurts generated clients.
- Request schemas do reflect Bean Validation (`minimum: 1`, `minLength: 1`, `required` list).

---

## 6. Domain Model and DTO Assessment

| Type | Kind | Fields | Observations |
| --- | --- | --- | --- |
| `Cabin` | final-field class | `id, name, sleeps, nightlyRate: BigDecimal` | Immutable. One flat rate — no notion of date-dependent pricing. |
| `Booking` | final-field class | `id, cabinId, checkIn, checkOut, guests, guestName, phone` | Immutable. **No status** (active/cancelled), **no created/updated timestamps**, **no price/total**, **no idempotency key**. Guest data is embedded (no guest entity). Date semantics (is `checkOut` exclusive?) undocumented in code. |
| `CabinRequest` | record | `@NotBlank name`, `@Min(1) int sleeps`, `@NotNull @DecimalMin("0.00") nightlyRate` | `sleeps` is primitive `int`. `sleeps: 0` fails `@Min(1)` (sent by `rejectsAnInvalidCabin`). An omitted/`null` `sleeps` was not probed; by analogy with `guests` (below) it is likely rejected by Jackson with a default-format 400 [Inferred]. No upper bounds or name length limit. |
| `CabinResponse` | record | mirrors `Cabin` | — |
| `BookingRequest` | record | `@NotNull cabinId`, `@NotNull checkIn`, `@NotNull checkOut`, `@Min(1) int guests`, `@NotBlank guestName`, `@NotBlank phone` | No `@FutureOrPresent`, no cross-field date validator (done in service), no phone format, no max lengths. Omitted or `null` `guests` is rejected by Jackson **before** validation, giving a default-format 400 without field details [Run]. |
| `BookingResponse` | record | mirrors `Booking` | No status, price or timestamps — adding fields later is backward compatible for JSON clients; removing/renaming is not. |
| `ApiError` | nested record in `GlobalExceptionHandler` | `timestamp, status, error, message, fields` | Not an RFC 9457 `ProblemDetail`; no `path`. |

Mapping is hand-written in static `toResponse` methods ([BookingService.java:65-68](../src/main/java/com/kakum/lodge/service/BookingService.java), [CabinService.java:41-43](../src/main/java/com/kakum/lodge/service/CabinService.java)). Domain models are never exposed directly over HTTP — good.

---

## 7. Repository and Collection Assessment

| Aspect | Current | Suitability |
| --- | --- | --- |
| Store | `ConcurrentHashMap<Long, T>` | Good for id lookups and thread-safe single operations. |
| IDs | `AtomicLong` from 1, never reused | Good. Tests depend on the exact next id (`/api/bookings/3`, `/api/cabins/4`). |
| Ordering | sort by id on every `findAll()` | Fine at small n; a `ConcurrentSkipListMap` would give ordering for free. |
| Per-cabin queries | full scan + sort + filter | Adequate now; overlap checks will run on every create/update, so a per-cabin structure (e.g. `Map<Long, NavigableSet/List<Booking>>` or a sorted set by `checkIn`) would make both lookup and atomic check-and-insert simpler. |
| Delete | `store.remove(id)` | Physically removes data — incompatible with history requirement. |
| Save semantics | `put` — insert or overwrite | No optimistic versioning; update can resurrect a deleted record (§4.7). |
| Interface | none (concrete `@Repository` classes) | Limits substitution/mocking. |
| Seed data | hard-coded in constructors | Couples fixtures to storage; tests rely on it. |

---

## 8. Existing Business Rules

What the code **does** enforce [Code][Run]:

1. A booking must reference an existing cabin (create and update) → `404`.
2. `checkOut` must be strictly after `checkIn` (minimum one night) → `400`.
3. Field-level validation on both request DTOs → `400` with `fields`.
4. Update/delete/get of an unknown id → `404`.
5. Resource IDs are server-assigned and monotonically increasing.

What the code **does not** enforce (each confirmed by a live request returning `201`/`204` [Run]):

| Missing rule | Evidence |
| --- | --- |
| No overlapping bookings per cabin | Cabin 2 booked 2026-12-20→23; POST cabin 2, 2026-12-21→22 → `201` (id 3). |
| Idempotent creation | Two identical POSTs → ids 4 and 5. |
| Guests ≤ cabin `sleeps` | Canopy (sleeps 2) booked for 20 guests → `201`. |
| No bookings in the past | Check-in 2020-01-01 → `201`. |
| Cabin with bookings cannot be deleted (or bookings handled) | `DELETE /api/cabins/1` → `204`; `GET /api/bookings?cabinId=1` still returns 3 bookings for a cabin that no longer exists. |
| Booking history | `DELETE /api/bookings/1` → `204`; booking absent from every listing; second delete → `404`. |
| Price calculation | No price field anywhere on `Booking`/`BookingResponse`. |
| Positive nightly rate | `nightlyRate: 0` accepted → `201` (may be intentional; `@DecimalMin("0.00")` is inclusive). |

---

## 9. Validation and Exception Handling

[GlobalExceptionHandler.java](../src/main/java/com/kakum/lodge/web/GlobalExceptionHandler.java) handles exactly three exception types:

| Exception | Status | Body |
| --- | --- | --- |
| `NotFoundException` | 404 | ApiError, `fields: {}` |
| `BadRequestException` | 400 | ApiError, `fields: {}` |
| `MethodArgumentNotValidException` | 400 | ApiError, `message: "Invalid request"`, `fields: {field: message}` |

Everything else falls through to Spring Boot's default error handling, which returns a **different JSON shape** with `path` but no `message`/`fields` [Run]:

| Trigger | Status | Body shape |
| --- | --- | --- |
| Malformed JSON (`HttpMessageNotReadableException`) | 400 | default |
| Invalid date format (`"01/03/2027"`) | 400 | default |
| `guests` null or missing (primitive `int`) | 400 | default |
| Non-numeric path id (`MethodArgumentTypeMismatchException`) | 400 | default |
| Unsupported method | 405 | default |
| Unsupported media type | 415 | default |
| Any unexpected `RuntimeException` | 500 | default [Inferred] |

**Confirmed defect:** error responses are inconsistent — clients must parse two formats, and the default format gives no human-readable reason for the 400s above.

Other observations:
- There is no `409 Conflict` path — needed for overlapping bookings and idempotency-key misuse.
- No `ConflictException` (or similar) type exists.
- Validation messages are Hibernate Validator defaults (e.g. "must not be null").
- Nothing is logged.

---

## 10. Existing Test Coverage

Two classes, 14 tests, all `@SpringBootTest` + `@AutoConfigureMockMvc` full-context tests driven through MockMvc. Both carry the comment *"The current contract … These tests must stay green."*

### 10.1 [BookingApiTest.java](../src/test/java/com/kakum/lodge/BookingApiTest.java) — 9 tests

| Test | Verifies |
| --- | --- |
| `listsBookings` | `GET` → 200, 2 items |
| `listsBookingsForACabin` | `?cabinId=2` → 1 item, guest "Efua Sarpong" |
| `createsABooking` | `POST` → 201, `Location` ends `/api/bookings/3`, body fields |
| `getsABooking` | `GET /1` → 200, guest name |
| `updatesABooking` | `PUT /2` → 200, id 2, guests 5 |
| `deletesABooking` | `DELETE /1` → 204, then `GET /1` → 404 |
| `refusesABookingForAnUnknownCabin` | cabin 99 → 404 |
| `refusesACheckOutThatIsNotAfterCheckIn` | same-day dates → 400 |
| `rejectsAnInvalidBooking` | missing dates / guests 0 / blank name → 400 with `fields.checkIn`, `fields.guests` |

### 10.2 [CabinApiTest.java](../src/test/java/com/kakum/lodge/CabinApiTest.java) — 5 tests

| Test | Verifies |
| --- | --- |
| `listsCabins` | 200, 3 items, first is "Canopy" |
| `createsACabin` | 201, `Location` ends `/api/cabins/4` |
| `updatesACabin` | `PUT /3` → 200, renamed |
| `deletesACabin` | 204, then 404 |
| `rejectsAnInvalidCabin` | 400 with `fields.name`, `fields.nightlyRate` |

### 10.3 Assessment

| Question | Answer |
| --- | --- |
| Do tests verify HTTP behaviour? | **Yes** — status codes, `Location` header, JSON paths, through the real MVC stack, validation and exception handler. |
| What is not tested? | `GET /api/cabins/{id}` success; `PUT`/`DELETE` on unknown ids; update with invalid body; error body shape (`status`, `error`, `message`); malformed JSON; non-numeric ids; empty list results; anything in §8's "missing rules" list. |
| Edge cases? | Few: only same-day check-out and unknown cabin. No boundary tests (adjacent stays, `guests == sleeps`), no past dates. |
| Concurrency? | **None.** |
| Isolated and repeatable? | **Yes, but expensively.** `@DirtiesContext(AFTER_EACH_TEST_METHOD)` rebuilds the Spring context for every test so the in-memory seed data resets. This is why tests take ~16 s for 14 cases. Tests are tightly coupled to seed data and to id sequencing (`/3`, `/4`). |
| Other | `rest-assured` dependency unused. No unit tests of services/repositories. No OpenAPI contract test. |

**Implication for later phases:** these 14 tests are the backward-compatibility contract. In particular, `createsABooking` books cabin 3 for 2027-01-08→11 and `updatesABooking` moves booking 2 to that same slot — neither overlaps the seed data, so an overlap rule will not break them. `deletesABooking` requires `GET` of a cancelled booking to return **404** — so if cancellation becomes a soft delete for history, `GET /api/bookings/{id}` must still treat cancelled bookings as not found (or history must be exposed through a new endpoint).

---

## 11. Baseline Test Results

### 11.1 Automated tests [Run]

Maven is not on `PATH` and the project has no wrapper. A Maven 3.10.1 distribution already cached in `~/.m2/wrapper/dists` (from another project) was used, offline:

```bash
~/.m2/wrapper/dists/apache-maven-3.10.1/<hash>/bin/mvn -o -B test
```

Environment reported by Maven: Apache Maven 3.10.1, Java 21 (`C:\java\jdk\jdk-21`).

```
[INFO] Tests run: 9, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 13.58 s -- in com.kakum.lodge.BookingApiTest
[INFO] Tests run: 5, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 2.746 s -- in com.kakum.lodge.CabinApiTest
[INFO] Tests run: 14, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

Exit code `0`. **14 / 14 passing.**

### 11.2 Live behaviour probe [Run]

To confirm the suspected gaps with evidence rather than code reading alone, the application was started temporarily with
`mvn -o spring-boot:run -Dspring-boot.run.arguments=--server.port=18080`, exercised with `curl`, then stopped. Results are cited throughout §5, §8 and §9. Summary:

| Request | Result |
| --- | --- |
| Overlapping booking, cabin 2 | `201` (defect) |
| Same POST twice | `201`, `201` → two bookings (defect) |
| 20 guests in a 2-sleeper | `201` (defect) |
| Check-in in 2020 | `201` (defect) |
| Malformed JSON / bad date / null guests | `400` default body (inconsistent) |
| `GET /api/bookings/abc` | `400` default body |
| `PATCH /api/bookings/1` | `405` default body |
| `text/plain` POST | `415` default body |
| `GET /api/bookings/999` | `404` ApiError |
| Delete booking twice | `204`, then `404` |
| Delete cabin 1 with bookings | `204`; bookings remain for cabin 1 (defect) |
| `?cabinId=999` | `200 []` |
| `/v3/api-docs`, `/swagger-ui.html` | `200` |

---

## 12. Confirmed Strengths

1. Clear, conventional layering (controller / service / repository / dto / model / exception / web).
2. Constructor injection with `final` fields throughout.
3. Immutable domain models and record DTOs; entities never leak over HTTP.
4. Correct REST semantics for the happy path: `201 Created` with `Location`, `204 No Content`, `404` for unknown ids.
5. Bean Validation on all request bodies with field-level error details.
6. Central `@RestControllerAdvice` with a structured error record.
7. Thread-safe primitives (`ConcurrentHashMap`, `AtomicLong`) for single operations.
8. `BigDecimal` for money.
9. Full-stack HTTP contract tests that pass reliably and are isolated.
10. Swagger UI / OpenAPI available out of the box.

---

## 13. Confirmed Weaknesses and Risks

### 13.1 Confirmed defects / missing functionality (verified at runtime)

| ID | Item | Type | Severity |
| --- | --- | --- | --- |
| D1 | Overlapping bookings for the same cabin are accepted | Missing requirement 1 | High |
| D2 | Repeated identical POSTs create duplicate bookings | Missing requirement 2 | High |
| D3 | Cancelling a booking erases it; updates overwrite previous values | Missing requirement 3 | High |
| D4 | No pricing model; a single flat `nightlyRate` on `Cabin`; no booking total | Missing requirement 4 | Medium |
| D5 | Two different error response formats; framework errors lack `message` | Defect against requirement 6 | Medium |
| D6 | Guest count not checked against cabin capacity | Defect (business rule gap) | Medium |
| D7 | Check-in dates in the past accepted | Defect (business rule gap) | Medium |
| D8 | Deleting a cabin orphans its bookings | Defect (referential integrity) | Medium |
| D9 | OpenAPI spec documents only `200` for every operation; no error schema; colliding operation IDs | Documentation defect | Low |

### 13.2 Technical risks (inferred, not exercised)

| ID | Risk |
| --- | --- |
| R1 | Check-then-act races: concurrent `PUT` + `DELETE` can resurrect a deleted record; once overlap checking is added, two concurrent creates for the same dates can both succeed unless check-and-insert is atomic per cabin. |
| R2 | Unhandled exceptions produce default 500 bodies, potentially inconsistent and without logging. |
| R3 | Changing the `GET /{id}`/`DELETE` semantics for soft delete could break `deletesABooking` (expects 404 after cancel). |
| R4 | Tests depend on seed data and id sequence; any change to seeding or id generation breaks them. |
| R5 | Toolchain friction: no Maven wrapper, `mvn` not on `PATH`, and `PATH` `java` (25) differs from `JAVA_HOME` (21). |
| R6 | No version control: no baseline commit to diff against or roll back to. |
| R7 | In-memory storage: all data lost on restart (accepted by the starter's design; relevant to any "history" claim). |
| R8 | Idempotency stores, if added, will grow unbounded in memory without an expiry policy. |

---

## 14. Recommendations for Later Phases

Ordered so that each step keeps the 14 contract tests green and builds on the previous one.

0. **Housekeeping (before Phase 1, needs approval):** `git init` and commit the untouched starter as the baseline; optionally add the Maven wrapper so `./mvnw test` works without a global install.
1. **Consistent errors first (req. 6).** Extend `GlobalExceptionHandler` to cover `HttpMessageNotReadableException`, `MethodArgumentTypeMismatchException`, `HttpRequestMethodNotSupportedException`, `HttpMediaTypeNotSupportedException` and a catch-all, all returning the existing `ApiError` shape (keep its fields so `fields.*` assertions still pass). Add a `ConflictException` → `409`. Everything later depends on this.
2. **Booking rules (req. 1 + D6/D7).** Introduce explicit, testable rules (e.g. a small `BookingRule`/validator set) for: date order, no overlap (half-open interval `[checkIn, checkOut)` so same-day turnover is allowed), capacity, and not-in-the-past. Apply on both create and update (update must exclude the booking itself). Overlap → `409`.
3. **Make check-and-insert atomic (R1).** Serialize writes per cabin (e.g. a per-cabin lock or `ConcurrentHashMap.compute` on a per-cabin booking collection) so overlap checks cannot race. Add a concurrency test that fires N parallel requests for the same slot and asserts exactly one `201`.
4. **Idempotent creation (req. 2).** Accept an optional `Idempotency-Key` header on `POST /api/bookings` (optional keeps the existing contract). Same key + same body → replay original `201` response; same key + different body → `409` (or `422`). Store atomically (`putIfAbsent`/`computeIfAbsent`) with a TTL policy (R8).
5. **Booking history (req. 3).** Add a status (e.g. `CONFIRMED`/`CANCELLED`) and timestamps; turn `DELETE` into a cancellation that keeps the record. Keep `GET /api/bookings/{id}` → 404 and `GET /api/bookings` excluding cancelled bookings to satisfy current tests (R3); expose history via an additive endpoint or query parameter. Cancelled bookings must not block availability. Decide cabin-delete policy (D8): reject with `409` if active bookings exist.
6. **Pricing extension point (req. 4).** Introduce a `PricingPolicy`/`RateCalculator` strategy that prices a stay night by night, with today's flat `nightlyRate` as the default implementation. Snapshot the computed total on the booking so later rate changes don't rewrite history. Adding a seasonal policy later then requires no redesign. New response fields are additive.
7. **Documentation.** Add an `OpenAPI` bean (title, version, description), `@Operation`/`@ApiResponse` annotations for real status codes (`201`, `204`, `400`, `404`, `409`) and the `ApiError` schema; document the `Idempotency-Key` header.
8. **Tests throughout.** Keep the two existing classes unchanged; add new test classes for each rule, error mapping, idempotency, history, pricing and concurrency, plus unit tests for rules and pricing that don't need a Spring context.

---

## 15. Phase 0 Conclusion

The starter is a healthy, well-structured baseline: it compiles, its 14 HTTP contract tests pass, and its layering, constructor injection and immutable models give a solid foundation. However, **none of the four booking-domain requirements (no overlaps, idempotent creation, history, extensible pricing) is implemented**, error responses are only partially consistent, and several business-rule gaps (capacity, past dates, orphaned bookings) were confirmed against the running application. The most important technical constraint for the work ahead is that new rules must be enforced atomically under concurrency while leaving the existing endpoint contract — as defined by `BookingApiTest` and `CabinApiTest` — untouched.

No implementation has been started. Phase 1 awaits approval.
