# Kakum Lodge Cabins API — Phase 3 Independent Assessment

| | |
| --- | --- |
| **Date** | 2026-12-20 |
| **Commit assessed** | `668ed96` on `main` (identical to `origin/main`); compared against baseline `7faa23c` |
| **Assessed against** | Original lab requirements (README), Phase 1 design and decisions (Q-1–Q-12 in `docs/API_DESIGN.md`, referred to as D1–D12 in the brief), Phase 2 brief, Java 21 / Spring Boot practice |
| **Changes made** | This document only. No Java source, test, dependency or configuration file was modified. Two temporary mutation experiments were applied and reverted with `git checkout`; the working tree was clean afterwards. |

**Independence note.** The Phase 2 code was written in this same session, so a self-review would be anchored on the author's intent. To counter that, a separate reviewer agent read the full code with only the requirements as input (no conclusions from the author), and every finding below was then checked against the source **and**, wherever possible, reproduced against the running application or by a mutation experiment. Findings that could only be inferred are marked **[Inferred]**.

Evidence labels: **[Code]** read in source · **[Test]** test suite result · **[Run]** observed on the running API · **[Mutation]** test behaviour with a deliberately broken implementation.

---

## 1. Executive Summary

The implementation meets almost every Phase 2 requirement and is well structured: overlap prevention, retry-safe creation, per-cabin locking, append-only history and stored pricing all behave as specified. All **113 tests pass**; the concurrency test classes passed **10 consecutive repeat runs (240 executions)**; the 14 original tests are byte-identical to the baseline and pass.

However, the assessment found **one high-severity confirmed defect** that the test suite does not cover:

> **DEF-1 — stay length is unbounded.** A booking with a far-future check-out is accepted and priced night by night *while the cabin lock is held*. Reproduced on the running API: a `+100000-01-01` check-out held cabin 1's lock for **4.3 s** and delayed an ordinary booking for that cabin by **3.8 s**; a `+5885000-01-01` check-out held a lock for **282 s**, was **saved**, yet returned **500**, and from then on **`GET /api/bookings` returned 500 for every caller** until the booking is cancelled. A plain typo such as `2207` for `2027` is also accepted and blocks the cabin for 180 years.

Three smaller defects (configuration validation, OpenAPI gaps, lost exception on a failed undo) and four test-quality gaps were confirmed. None of them affect normal use.

**Verdict: NOT APPROVED** — solely because of DEF-1, which lets one anonymous request break an existing endpoint. The fix is small and local (a maximum-stay rule checked before any lock is taken); with it and a test, the work would merit **APPROVED WITH MINOR ISSUES**. See §17.

---

## 2. Assessment Scope

- All production and test code changed since `7faa23c` (`git diff 7faa23c..HEAD -- src`: 37 files, +2,399 / −30 lines), read in full.
- `README.md`, `docs/API_DESIGN.md` (including the Phase 2 appendix of intended deviations).
- Behaviour of the running application (port 18081) for normal, edge and abusive inputs.
- The generated OpenAPI document (`/v3/api-docs`).
- Out of scope: deployment, persistence, authentication (none exists; nothing here should be read as claiming it does).

---

## 3. Environment and Test Evidence

| Item | Value |
| --- | --- |
| OS | Windows 11 Pro |
| JDK used by Maven | 21 (`C:\java\jdk\jdk-21`, from `JAVA_HOME`). Note: `java` on `PATH` is 25. |
| Maven | 3.10.1 from the local wrapper cache (`~/.m2/wrapper/dists/…`), run **offline**. The project has no Maven wrapper and `mvn` is not on `PATH`. |
| Limitation | `mvn clean` was previously blocked by another process (VS Code Java extension / IDE) holding files in `target/`; all runs used `mvn test` with incremental compilation. Not a project defect. |

### 3.1 Full suite [Test]

```
<cached-maven>/bin/mvn -o -B test
Tests run: 113, Failures: 0, Errors: 0, Skipped: 0 — BUILD SUCCESS (41.0 s)
```

| Test class | Tests | Result |
| --- | --- | --- |
| `BookingApiTest` (original) | 9 | pass |
| `CabinApiTest` (original) | 5 | pass |
| `api.BookingRulesApiTest` | 8 | pass |
| `api.BookingIdempotencyApiTest` | 7 | pass |
| `api.BookingHistoryAndPricingApiTest` | 7 | pass |
| `api.ErrorContractApiTest` | 7 | pass |
| `api.OpenApiDocumentationTest` | 1 | pass |
| `api.HttpConcurrencyRestAssuredTest` | 2 | pass |
| `service.BookingServiceTest` (Overlaps 6, Capacity 2, Pricing 5, History 6) | 19 | pass |
| `service.BookingConcurrencyTest` | 7 | pass |
| `service.IdempotencyRegistryTest` | 9 | pass |
| `service.BookingPriceCalculatorTest` | 6 | pass |
| `concurrency.CabinLockRegistryTest` | 6 | pass |
| `repository.BookingHistoryRepositoryTest` | 5 | pass |
| `model.BookingOverlapTest` | 15 | pass |

