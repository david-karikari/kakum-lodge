# Kakum Lodge Cabins API — Final Technical Assessment

| | |
| --- | --- |
| **Date** | 2026-12-20 |
| **Code assessed** | `main` at `d5b88f1` (docs committed after it) |
| **Baseline** | `7faa23c` (the starter project) |
| **Inputs checked** | Phase 0 assessment, the approved Phase 1 design (Q-1 to Q-12), the Phase 3 independent assessment and its addendum, all source and test code, Git history, and the running application |
| **Toolchain** | JDK 21 (`C:\java\jdk\jdk-21`), Maven 3.10.1 through the project's wrapper, run offline |

Status labels: **PASS** (implemented and verified by tests and/or the running API), **PARTIAL**, **FAIL**, **NOT VERIFIED**.

---

## 1. Executive Summary

All six original lab requirements are implemented and verified:

1. Overlapping bookings are rejected with 409.
2. Booking creation is retry-safe with an `Idempotency-Key`.
3. Every change and cancellation is kept as history.
4. Bookings carry an agreed price, calculated per night so that seasonal pricing needs no redesign.
5. Every original endpoint, field and success status still works. The 14 original tests are byte-identical to the baseline and pass.
6. Errors use 400/404/409 and one `ApiError` body.

Phase 3 found three defects: unbounded stays, an unvalidated idempotency TTL, and OpenAPI gaps. All three were fixed with regression tests before Phase 4. Phase 4 found no new functional defects. Its changes were:
- deterministic tests for lock retry, retry exhaustion and rate-update locking (these were previously unverified);
- keeping the original error when an undo also fails;
- clearer failures in the HTTP concurrency test;
- a Maven wrapper (approved as optional in Q-12);
- OpenAPI descriptions of the rules that compare fields;
- this documentation set.

**Evidence**
- Clean build: **124 tests, 0 failures, 0 errors**.
- The 29 concurrency tests passed **10 out of 10 repeat runs** (each run itself repeats races 100 times on 16 threads, plus 20 rounds of 12 parallel HTTP requests).
- Removing each piece of coordination made the corresponding tests fail.

**Verdict: READY WITH MINOR LIMITATIONS.** The remaining limitations come from the lab's in-memory, single-process design or were deliberately deferred and documented. None is an open defect. See §16.

---

## 2. Final Architecture

```
HTTP ─▶ controller ─▶ service ───────────────────────▶ repository (ConcurrentHashMap)
        BookingController   BookingService                BookingRepository (active)
        CabinController     CabinService                  CabinRepository
        (DTOs, statuses,    BookingPriceCalculator        BookingHistoryRepository (append-only)
         headers, OpenAPI)  IdempotencyRegistry
                            concurrency.CabinLockRegistry
   web.GlobalExceptionHandler ─▶ ApiError {timestamp, status, error, message, fields}
```

| Layer | Responsibility | Depends on |
| --- | --- | --- |
| `controller` | HTTP mapping, `Location`/`Idempotent-Replayed` headers, OpenAPI | `service`, `dto` |
| `service` | Rules, pricing, idempotency, history, coordination | `repository`, `concurrency`, `model`, `dto`, `exception` |
| `concurrency` | Per-cabin locks in a fixed order | — |
| `repository` | In-memory storage | `model` |
| `model` | Immutable `Booking`, `Cabin`, `BookingEvent` | — |
| `web` | Error mapping | `exception` |
| `config` | `Clock`, OpenAPI metadata | — |

Dependencies point one way (controller → service → repository/model), and there are no package cycles. The `IdempotencyRegistry` lives in `service` because it returns the service-level `BookingCreation`; putting it in `concurrency` would have created a cycle.

---

## 3. Requirements Compliance

### 3.1 Original lab requirements