Original tests unchanged: `git diff --quiet 7faa23c..HEAD -- src/test/java/com/kakum/lodge/BookingApiTest.java src/test/java/com/kakum/lodge/CabinApiTest.java pom.xml src/main/resources` → no differences.

### 3.2 Repeated concurrency runs [Test]

```
for i in 1..10: mvn -o -B test -Dtest='BookingConcurrencyTest,HttpConcurrencyRestAssuredTest,CabinLockRegistryTest,IdempotencyRegistryTest'
PASSED RUNS=10 FAILED RUNS=0   (24 tests per run)
```

Each run itself repeats races internally (100 rounds × 16 threads at service level; 20 rounds × 12 threads over real HTTP), so this is roughly 10 × (7×100 + 2×20) races plus the unit-level loops.

### 3.3 Mutation experiments [Mutation]

| Mutation (temporary, reverted) | Tests that failed | Conclusion |
| --- | --- | --- |
| `CabinLockRegistry` acquires no locks (Phase 2 check) | 7, incl. `BookingConcurrencyTest` overlap, move and cancel-race tests and `HttpConcurrencyRestAssuredTest.concurrentOverlappingRequestsBookTheCabinOnce` | Booking races are genuinely detected |
| `IdempotencyRegistry` stripe lock removed (Phase 2 check) | 3: unit, service and real-HTTP same-key tests | Same-key races are genuinely detected |
| `CabinService.update` no longer takes the cabin lock (this phase) | **0** | The rate-update race test cannot detect a missing lock (TQ-1) |

### 3.4 Live probes [Run]

Selected results (full log in the session scratchpad, `probe.sh`):

| Request | Result |
| --- | --- |
| `GET /api/bookings` | 200; seeds show `"nights":3,"totalPrice":2700.00` and `"nights":2,"totalPrice":1300.00` |
| POST with empty `Idempotency-Key:` header | 400, `fields['Idempotency-Key']` |
| POST with key `probe-1`, then repeated | 201 `Location …/4`; replay 201, same `Location`, same body, `Idempotent-Replayed: true` |
| Overlap on seed booking 1 | 409, message names cabin and dates only |
| Cancel seed booking 2, then `/history` | 204; history `[CANCELLED]` with `before` snapshot (incl. name, phone, price) |
| Check-out 30 years out | 201, `nights` 10958, `totalPrice` 7122700.00 |
| Check-out `9999-12-31` | 201 in 0.56 s, 2,910,251 nights |
| Check-out `+100000-01-01` | 201 in 4.3 s, 35,779,155 nights |
| Same, while a normal cabin-1 POST and a GET run | long request 3.9 s; **cabin-1 POST waited 3.8 s**; other-cabin POST and GET ~4 ms |
| New cabin 4, check-out `+5885000-01-01` | **500 after 281.9 s**; body is Spring default (`timestamp,status,error,path`, no stack trace) |
| Then `GET /api/bookings` and `?cabinId=4` | **500** |
| Then `DELETE /api/cabins/4` | 409 "has active bookings" — the booking was saved despite the 500 |

Note: curl drops a header whose value is only spaces, so a "whitespace key" probe sent no key; the whitespace case is covered by `BookingIdempotencyApiTest.blankAndOverlongKeysAreRejectedWith400` (MockMvc).

---

## 4. Requirements Compliance Matrix

### 4.1 Booking overlap

| Requirement | Status | Evidence |
| --- | --- | --- |
| Half-open interval logic | PASS | `Booking.overlaps` = `checkIn.isBefore(otherCheckOut) && otherCheckIn.isBefore(checkOut)` [Code]; 15 cases incl. symmetry in `BookingOverlapTest` [Test] |
| Adjacent bookings accepted | PASS | `BookingRulesApiTest.backToBackBookingsAreAccepted`; `BookingServiceTest$Overlaps.allowsBackToBackStaysOnEitherSide` [Test] |
| Overlap → 409 | PASS | `BookingService.ensureNoOverlap` → `ConflictException` → `GlobalExceptionHandler.conflict` [Code]; `overlappingBookingIsRejectedWith409…` [Test]; live 409 [Run] |
| Update excludes own id | PASS | `ensureNoOverlap(r.cabinId(), …, id)` in `update` [Code]; `updateWithinItsOwnDatesDoesNotConflictWithItself` [Test] |
| Update to another cabin checks that cabin | PASS | overlap checked on `r.cabinId()` under locks {current, target} [Code]; `twoBookingsMovedOntoTheSameNightsOfAnotherCabinOnlyOneWins` [Test] |
| Failed update leaves state unchanged | PASS | all checks precede `save`; `anUpdateOntoAnotherBookingIsRejectedAndLeavesTheBookingUnchanged` asserts `containsSame(before)` and no history [Test] |

### 4.2 Idempotency

| Requirement | Status | Evidence |
| --- | --- | --- |
| Optional header works | PASS | `@RequestHeader(required=false)`; no-key path unchanged (`withoutAKeyEveryRequestIsIndependentAsBefore`) [Test] |
| Blank / >255 → 400 | PASS | `IdempotencyRegistry.validateKey` [Code]; `blankAndOverlongKeysAreRejectedWith400` (also 255 accepted) [Test]; empty header 400 [Run] |
| Same key + payload → original 201 replay | PASS | `aRepeatedRequestReplaysTheOriginal201ResponseAndCreatesNothing` (body, `Location`, header) [Test]; live replay [Run] |
| Same key, different payload → 409 | PASS | `theSameKeyWithADifferentPayloadIs409` [Test] |
| Failed requests reserve nothing | PASS | store happens only after `creator.get()` returns [Code]; `aFailedRequestDoesNotReserveTheKey` (404 then 409 then 201) [Test] |
| Expiry via injected Clock | PASS (see DEF-2) | `keysAreReplayedUntilTheTtlAndForgottenAfterIt` with `MutableClock` [Test]; TTL value is not validated (DEF-2) |
| Concurrent duplicates cannot duplicate | PASS | striped per-key lock across check-create-store [Code]; unit, service (100 rounds) and real-HTTP tests [Test]; detected by mutation [Mutation] |
| Replay creates no history event | PASS | `anIdempotentReplayCreatesNoBookingAndNoEvent`; HTTP test asserts history `[CREATED]` [Test] |
| Stored snapshots unchanged | PASS | `BookingResponse` record of immutable types [Code]; `theReplayIsTheOriginalResponseEvenAfterTheBookingChanged` [Test] |

### 4.3 Concurrency

| Requirement | Status | Evidence |
| --- | --- | --- |
| Cabin locks applied consistently | PASS | create {target}, update {current,target}, cancel {current}, cabin update/delete {cabin} [Code] |
| Deterministic multi-cabin ordering | PASS | `distinct().sorted()` in `CabinLockRegistry.withCabinLocks` [Code]; `oppositeRequestOrdersDoNotDeadlock`, `oppositeCabinMovesDoNotDeadlock…` [Test] |
| Release in finally, reverse order | PASS | only acquired locks released, reverse loop in `finally` [Code]; `releasesEveryLockWhenTheActionThrows` [Test] |
| Update uses read-lock-recheck-retry | PASS (test gap TQ-2) | `underBookingLocks` [Code]; retry branch only reached by chance in tests |
| Cancellation uses same pattern | PASS (test gap TQ-2) | `delete` → `underBookingLocks(id, null, …)` [Code]; `cancellationRacingWithACabinChangeNeverResurrectsTheBooking` [Test] |
| Rate updates coordinate with creation | PASS (test gap TQ-1) | `CabinService.update` uses `withCabinLock` [Code]; its test passes with the lock removed [Mutation] |
| No deadlock / unsafe lock removal | PASS | single global order (idempotency stripe → cabin locks ascending); lock objects never removed [Code] |
| Final repository state correct | PASS | concurrency tests assert stored bookings, cabin assignment and pairwise no-overlap [Test] |

### 4.4 Booking history

| Requirement | Status | Evidence |
| --- | --- | --- |
| CREATED/UPDATED/CANCELLED correct | PASS | `recordsCreateUpdateAndCancelWithSnapshotsAndTimestamps` [Test] |
| Before/after snapshots | PASS | (null, saved), (current, saved), (current, null) [Code]; API test checks guests 2→4 [Test] |
| Ordering | PASS | `eventId` assigned inside `compute`; `returnsEventsOldestFirstWithIncreasingIds`, `concurrentAppendsAreAllKeptInEventIdOrder` [Test] |
| Failed operations create no events | PASS | `failedOperationsRecordNothing`, `aRejectedUpdateAddsNoHistory` [Test] |
| Replay creates no events | PASS | see 4.2 |
| Cancelled booking history accessible | PASS | `historyRecordsCreationUpdateAndCancellationOldestFirst`; live [Run] |
| Seeded bookings empty | PASS | `historyIsEmptyForUnchangedSeedsAnd404ForUnknownIds` [Test] |
| Append failure not reported as success | PASS | `recordOrUndo` and cancel-append-first; `ifHistoryCannotBeRecordedTheWriteIsUndoneAndTheErrorPropagates` [Test]. The **reverse** occurs in DEF-1 (success reported as failure). |
| In-memory limitations documented | PARTIAL | README "Limitations" covers restart, single JVM, not-a-transaction; it does not mention that lock-free readers can briefly see a write that is later undone (RISK-3) |