| # | Original requirement | Implemented feature | Source files | Tests | Evidence | Status |
| --- | --- | --- | --- | --- | --- | --- |
| 1 | Prevent overlapping bookings for the same cabin | Half-open `[checkIn, checkOut)` overlap check under the cabin lock. An update excludes itself and checks the target cabin. A rejected update changes nothing. | `model/Booking.overlaps`, `service/BookingService.ensureNoOverlap`, `concurrency/CabinLockRegistry` | `BookingOverlapTest` (15), `BookingServiceTest$Overlaps` (6), `BookingRulesApiTest`, `BookingConcurrencyTest` (overlap, moves, deadlock), `HttpConcurrencyRestAssuredTest.concurrentOverlappingRequestsBookTheCabinOnce` | Tests pass. A live overlap gave 409 and back-to-back gave 201. Removing the locks made 7 tests fail (Phase 2). | **PASS** |
| 2 | Booking creation safe against repeated requests | Optional `Idempotency-Key`. Replays the original 201 with `Idempotent-Replayed: true`. 409 on reuse with a different body. Stored only on success. Per-key striped lock. TTL with an injected `Clock`. A non-positive TTL is refused. | `service/IdempotencyRegistry`, `service/BookingCreation`, `controller/BookingController.create` | `IdempotencyRegistryTest` (10), `BookingIdempotencyApiTest` (7), `BookingConcurrencyTest.concurrentRequestsWithTheSameIdempotencyKeyCreateOneBookingAndOneEvent`, `HttpConcurrencyRestAssuredTest.concurrentRetriesWithTheSameIdempotencyKeyCreateOneBooking` | Live replay returned the same `Location` and body. Removing the stripe lock made 3 tests fail (Phase 2). | **PASS** |
| 3 | Preserve booking history | CREATED / UPDATED / CANCELLED events with immutable before/after snapshots, kept after cancellation. `GET /api/bookings/{id}/history`. Undo if the history append fails. | `repository/BookingHistoryRepository`, `model/BookingEvent`, `service/BookingService.recordOrUndo`, `delete`, `history` | `BookingHistoryRepositoryTest` (5), `BookingServiceTest$History` (6), `$Compensation` (1), `BookingHistoryAndPricingApiTest`, `LockRetryTest` | A live history after create, update and cancel matched the expected snapshots. | **PASS** |
| 4 | Support future seasonal pricing without redesign | Per-night `BigDecimal` pricing, with one extension point (`nightlyRateFor`). Price stored at booking time. Re-priced only when the cabin or dates change. `nights` and `totalPrice` in responses. | `service/BookingPriceCalculator`, `model/Booking.totalPrice`, `isSameStay`, `service/BookingService.priceForUpdate` | `BookingPriceCalculatorTest` (6), `BookingServiceTest$Pricing` (5), `BookingHistoryAndPricingApiTest`, `BookingConcurrencyTest.aCabinRateUpdateWaitsWhileAnotherWriteHoldsTheCabinLock` | Live: 3 × 1200.00 = 3600.00, kept after a rate change to 1500.00; changing the dates gave 2 × 1500.00 = 3000.00. | **PASS** |
| 5 | Preserve existing endpoint compatibility | All 10 original endpoints, request DTOs, success statuses, `Location` headers and response fields kept. Two response fields were appended. One endpoint was added. | `controller/*`, `dto/*` | `BookingApiTest` (9) and `CabinApiTest` (5), unchanged since `7faa23c` | `git diff --quiet 7faa23c..HEAD` on both files reports no difference, and both pass. | **PASS** |
| 6 | Appropriate HTTP statuses and consistent errors | 400 / 404 / 409 via typed exceptions. Validation, malformed JSON and path/query type errors all use `ApiError`. | `exception/*`, `web/GlobalExceptionHandler` | `ErrorContractApiTest` (7), `BookingRulesApiTest`, `BookingIdempotencyApiTest` | Live 400, 404 and 409 bodies all had the `ApiError` shape. 405/415 keep Spring's default body, as the Phase 2 brief required. | **PASS** |

### 3.2 Approved Phase 1 decisions