### 4.5 Pricing

| Requirement | Status | Evidence |
| --- | --- | --- |
| BigDecimal throughout | PASS | no `double`/`float` in `src/main` [Code]; `BookingPriceCalculator` scale 2 `HALF_UP` |
| Checkout-exclusive nights | PASS | `datesUntil(checkOut)`, `ChronoUnit.DAYS.between` [Code]; calculator tests [Test] |
| Stored at creation | PASS | `totalPrice` on `Booking` [Code]; `storesNightsTimesTheCurrentRate` [Test] |
| Guest detail changes don't reprice | PASS | `isSameStay` → keep price [Code]; `changingOnlyGuestDetailsKeepsTheAgreedPriceEvenAfterARateChange` [Test] |
| Cabin/date changes reprice | PASS | `changingTheDatesRepricesAtTheCurrentRate`, `changingTheCabinRepricesAtTheNewCabinsRate` [Test] |
| Rate change doesn't alter existing | PASS | `aCabinRateChangeDoesNotAlterExistingBookings`; API equivalent [Test] |
| Seeded prices correct | PASS | 2700.00 / 1300.00 [Run]; `seededBookingPricesMatchTheCalculator` [Test] |

### 4.6 API and errors

| Requirement | Status | Evidence |
| --- | --- | --- |
| Existing endpoints available | PASS (see DEF-1) | 10 original endpoints present [Run]; original tests pass. DEF-1 shows a single request can make `GET /api/bookings` return 500 |
| Request fields compatible | PASS | `BookingRequest`, `CabinRequest` unchanged since baseline (`git diff`) |
| Create → 201 + Location | PASS | original `createsABooking`/`createsACabin` [Test]; [Run] |
| PUT → 200, DELETE → 204 | PASS | original tests [Test] |
| Conflict → 409 | PASS | overlap, key mismatch, cabin with bookings [Test] |
| Invalid requests → 400 | **PARTIAL** | validation, malformed JSON, type mismatch, capacity, key → 400 [Test]; **absurd stay lengths are accepted (201) or fail with 500** (DEF-1) [Run] |
| Unknown resources → 404 | PASS | `existingValidation400And404AreUnchanged` [Test] |
| DTOs, not domain models | PASS | controllers return `BookingResponse`, `CabinResponse`, `BookingEventResponse` [Code] |
| OpenAPI accurate | **PARTIAL** | idempotency header, replay header, 409s, history, `nights`/`totalPrice`, `ApiError` present [Run, Test]; omissions in DEF-3 |

---

## 5. API Compatibility Assessment

- **Paths and methods:** all 10 original endpoints unchanged; one endpoint added (`GET /api/bookings/{id}/history`).
- **Success statuses and headers:** unchanged (200/201+`Location`/200/204); verified by the unmodified original tests.
- **Fields:** `BookingResponse` keeps its seven fields in order and appends `nights` and `totalPrice`; `CabinResponse` and both request records are unchanged.
- **Error body:** `ApiError {timestamp,status,error,message,fields}` unchanged; new 400/409 cases use it. 405/415 deliberately keep Spring's default body (Phase 2 brief).
- **Intended behaviour changes** (approved Q-4, Q-5 and listed in the README): over-capacity → 400; deleting a cabin with active bookings → 409; overlapping bookings → 409.
- **Compatibility gap:** DEF-1 — the list endpoints can be made to fail for all clients by one stored booking.

---

## 6. Idempotency Assessment

Design and behaviour match the Phase 2 brief: key stored only on success; record-equality comparison (JSON key order irrelevant, `jsonFormattingDoesNotMakeAPayloadDifferent`); replay preserves body and `Location`; mismatch → 409; per-key coordination via 64 striped `ReentrantLock`s held across check-create-store.

- **Lock ordering:** stripe → cabin lock(s) everywhere; nothing acquires them in the opposite order, so no cycle is possible [Code].
- **Expiry:** inclusive at exactly the TTL, measured with the injected `Clock`; eviction `removeIf` removes only expired entries, which are semantically absent, so evicting another stripe's key is safe [Code].
- **Weaknesses:** TTL not validated (DEF-2); unrelated keys sharing a stripe wait for each other, including while the holder waits for a cabin lock (head-of-line blocking, amplified by DEF-1); every keyed POST scans the whole registry (§13); the registry holds guest name and phone for 24 h (§12).
- **Honest limits** are stated in the README and class Javadoc: memory only, lost on restart, per instance.

---

## 7. Concurrency and Thread-Safety Assessment

- **Correct:** one lock per cabin from `ConcurrentHashMap.computeIfAbsent`; ascending acquisition with `distinct()`; reverse release in `finally` covering partial acquisition; immutable `Booking`/`Cabin` make lock-free reads safe; locks requested only for cabins that exist (pre-checks in `checkRequest`, `find`), so the lock map is bounded by cabins ever created.
- **Read-lock-recheck-retry:** implemented for update and cancel; if a booking moves while a thread waits, it releases the wrong locks and retries; after `MAX_LOCK_ATTEMPTS = 10` it throws 409. The retry and exhaustion branches are not deterministically tested (TQ-2).
- **Deadlock:** none evident; two-lock acquisition only on cabin moves, always ordered; confirmed by deadlock tests with opposite orders.
- **Lock hold time:** normally microseconds, but **unbounded** for long stays because pricing runs under the lock — measured 4.3 s and 282 s (DEF-1). `ReentrantLock.lock()` is uninterruptible with no timeout, so waiting request threads cannot give up.
- **Visibility window:** `save` happens before the history append and reads are lock-free, so a reader can briefly see a booking whose CREATED append then fails and is undone, or see a new booking with history `[]` (RISK-3). Realistically only an `OutOfMemoryError` makes the append fail.

---

## 8. Booking History Assessment

Append-only store with immutable per-booking lists swapped atomically in `ConcurrentHashMap.compute`; global `eventId`; snapshots are the immutable `Booking` instances; events appended under the same cabin lock as the write they record; a failed append undoes the write and propagates. Cancelled bookings leave the active store, so `GET /{id}` → 404 and lists exclude them, while `/history` → 200. All required behaviours are tested at unit, service and API level.

Points to note:
- If `undo.run()` itself throws, the original exception is replaced rather than attached (`recordOrUndo` has no `addSuppressed`) — RISK-4.
- Cancel appends before deleting while create/update save before appending; both orders are correct for their case but the asymmetry is uncommented.
- History is never pruned and stores personal data (§12).

---

## 9. Pricing Assessment

Correct and minimal: `BookingPriceCalculator.totalFor` sums `nightlyRateFor(cabin, night)` over `[checkIn, checkOut)` with `BigDecimal`, then `setScale(2, HALF_UP)`; the single private method is the seasonal-pricing extension point without speculative abstraction. Prices are stored on `Booking` and never recomputed from the cabin; repricing happens only when cabin or dates change.

Weaknesses:
- **O(nights)** work per price and no stay limit → DEF-1. `nights` is computed with `Math.toIntExact`, which throws after save for stays over 2³¹−1 nights → DEF-1(b).
- Seed totals are hard-coded in `BookingRepository` (2700.00, 1300.00) rather than calculated; correct today and cross-checked by `seededBookingPricesMatchTheCalculator`, but they would silently diverge if seed rates changed (IMP-6).

---

## 10. Test Quality Assessment

**Strengths**
- Clear split: pure unit tests (overlap, calculator, registries, history repository); service tests on hand-wired real components (`ServiceFixture`); MockMvc API tests; one real-HTTP test (`RANDOM_PORT` + REST Assured) that exercises Tomcat threads end to end.
- Concurrency tests use `CountDownLatch` start gates, a `CyclicBarrier`, bounded `Future.get` timeouts and `shutdownNow` + `awaitTermination` in `finally`; no `Thread.sleep` anywhere in `src/test` [Code].
- Assertions target final repository state and invariants (exactly one stored booking, pairwise no-overlap, history contents), not timing.
- Mutation experiments show the booking and idempotency race tests fail when coordination is removed.
- MockMvc classes that mutate state use `@DirtiesContext(AFTER_EACH_TEST_METHOD)`; the REST Assured test isolates rounds by unique dates and keys.

**Gaps (confirmed)**