| ID | Decision (approved) | Final state | Status |
| --- | --- | --- | --- |
| Q-1 | Expose history read-only | `GET /api/bookings/{id}/history` | PASS |
| Q-2 | Concurrent request with an in-progress key | **Changed by the Phase 2 brief.** Requests with the same key wait for the first and then replay it, instead of getting an immediate 409. Recorded in the [API_DESIGN appendix](API_DESIGN.md#appendix--phase-2-implementation-notes). | PASS (as revised) |
| Q-3 | Keep keys for 24 hours | Default `PT24H`, configurable through `lodge.idempotency.ttl`; must be positive | PASS |
| Q-4 | Guests ≤ `sleeps` → 400 `fields.guests` | `BookingService.checkCapacity` | PASS |
| Q-5 | Delete a cabin with active bookings → 409 | `CabinService.delete` | PASS |
| Q-6 | No synthetic history for seeds | Seeds have `[]` until their first change | PASS |
| Q-7 | Store the total only | `Booking.totalPrice` | PASS |
| Q-8 | Re-price only when the cabin or dates change | `priceForUpdate` / `isSameStay` | PASS |
| Q-9 | Reject past check-in dates: **not now** | Deferred, as approved. The unchangeable test `createsABooking` uses 2027-01-08. | Deferred (documented) |
| Q-10 | Per-cabin locks | `CabinLockRegistry` | PASS |
| Q-11 | Accurate OpenAPI | Every operation documents its real statuses. `ApiError` schema, idempotency headers, cross-field rule descriptions. `OpenApiDocumentationTest`. | PASS |
| Q-12 | Git baseline; optional Maven wrapper | Baseline `7faa23c` plus focused commits. Wrapper added in Phase 4. | PASS |

### 3.3 Defects found in earlier phases

| Source | Defect | Resolution | Status |
| --- | --- | --- | --- |
| Phase 0 D1–D3 | Overlaps, duplicate POSTs, lost history | Requirements 1–3 | PASS |
| Phase 0 D4 | No pricing | Requirement 4 | PASS |
| Phase 0 D5 | Two error formats | Requirement 6 | PASS |
| Phase 0 D6, D8 | Capacity unchecked; cabin delete orphaned bookings | Q-4, Q-5 | PASS |
| Phase 0 D7 | Past dates accepted | Deferred (Q-9) | Deferred |
| Phase 0 D9 | OpenAPI documented only 200 | Q-11 | PASS |
| Phase 3 DEF-1 | Unbounded stay: lock held for minutes; 500 after save | `MAX_NIGHTS = 365`, checked before locking (`c13e696`) | PASS |
| Phase 3 DEF-2 | TTL not validated | Non-positive TTL refused at startup (`6ecd812`) | PASS |
| Phase 3 DEF-3 | OpenAPI omissions | Missing 400/409 added; TTL described as configurable (`30fadee`) | PASS |
| Phase 3 TQ-1 | Rate-update race test could not fail | Deterministic lock test (`bb6135e`); fails when the lock is removed | PASS |
| Phase 3 TQ-2 | Retry and exhaustion untested | `LockRetryTest` (`bb6135e`); fails without the re-check | PASS |
| Phase 3 TQ-3 | HTTP test hid thread exceptions | `valuesOf` asserts no exception first (`1e82bff`) | PASS |
| Phase 3 RISK-4 | Failed undo lost the original exception | `addSuppressed` (`c156830`) plus a test | PASS |

Nothing required by the lab is incomplete. The open items are listed in §15.

---

## 4. API Contract

| Method | Path | Success | Error statuses (all with an `ApiError` body) |
| --- | --- | --- | --- |
| GET | `/api/cabins` | 200 | — |
| GET | `/api/cabins/{id}` | 200 | 400, 404 |
| POST | `/api/cabins` | 201 + `Location` | 400 |
| PUT | `/api/cabins/{id}` | 200 | 400, 404 |
| DELETE | `/api/cabins/{id}` | 204 | 400, 404, 409 |
| GET | `/api/bookings` (`?cabinId=`) | 200 | 400 |
| GET | `/api/bookings/{id}` | 200 | 400, 404 |
| POST | `/api/bookings` (`Idempotency-Key` optional) | 201 + `Location` (+ `Idempotent-Replayed: true`) | 400, 404, 409 |
| PUT | `/api/bookings/{id}` | 200 | 400, 404, 409 |
| DELETE | `/api/bookings/{id}` | 204 | 400, 404, 409 |
| GET | `/api/bookings/{id}/history` | 200 | 400, 404 |

- **Request DTOs:** `BookingRequest`, `CabinRequest`. They are unchanged apart from `@Schema` documentation. Constraints:
  - `@NotNull` on the cabin id and both dates;
  - `@Min(1)` guests;
  - `@NotBlank` name and phone.

  Checked in the service: check-out after check-in, at most 365 nights, guests ≤ `sleeps`.
- **Response DTOs:** `BookingResponse` (the original 7 fields plus `nights` and `totalPrice`), `CabinResponse`, `BookingEventResponse`. No controller returns a domain object.
- **OpenAPI:** checked live at `/v3/api-docs`. All 11 operations list exactly the statuses in the table above. Swagger UI is at `/swagger-ui.html`, which redirects to `/swagger-ui/index.html` and returns 200. `OpenApiDocumentationTest` guards the key entries.

---

## 5. Idempotency Design

- **Header:** `Idempotency-Key`, optional, 1–255 characters, not blank (otherwise 400 with `fields['Idempotency-Key']`). It is not trimmed.
- **Algorithm (`IdempotencyRegistry.createOnce`):**
  1. Lock the key's stripe (64 `ReentrantLock`s, `floorMod(hashCode, 64)`).
  2. Evict expired entries.
  3. If the key is stored: an equal request (record `equals`, so JSON formatting and field order don't matter) is replayed; any other request gets 409.
  4. Otherwise create the booking (taking the cabin lock inside), then store `(request, response, storedAt)`.

  If creation throws, nothing is stored.
- **Lock order:** idempotency stripe → cabin lock(s), with no path in the reverse order.
- **Replay:** `BookingController` returns the stored body and the same `Location`, plus `Idempotent-Replayed: true`. A replay creates no booking and no history event.
- **Expiry:** inclusive at exactly the TTL, measured with the injected `Clock` (`keysAreReplayedUntilTheTtlAndForgottenAfterIt`).
- **Limits:**
  - in memory, per instance, lost on restart (together with the bookings);
  - unrelated keys on one stripe wait for each other;
  - an O(n) eviction scan per keyed POST;
  - holds name and phone for the TTL.

---

## 6. Booking Overlap Prevention

- **Rule:** `a.checkIn < b.checkOut && b.checkIn < a.checkOut` on half-open stays. Back-to-back stays are allowed.
- **Order of checks:**
  1. Lock-free (`checkRequest`): unknown cabin → 404; check-out not after check-in → 400; more than 365 nights → 400.
  2. Under the cabin lock: re-read the cabin (it may have been deleted); capacity → 400; overlap with any other active booking of that cabin → 409; then price, save and record history.
- **Updates:** a booking is excluded from its own check. A move is checked against the target cabin, with both cabins locked. Every rejection leaves the booking and its history unchanged (`anUpdateOntoAnotherBookingIsRejectedAndLeavesTheBookingUnchanged`).
- **Privacy:** the 409 message names the cabin and dates, never the other guest.

---

## 7. Concurrency and Thread Safety

| Mechanism | Where | Verified by |
| --- | --- | --- |
| One `ReentrantLock` per cabin (`computeIfAbsent`) | `CabinLockRegistry` | `CabinLockRegistryTest` (6) |
| Ascending order, reverse release in `finally` (also after a partial acquisition) | `withCabinLocks` | `oppositeRequestOrdersDoNotDeadlock`, `releasesEveryLockWhenTheActionThrows`, `oppositeCabinMovesDoNotDeadlockAndKeepCalendarsConsistent` |
| Check-and-write under the lock for create, update, cancel, cabin update and cabin delete | `BookingService`, `CabinService` | `BookingConcurrencyTest` (8 tests, 100 rounds × 16 threads) |
| Read-lock-recheck-retry (10 attempts, then 409) | `BookingService.underBookingLocks` | `LockRetryTest` (3, deterministic) |
| Rate update waits for the cabin lock | `CabinService.update` | `aCabinRateUpdateWaitsWhileAnotherWriteHoldsTheCabinLock` (deterministic) |
| Per-key coordination | `IdempotencyRegistry` | unit, service and real-HTTP same-key tests |
| Lock-free reads | immutable models, `ConcurrentHashMap`, immutable history lists | `concurrentAppendsAreAllKeptInEventIdOrder` |

**Deadlock analysis.** There are only two kinds of lock: idempotency stripes (taken first, at most one per request) and cabin locks (taken in ascending order). No code takes a stripe while holding a cabin lock. Therefore no wait cycle is possible.

**Mutation evidence:**

| Coordination removed | Tests that failed |
| --- | --- |
| All cabin locks (Phase 2) | 7 |
| Idempotency stripe lock (Phase 2) | 3 |
| Rate-update lock (Phase 4) | 1, the new deterministic test |
| Re-check in `underBookingLocks` (Phase 4) | 3 |
| `addSuppressed` (Phase 4) | 1 |

Every mutation was reverted.

**Limits.** The locks are JVM-local and uninterruptible, with no timeout. Because the 365-night cap bounds the pricing work, lock hold times stay in microseconds.

---

## 8. Booking History

- **Storage:** `BookingHistoryRepository` keeps a `ConcurrentHashMap<Long, List<BookingEvent>>`. Appends happen in `compute` and produce a new immutable list (`List.copyOf`). `eventId` comes from one `AtomicLong`, so it is unique and increasing across all bookings. There are no update or delete methods.
- **Snapshots:** the immutable `Booking` instances themselves, so they cannot change later. The events are:
  - CREATED `(null, saved)`
  - UPDATED `(current, saved)`
  - CANCELLED `(current, null)`
- **Consistency:** events are appended under the same cabin lock as the write. Create/update save first, then append; if the append fails, the write is undone and the error propagates (with any undo failure attached as suppressed). Cancel appends first, then deletes.
- **What is not recorded:** failed requests and replays record nothing.
- **Reading history:** cancelled bookings are 404 on `GET /{id}` but keep their history. Seeds start empty. An id that never existed returns 404.
- **Limit:** not a transaction. A lock-free reader can briefly see a write that is then undone.

---

## 9. Pricing Design

- `totalFor` sums the nightly rate for each night in `datesUntil(checkOut)`, using `BigDecimal`, scale 2, `HALF_UP`. There is no `double` or `float` in `src/main`.
- `nights` uses `ChronoUnit.DAYS.between`. It can't overflow, because stays are at most 365 nights.
- The price is stored on the booking. A rate change never alters an existing booking. An update re-prices at the current rate only if the cabin or dates change.
- **Seasonal pricing:** change `nightlyRateFor(cabin, night)` only. Per-night summing already handles stays that cross a season boundary.
- **Seed totals:** hard-coded as 2700.00 and 1300.00, and cross-checked against the calculator by `seededBookingPricesMatchTheCalculator`.

---

## 10. SOLID Assessment

| Principle | Assessment |
| --- | --- |
| Single responsibility | Each class has one reason to change: HTTP mapping (controllers), booking rules (`BookingService`), cabin rules (`CabinService`), pricing (`BookingPriceCalculator`), locking (`CabinLockRegistry`), retry safety (`IdempotencyRegistry`), history storage (`BookingHistoryRepository`), error mapping (`GlobalExceptionHandler`). `BookingService` is the largest class (about 245 lines including Javadoc) but cohesive. |
| Open/closed | Seasonal pricing changes one private method. New error types plug into the handler. The overlap rule is one model method. |
| Liskov substitution | No inheritance in production code. Tests subclass `BookingRepository`, `BookingHistoryRepository` and `CabinLockRegistry` to inject failures and concurrent changes, and those subclasses honour the parent contracts. |
| Interface segregation | No large interfaces. Each client gets only the methods it needs. |
| Dependency inversion | High-level code receives its dependencies through constructors (including `Clock`). There are deliberately no interfaces, because each dependency has one implementation. Tests substitute components by construction (`ServiceFixture`). Adding a database would introduce the first seam. |

**Code quality checklist**
- Constructor injection with `final` fields everywhere.
- Immutable domain objects and records.
- Small methods.
- Business logic is not duplicated: there is one overlap rule, one pricing path and one locking API.
- Exceptions are never swallowed.
- Locks are always released in `finally`.
- No debug output or TODOs.
- No unnecessary abstractions or added dependencies.
- No logging was added, deliberately (see [IMPLEMENTATION_DECISIONS.md §15](IMPLEMENTATION_DECISIONS.md)).

---

## 11. Collection Framework Assessment

| Collection | Where | Why it fits |
| --- | --- | --- |
| `ConcurrentHashMap<Long, Booking/Cabin>` + `AtomicLong` ids | `BookingRepository`, `CabinRepository` | Thread-safe O(1) lookup by id, lock-free reads, unique ids without locking |
| `ConcurrentHashMap<Long, ReentrantLock>` + `computeIfAbsent` | `CabinLockRegistry` | Exactly one lock object per cabin, even when many threads ask at once |
| `ReentrantLock[64]` | `IdempotencyRegistry` | Fixed memory for per-key coordination |
| `ConcurrentHashMap<String, StoredCreation>` + `removeIf` | `IdempotencyRegistry` | Concurrent store with safe bulk eviction |
| `ConcurrentHashMap<Long, List<BookingEvent>>` + `compute` + `List.copyOf` | `BookingHistoryRepository` | Atomic append; readers get immutable, ordered lists |
| `List.of`, `Map.of`, `Stream.toList()` | throughout | Immutable results; callers can't modify internal state |
| `LinkedHashMap` | `GlobalExceptionHandler.invalid` | Keeps the order of field errors |

**Cost to watch:** `BookingRepository.findByCabinId` sorts all bookings and then filters, O(N log N) per write. That's fine for a lodge. Use a per-cabin index if volume grows.

---

## 12. Testing Evidence

### 12.1 Commands and results

| # | Command | Code | Result |
| --- | --- | --- | --- |
| 1 | `mvn -o -B clean test` (cached Maven 3.10.1, isolated copy) | `4df28e0`, Phase 4 baseline | **119 run, 0 failures, 0 errors**, BUILD SUCCESS (1 min 25 s) |
| 2 | `mvn -o -B clean test` (isolated copy) | Phase 4 code changes before commit | **124 run, 0 failures, 0 errors**, BUILD SUCCESS |
| 3 | `mvn -o -B test -Dtest=…` with each coordination removed in an isolated copy | Phase 4 tests | Each mutation made its target tests fail (§7) |
| 4 | 10 × `mvn -o -B test -Dtest='BookingConcurrencyTest,LockRetryTest,HttpConcurrencyRestAssuredTest,CabinLockRegistryTest,IdempotencyRegistryTest'` | `0b599df` | **PASSED RUNS=10, FAILED RUNS=0** (29 tests per run, 27–54 s each) |
| 5 | `./mvnw -o -B clean test` (the project's wrapper, fresh `git archive` of HEAD) | `d5b88f1` | **124 run, 0 failures, 0 errors**, BUILD SUCCESS (1 min 3 s) |

### 12.2 Final per-class results (run 5)

| Class | Tests | Class | Tests |
| --- | --- | --- | --- |
| `BookingApiTest` (original) | 9 | `BookingServiceTest` (6 nested groups) | 24 |
| `CabinApiTest` (original) | 5 | `BookingConcurrencyTest` | 8 |
| `api.BookingRulesApiTest` | 9 | `LockRetryTest` | 3 |
| `api.BookingIdempotencyApiTest` | 7 | `IdempotencyRegistryTest` | 10 |
| `api.BookingHistoryAndPricingApiTest` | 7 | `BookingPriceCalculatorTest` | 6 |
| `api.ErrorContractApiTest` | 7 | `CabinLockRegistryTest` | 6 |
| `api.OpenApiDocumentationTest` | 1 | `BookingHistoryRepositoryTest` | 5 |
| `api.HttpConcurrencyRestAssuredTest` | 2 | `BookingOverlapTest` | 15 |
| | | **Total** | **124** |

### 12.3 Test quality

- **Concurrency tests:**
  - start gates through latches, bounded waits (30 s) and pool shutdown in `finally`;
  - no `Thread.sleep` in `src/test`;
  - assertions on final repository state: no duplicates, no overlapping pair, the right cabin, one event.
- **Deterministic interleavings** for cases chance rarely produces (`LockRetryTest`, rate-update lock).
- **Isolation:** state-changing MockMvc classes use `@DirtiesContext(AFTER_EACH_TEST_METHOD)`. `ErrorContractApiTest` and `OpenApiDocumentationTest` share a cached context but only make rejected or read-only requests.

### 12.4 Environment notes

During Phase 4, other processes in the same OneDrive-synced folder rewrote and deleted `target/classes` mid-build:
- an IDE Java build;
- separate Maven 3.9.15 runs started by a Java 25 upgrade agent.

This caused false `Unable to find a @SpringBootConfiguration` and `ClassNotFoundException` errors. They were not code defects: the same code passed in an isolated copy. Final evidence was therefore taken from copies outside the folder (runs 1–5). `mvn package` could not run offline because the jar plugin's dependencies aren't cached, so the live checks used `spring-boot:run`.

---

## 13. Performance Considerations

| Area | Behaviour | Assessment |
| --- | --- | --- |
| Lookups by id | O(1) `ConcurrentHashMap` | Good |
| Overlap check / cabin listing | `findByCabinId` sorts all bookings, O(N log N), under the cabin lock | Fine for hundreds to thousands of bookings; index per cabin if needed |
| Lock contention | Per cabin, held for microseconds. Other cabins and all reads unaffected (measured about 4 ms responses while a cabin was locked). | Good. The 365-night cap removed the long-hold case (DEF-1). |
| Pricing | O(nights) ≤ 365 additions | Negligible |
| Idempotency registry | Bounded by keys per TTL; O(n) eviction scan per keyed POST | Fine at front-desk volumes |
| History | Grows for the life of the process; each append copies that booking's list, O(events per booking) | Fine for realistic histories; unbounded in principle |
| Memory | Bookings, history snapshots (two per update) and keys stay in the heap | Fine at lodge scale; no eviction for history |
| Repeated requests | Replays are O(1) after the eviction scan; repeated overlaps are rejected under the lock | Good |
| After a restart | Everything resets to the seed data: bookings, history and keys are gone | Documented limitation, not a performance issue |

No optimisation was done beyond the stay cap, because none is needed at this scale.

---

## 14. Security and Data Handling

| Topic | State |
| --- | --- |
| Authentication / authorisation | **None.** Any caller can read and change all data, including history. Ids are sequential. Not a lab requirement. |
| Input validation | Bean Validation, date order, the 365-night cap, capacity, key format. **No maximum length** on `guestName` or `phone` (a recommendation, since it changes the request contract). |
| Information leakage | 409 messages contain no other guest's details (tested). Error bodies contain no stack traces (Spring Boot defaults; the live 500 in Phase 3 showed none). |
| Logging | No application logging, so keys and personal data are never logged. |
| Personal data | History keeps name and phone in every snapshot for the life of the process. The idempotency registry keeps them for the TTL. |
| Denial of service | The unbounded-stay attack is fixed. The remaining exposure is generic (no rate limiting, no auth). |
| Secrets | None in the repository. No environment-specific configuration is committed. |

---

## 15. Known Limitations

1. **In memory only.** A restart loses cabins, bookings, history and idempotency keys, and the seed data reloads.
2. **Single JVM.** Overlap prevention and idempotency do not hold across several instances.
3. **Not transactional.** Best-effort undo under the cabin lock; a brief window where readers can see an undone write.
4. **No authentication or authorisation**, and personal data is retained in history.
5. **No `@Size` limits** on name and phone.
6. **Past check-in dates are accepted** (Q-9, deferred because of the unchangeable original test).
7. **Stays are capped at 365 nights**; the cap is a constant.
8. **No application logging or metrics.** Retry-exhaustion 409s are invisible to operators.
9. **Lock-retry exhaustion returns 409**, and the client must retry. This happens only with a booking being moved repeatedly at the same moment.
10. **History is never pruned.**

---

## 16. Final Verdict

**READY WITH MINOR LIMITATIONS**

Checked against the Phase 4 acceptance criteria:

| Criterion | Met? |
| --- | --- |
| All original lab requirements addressed | Yes: 6 of 6 PASS (§3.1) |
| Approved Phase 1 decisions implemented or deferred | Yes: Q-9 deferred and documented; Q-2 revised by the Phase 2 brief and documented (§3.2) |
| Confirmed critical defects resolved | Yes: DEF-1–3 fixed, with no new defects (§3.3) |
| Existing tests pass | Yes: 14 of 14, unchanged since the baseline |
| New tests pass | Yes: 124 of 124; concurrency 10 of 10 repeats |
| API documentation accurate | Yes: checked live against `/v3/api-docs` and Swagger UI |
| Setup instructions work | Yes: `./mvnw -o clean test` and `mvnw.cmd -v` run on JDK 21 |
| Known limitations documented | Yes: README, HANDOVER, here |
| Git status clean except retained user changes | Yes. The Java 25 upgrade agent's uncommitted `pom.xml`/`README.md` edits were later discarded on request; the project stays on Java 21. |
| Defence guide matches the code | Yes: cited classes and test names were checked against the source |

**Why "with minor limitations" and not "ready":** the solution still has the inherent limits of the lab's in-memory, single-process design (§15, items 1–3). It also has documented but unaddressed items that would matter in production: no authentication, personal data retention, no input length limit**Java version:** the Java 25 upgrade agent's uncommitted edits were discarded on request, so the project, the README and all the evidence above are for Java 21.

**Addendum (final acceptance audit):** `docs/FINAL_ACCEPTANCE_AUDIT.md` re-verified this work independently and found one further defect, AUD-1: lowering a cabin's `sleeps` below an existing booking's guests was accepted, and that booking could then no longer be edited. It is now fixed: such a cabin update returns 409, covered by 4 new tests (128 in total). The test counts above are the Phase 4 figures.ite must be rerun on Java 25.