| ID | Gap | Evidence |
| --- | --- | --- |
| TQ-1 | `cabinRateUpdateRacingWithBookingCreationPricesWithOneConsistentRate` cannot detect removal of the rate-update lock: it accepts either price, and `Cabin` immutability makes mixed pricing impossible anyway | [Mutation] 0 failures with the lock removed |
| TQ-2 | Read-lock-recheck-retry branch and retry exhaustion (409 after 10 attempts) are never exercised deterministically; the cancel race test counts both orderings but asserts only their sum | no test references `MAX_LOCK_ATTEMPTS` or the exhaustion message [Code] |
| TQ-3 | `HttpConcurrencyRestAssuredTest` maps `Outcome::value` without first asserting success, so a thread exception surfaces as a confusing NPE/null rather than its cause | lines 44 and 66 [Code] |
| TQ-4 | `ErrorContractApiTest` and `OpenApiDocumentationTest` share Spring's cached context with dirtying classes but have no `@DirtiesContext`. Safe today (they only make rejected or read-only requests), but adding a successful write there would make id-dependent assertions in other classes order-dependent | [Code] |
| TQ-5 | No test for stay-length limits (none exist — DEF-1) | [Code] |

---

## 11. SOLID and Code Quality Assessment

| Aspect | Assessment |
| --- | --- |
| Single responsibility | Good. Controllers map HTTP only; `BookingService` holds rules and coordination; `BookingPriceCalculator`, `CabinLockRegistry`, `IdempotencyRegistry`, `BookingHistoryRepository` each own one concern. `BookingService` is the largest class (~220 lines) but cohesive. |
| Open/closed | Pricing extension point is one private method; overlap rule is one model method. Adequate without speculative abstraction. |
| Dependency inversion | Concrete classes, no interfaces — consistent with the "no unnecessary abstractions" rule; testability achieved by hand-wiring real components. |
| Each abstraction's purpose | `CabinLockRegistry` (shared by two services, own concurrency concern), `IdempotencyRegistry` (own concurrency + time), `BookingPriceCalculator` (pricing change point), `BookingCreation` (carries the replay flag to the controller), `ClockConfig` (testable time), `OpenApiConfig` (documentation). None is gratuitous. |
| Constructor injection | Used everywhere with `final` fields. |
| Immutability | Models and DTOs immutable; history lists immutable copies; `BadRequestException` copies its field map. |
| Collections | `ConcurrentHashMap` for stores and locks; immutable `List.copyOf` for history; fixed lock array for stripes. Appropriate. |
| Exception handling | No swallowed exceptions; compensation rethrows. Minor: no `addSuppressed` on failed undo (RISK-4). |
| Resource management | Locks always released in `finally`; no I/O resources. |
| Naming / packages | Clear names. Minor inconsistency: `CabinLockRegistry` lives in `concurrency`, `IdempotencyRegistry` in `service` (deliberate, to avoid a package cycle via `BookingCreation`). |
| Dependencies | None added; the previously unused REST Assured dependency is now used. |
| Clock usage | History and idempotency use the injected `Clock`; `ApiError.timestamp` still uses `Instant.now()` (pre-existing). |

---

## 12. Security and Data Handling Assessment

The API has **no authentication or authorisation**; every observation below assumes any network caller can reach every endpoint, as before Phase 2.

| Check | Status | Evidence |
| --- | --- | --- |
| Conflict messages hide other guests' details | PASS | message has cabin and dates only; API test asserts name and phone absent [Test, Run] |
| Input validation | PARTIAL | Bean Validation, capacity, key format enforced; **no bound on stay length or dates** (DEF-1); **no `@Size` on `guestName`/`phone`**, so very large strings are stored and duplicated into history and the idempotency registry (IMP-4) |
| Idempotency keys not logged | PASS | no logging in `src/main` at all [Code] |
| Guest data in history | RISK | each event stores full `before`/`after` snapshots including name and phone; kept for the life of the process, still served after cancellation, ids are sequential and enumerable (RISK-5). This extends, rather than introduces, the existing exposure of active bookings. |
| No stack traces in errors | PASS | no `server.error.*` overrides; the 500 observed in DEF-1 returned `{timestamp,status,error,path}` only [Run] |
| Denial of service | FAIL (DEF-1) | one request can hold a cabin lock for minutes and make list endpoints fail [Run] |

---

## 13. Performance Assessment

At lodge scale (tens of cabins, hundreds of bookings) none of the following matters except DEF-1.

| Area | Observation | Practical impact |
| --- | --- | --- |
| Lock contention | Per-cabin; other cabins and reads unaffected (measured ~4 ms during a 3.9 s hold) | Fine, **except** pricing under the lock with unbounded stays (DEF-1) |
| Price calculation | O(nights) `BigDecimal` additions | Negligible for real stays; 35.8M nights = 4.3 s, 2.15B nights = 282 s |
| `findByCabinId` | Sorts **all** bookings, then filters, on every create/update (under the lock) and cabin delete | O(N log N) per write; irrelevant below ~10⁵ bookings |
| Idempotency eviction | Full scan of the registry on every keyed POST, under a stripe lock | O(keys in last 24 h); irrelevant at front-desk volumes |
| Registry growth | Bounded by TTL; lock array fixed at 64 | Fine |
| Cabin lock map | One lock per cabin ever locked, never removed | Bounded by cabins; fine |
| History growth | Unbounded, one immutable list copy per append (O(events per booking)) | Fine for realistic histories; grows for process lifetime |
| Reads | Lock-free, immutable objects; list endpoints sort on each call | Fine; but **any** stored booking whose `nights` overflows breaks every list call (DEF-1) |

---

## 14. Confirmed Defects

Priority order. Recommended fixes are **not** implemented.

### DEF-1 — Unbounded stay length (HIGH)

- **Where:** `BookingService.checkRequest` only checks `checkOut > checkIn`; `BookingPriceCalculator.totalFor` loops per night and runs inside `cabinLocks.withCabinLock(...)` (create) / `underBookingLocks(...)` (update), and inside the idempotency stripe lock for keyed requests; `BookingPriceCalculator.nights` uses `Math.toIntExact`; `toResponse` is called after the save and history append, outside `recordOrUndo`.
- **Reproduced [Run]:**
  1. `+100000-01-01` check-out → 201 in 4.3 s; a concurrent normal booking for the same cabin waited 3.8 s.
  2. New cabin, check-out `+5885000-01-01` → 500 after 281.9 s; the booking **was saved** (cabin delete then returned 409 "has active bookings"); `GET /api/bookings` and `GET /api/bookings?cabinId=4` then returned **500 for every caller**.
  3. A realistic typo (`2207` instead of `2027`) would be accepted, priced at ~180 years and block the cabin.
- **Impact:** denial of service on a cabin; an existing endpoint broken for all clients; success reported as failure (booking and CREATED event stored behind a 500).
- **Fix:** in `checkRequest` (before any lock), reject stays longer than a maximum (e.g. 365 nights, or a configurable `lodge.booking.max-nights`) with `400` and `fields.checkOut`; optionally also bound how far ahead check-in may be. With the bound, `nights` cannot overflow; computing it once as a validated value removes the residual risk. Add unit and API tests (TQ-5).

### DEF-2 — Idempotency TTL not validated (LOW)

- **Where:** `IdempotencyRegistry` constructor accepts any `Duration` from `lodge.idempotency.ttl`.
- **Scenario [Code]:** `PT0S` or a negative value makes every entry expired on the next request, silently disabling replay; a client retry then creates a second booking or gets an overlap 409.
- **Fix:** reject non-positive TTL at construction (`IllegalArgumentException`, so start-up fails); add a unit test.

### DEF-3 — OpenAPI omissions (LOW)

- **Where:** `BookingController`, `CabinController`, `OpenApiConfig` [Run: `/v3/api-docs`].
- `DELETE /api/bookings/{id}` documents only 204/404 but can return 409 on retry exhaustion; the `PUT` 409 description mentions only overlap.
- `400` for a non-numeric id is documented on `GET /api/bookings/{id}` only — not on `/history`, `PUT`, `DELETE` or any cabin `{id}` operation.
- "24 hours" is hard-coded in the description although the TTL is configurable.
- **Fix:** add the missing `@ApiResponse` entries; describe the TTL as the configurable default.

---

## 15. Risks and Limitations

| ID | Risk / limitation | Notes |
| --- | --- | --- |
| RISK-1 | In-memory only | Bookings, history and keys lost on restart (documented) |
| RISK-2 | Single-JVM coordination | Locks and idempotency do not span instances (documented) |
| RISK-3 | Visibility of undone writes | Lock-free readers may briefly see a booking whose CREATED append fails and is undone, or `[]` history for a new booking; realistically only under `OutOfMemoryError`. Not mentioned in README. |
| RISK-4 | Lost exception on failed undo | `recordOrUndo` rethrows the undo's exception, dropping the original; use `addSuppressed` |
| RISK-5 | Personal data retention | History and the idempotency registry keep name and phone (history indefinitely, after cancellation, enumerable by sequential id); no authentication |
| RISK-6 | Head-of-line blocking on stripes | Unrelated keys sharing one of 64 stripes wait for each other, including while the holder waits for a cabin lock |
| RISK-7 | Uninterruptible locks | `ReentrantLock.lock()` has no timeout; combined with DEF-1, request threads can pile up |
| RISK-8 | Past check-in dates accepted | Deliberate (Q-9) because the unchangeable `createsABooking` uses fixed 2027 dates |
| RISK-9 | Test-context sharing | See TQ-4 |

---

## 16. Recommended Improvements

Ordered by value; none require new frameworks or interfaces.

| ID | Improvement | Addresses |
| --- | --- | --- |
| IMP-1 | Maximum-stay validation before locking, plus tests | DEF-1, TQ-5 |
| IMP-2 | Validate TTL > 0 at start-up | DEF-2 |
| IMP-3 | Complete OpenAPI responses; describe TTL as configurable | DEF-3 |
| IMP-4 | `@Size(max=…)` on `guestName` and `phone` | §12 |
| IMP-5 | Strengthen tests: deterministic retry/exhaustion test using `CabinLockRegistry` and latches (TQ-2); a rate-update test that proves the update waits while the cabin lock is held (TQ-1); assert `Outcome::succeeded` before mapping in the REST Assured test (TQ-3); optional `@DirtiesContext` or a comment on the two shared-context classes (TQ-4) | TQ-1–TQ-4 |
| IMP-6 | `addSuppressed` in `recordOrUndo`; comment on append/save order; mention the visibility window in the README | RISK-3, RISK-4 |
| IMP-7 | Document personal-data retention in history; optionally mask phone in history snapshots | RISK-5 |
| IMP-8 | Only if volume grows: per-cabin index for overlap checks, amortised eviction | §13 |

---

## 17. Final Verdict

**NOT APPROVED.**

Every Phase 2 requirement for overlap, idempotency, concurrency, history and pricing is implemented and verified (§4), the original API contract and tests are intact, the design avoids unnecessary abstraction, and the concurrency tests demonstrably detect missing coordination.

The verdict is driven by a single confirmed, reproduced defect: **DEF-1**. With no limit on stay length, one unauthenticated request can hold a cabin lock for minutes, store a booking while returning 500, and make `GET /api/bookings` fail for every client until that booking is cancelled. Breaking an existing endpoint is incompatible with the "preserve existing behaviour" and "invalid requests return 400" requirements, so the work cannot be approved as-is even though the input is extreme; the typo case (`2207`) shows the same gap affects ordinary use.

The fix is small, local and low-risk (IMP-1 with tests). Once DEF-1 is fixed and verified, and DEF-2/DEF-3 addressed or accepted, the assessment would be **APPROVED WITH MINOR ISSUES**, the remaining items being test-quality and documentation improvements rather than functional defects.

No source code was changed during this assessment.

---

## Addendum — Defect Resolution (after approval of this assessment)

The confirmed defects were fixed after this assessment was approved. The assessment above is left as written; this addendum records the fixes.

| Defect | Fix | Tests |
| --- | --- | --- |
| DEF-1 | `BookingService.MAX_NIGHTS = 365`; `checkRequest` rejects longer stays with `400 "Stay is too long"`, `fields.checkOut`, **before any lock is taken**. Stays can no longer overflow `nights` or hold a cabin lock during pricing. | `BookingServiceTest$StayLength` (4: exactly 365 accepted; 366 rejected and nothing stored; `2207` and `+100000` typos rejected; over-long update rejected with booking and history unchanged); `BookingRulesApiTest.aStayLongerThan365NightsIs400AndIsNotStored` |
| DEF-2 | `IdempotencyRegistry` constructor throws `IllegalArgumentException` for a null, zero or negative TTL, so a bad `lodge.idempotency.ttl` stops start-up instead of silently disabling replay. | `IdempotencyRegistryTest.refusesANonPositiveTtlBecauseItWouldSilentlyDisableReplay` |
| DEF-3 | Added `409` (retry exhaustion) and `400` (non-numeric id) to `DELETE /api/bookings/{id}`; `400` for non-numeric id on booking history and PUT, and on cabin GET/PUT/DELETE by id; PUT `409` description includes retry exhaustion; 400 descriptions mention the 365-night limit; TTL described as `lodge.idempotency.ttl` (default 24 hours). | `OpenApiDocumentationTest` asserts the new responses |

Also updated: README (stay limit, TTL must be positive, the visibility window noted as RISK-3).

**Verification.** Full suite `mvn -o -B test`: **119 tests, 0 failures, 0 errors**. Mutation check: with the stay-length check disabled, 4 of the new tests fail; restored afterwards.

**Not changed** (risks and improvements, not defects): TQ-1–TQ-4, RISK-4 (`addSuppressed`), RISK-5 (personal data retention), `@Size` on name/phone, performance items.

**Verdict after fixes: APPROVED WITH MINOR ISSUES** — the remaining items are test-quality, documentation and hardening improvements, not functional defects.
