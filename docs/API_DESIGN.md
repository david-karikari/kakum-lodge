# Kakum Lodge Cabins API — API Design and Technical Decisions (Phase 1)

| | |
| --- | --- |
| **Date** | 2026-12-20 |
| **Baseline** | [EXISTING_SYSTEM_ASSESSMENT.md](EXISTING_SYSTEM_ASSESSMENT.md) (Phase 0). Defect IDs `D1`–`D9` and risk IDs `R1`–`R8` refer to that document. |
| **Status** | The section below describes the final API. From §1 on, this is the original Phase 1 design record, written before implementation; see the appendices for what changed. |
| **Approval** | Items marked **⚑ Q-n** were open questions, collected in §13; all were decided before Phase 2. |

---

## The final API, as built

This section describes the API exactly as it is implemented and tested at submission. Everything after it, from §1 on, is the **original Phase 1 design record**: the options weighed and the decisions approved before any code was written. Where the build differs from that plan, the appendices at the end say what changed and why. For the reasoning behind each decision in its final form, see [IMPLEMENTATION_DECISIONS.md](IMPLEMENTATION_DECISIONS.md).

**Endpoints.** All are under `/api/v1` and accept and return `application/json` only. The unversioned `/api/...` paths of the original project return `404`; an incompatible change in future gets `/api/v2`.

| Method | URI | Success | Errors |
| --- | --- | --- | --- |
| GET | `/api/v1/cabins` | 200 `CabinResponse[]` by id | — |
| GET | `/api/v1/cabins/{id}` | 200 `CabinResponse` | 400 (non-numeric id), 404 |
| GET | `/api/v1/cabins/available?checkIn&checkOut[&guests=1]` | 200 `CabinAvailabilityResponse[]`, cheapest first | 400 (missing or invalid parameter, check-out not after check-in, more than 365 nights, guests < 1) |
| POST | `/api/v1/cabins` | 201 + `Location`, `CabinResponse` | 400 |
| PUT | `/api/v1/cabins/{id}` | 200 `CabinResponse` | 400, 404, 409 (`sleeps` below a booked party) |
| DELETE | `/api/v1/cabins/{id}` | 204 | 404, 409 (cabin has active bookings) |
| GET | `/api/v1/bookings[?cabinId=]` | 200 `BookingResponse[]` by id | 400 (non-numeric `cabinId`) |
| GET | `/api/v1/bookings/{id}` | 200 `BookingResponse` | 400, 404 (unknown or cancelled) |
| GET | `/api/v1/bookings/{id}/history` | 200 `BookingEventResponse[]`, oldest first, also after cancellation | 400, 404 (id never seen) |
| POST | `/api/v1/bookings` (optional `Idempotency-Key`) | 201 + `Location`, `BookingResponse`; on a replay also `Idempotent-Replayed: true` | 400, 404 (cabin), 409 (overlap, or key reused with a different body) |
| PUT | `/api/v1/bookings/{id}` | 200 `BookingResponse` | 400, 404, 409 (overlap) |
| DELETE | `/api/v1/bookings/{id}` | 204 (cancels; history is kept) | 400, 404 |

On every endpoint: `405` (with `Allow`) for an unsupported method, `415` (with `Accept: application/json`) for a non-JSON body, `406` when the client accepts only a non-JSON type, `404` for an unknown URL, a generic `500` for an unexpected failure, and on writes `409` "The request clashed with another change; please retry" if the database reports a deadlock or lock failure.

**Bodies.**

- `CabinRequest = {name ≤ 100 chars, sleeps ≥ 1, nightlyRate > 0 with at most 2 decimals}`, all required; `CabinResponse = {id, name, sleeps, nightlyRate}`, with `nightlyRate` always shown to 2 decimals.
- `BookingRequest = {cabinId, checkIn, checkOut, guests ≥ 1, guestName ≤ 100 chars, phone ≤ 30 chars of digits, spaces and + ( ) - . /}`, all required.
- `BookingResponse = {id, cabinId, checkIn, checkOut, guests, guestName, phone, nights, totalPrice}`. `nights` and `totalPrice` are the only fields added to the original response.
- `BookingEventResponse = {eventId, bookingId, type: CREATED | UPDATED | CANCELLED, occurredAt, before, after}`. `before` and `after` are `BookingResponse` snapshots with the phone masked to its last 4 characters.
- `CabinAvailabilityResponse = {cabinId, name, sleeps, nights, totalPrice}`.
- A body with several missing fields, even `{}`, gets one `400` naming every one of them (`"must not be null"` or `"must not be blank"`).
- `ApiError = {timestamp, status, error, message, fields}` for every error. Every input error names its field, including the date rules (`fields.checkOut`). `fields` names the offending field, for example `{"guestName": "must be at most 100 characters"}`, and is `{}` when no single field is at fault.

**Rules.**

| Rule | Behaviour |
| --- | --- |
| Overlap | Stays are half-open `[checkIn, checkOut)`; back-to-back stays are allowed. Only active bookings count, and an update ignores itself. |
| Dates | Check-out after check-in; at most 365 nights. Past dates are accepted (deferred). |
| Capacity | `guests` ≤ the cabin's `sleeps`. |
| Idempotency | Keys are 1–255 characters, stored in PostgreSQL with the booking for `lodge.idempotency.ttl` (default 24 h), so replay works after a restart and on any instance. Same key and equal body → replay. Same key and different body → 409. Failed requests store nothing. Concurrent requests with one key wait for the first and replay its result. Keys are global, not per client, so clients should use a fresh UUID per booking attempt. |
| Price | Sum of each night's rate when booked, stored on the booking. A rate change never alters an existing booking. An update re-prices only if the cabin or dates change. |
| History | Append-only table, with before/after snapshots stored as JSON and written in the same transaction as the change; phone masked in responses. Event ids are unique and follow each booking's order of changes; there is no global order across bookings. Seeded bookings start with empty history. |
| Concurrency | Each write is one transaction that locks the rows it depends on (`SELECT … FOR UPDATE`): the booking first, then cabins in ascending id order. An exclusion constraint in the database refuses overlapping stays as a backstop. Works across application instances. |

**Compatibility.** The original verbs, status codes and `ApiError` shape are unchanged. The paths moved under `/api/v1`; at the project owner's decision, the original tests had their URLs, and nothing else, changed to match, and they pass. Intentional changes are additive (new fields, endpoints and an optional header) or stricter (input limits, phone characters, rates above 0, JSON only, `409` for capacity cuts), and are listed in the appendices.

**Known risks.** There is no authentication or authorisation. Any caller can list bookings, which show guest names and full phone numbers, and read any booking's history. History snapshots mask phone numbers to their last 4 digits but keep guest names, since a dispute needs to know who the booking was for. Ids are sequential and easy to guess. These risks are accepted for the lab and listed first among future improvements in HANDOVER §10.

**Routing note.** `/api/v1/cabins/available` is a literal path, and Spring prefers a literal path over the pattern `/api/v1/cabins/{id}`, so `available` is never parsed as a cabin id. A request without parameters gets `400` asking for `checkIn` and `checkOut`; a test checks this.


---

## 1. Purpose and Scope

This document fixes the behaviour and internal design that Phase 2 will implement, so that the implementation is a mechanical exercise against an agreed contract.

**In scope** — the six business requirements:

| # | Requirement | Addressed in |
| --- | --- | --- |
| 1 | Prevent overlapping bookings for the same cabin | §4, §6 |
| 2 | Retry-safe booking creation | §5 |
| 3 | Preserve booking history | §7 |
| 4 | Prepare for seasonal pricing | §8 |
| 5 | Preserve existing endpoints and behaviour | §2, §10 |
| 6 | Appropriate statuses and consistent errors | §9 |

**Also proposed** (Phase 0 defects that sit next to these requirements; each needs approval because it changes current behaviour): guest capacity check (`D6`), cabin deletion with active bookings (`D8`), past check-in dates (`D7`), OpenAPI accuracy (`D9`).

**Out of scope**: a database, authentication, multiple application instances, a guest entity, payments, currency handling.

**Design principles applied**

- Keep the existing layering: controller (HTTP only) → service (rules, orchestration) → repository (storage).
- Constructor injection with `final` fields, as today.
- Immutable models; new data types are Java records.
- **No interfaces, factories, builders or strategy hierarchies.** Each new class below exists for a stated, concrete reason (its own concurrency or time concern, or a single place for a rule that will change). There is only one implementation of anything, so an interface would add nothing yet.

---

## 2. Existing API Contract

Unchanged from Phase 0 §5. Repeated briefly here because §10 builds on it.

| Method | URI | Success | Body |
| --- | --- | --- | --- |
| GET | `/api/cabins` | 200 | `CabinResponse[]` sorted by id |
| GET | `/api/cabins/{id}` | 200 | `CabinResponse` |
| POST | `/api/cabins` | 201 + `Location` | `CabinResponse` |
| PUT | `/api/cabins/{id}` | 200 | `CabinResponse` |
| DELETE | `/api/cabins/{id}` | 204 | — |
| GET | `/api/bookings[?cabinId=]` | 200 | `BookingResponse[]` sorted by id |
| GET | `/api/bookings/{id}` | 200 | `BookingResponse` |
| POST | `/api/bookings` | 201 + `Location` | `BookingResponse` |
| PUT | `/api/bookings/{id}` | 200 | `BookingResponse` |
| DELETE | `/api/bookings/{id}` | 204 | — |

`CabinResponse = {id, name, sleeps, nightlyRate}`
`BookingResponse = {id, cabinId, checkIn, checkOut, guests, guestName, phone}`
`ApiError = {timestamp, status, error, message, fields}`

---

## 3. Proposed API Changes

All changes are **additive**. No path, method, success status, header or existing response field changes.

| Change | Kind | Requirement |
| --- | --- | --- |
| `POST /api/bookings` accepts optional request header `Idempotency-Key` | New optional header | 2 |
| `POST /api/bookings` replay responses carry `Idempotent-Replayed: true` | New response header | 2 |
| `POST` / `PUT /api/bookings` return `409 Conflict` on overlap | New error status | 1, 6 |
| `BookingResponse` gains `totalPrice` (decimal) | New response field | 4 |
| `GET /api/bookings/{id}/history` (read-only) **⚑ Decision Q-1** | New endpoint | 3 |
| Framework errors (malformed JSON, type mismatch, 405, 415, 500) use the `ApiError` body | Error body shape made consistent; statuses unchanged | 6 |
| `POST` / `PUT /api/bookings` return `400` when guests > cabin `sleeps` **⚑ Decision Q-4** | New validation | D6 |
| `DELETE /api/cabins/{id}` returns `409` when the cabin has active bookings **⚑ Decision Q-5** | New error status | D8 |

Request bodies are unchanged. Clients cannot set a price.

---

## 4. Booking Overlap Semantics

### 4.1 Rule

A stay occupies the **nights** from `checkIn` up to, but not including, `checkOut`: the half-open interval `[checkIn, checkOut)`. A guest leaves on the morning of `checkOut`, so that day is free for the next arrival.

Two stays on the same cabin overlap if and only if:

```
existing.checkIn < requested.checkOut  &&  requested.checkIn < existing.checkOut
```

### 4.2 Why it works

Two intervals **do not** overlap exactly when one ends before (or on the day) the other starts:

```
requested.checkOut <= existing.checkIn   ||   existing.checkOut <= requested.checkIn
```

Negating this (De Morgan) gives the overlap condition above. It is two comparisons, has no special cases, and covers every arrangement: partial overlap on either side, one stay containing the other, and identical stays. It relies on the existing rule `checkOut > checkIn` (every stay has at least one night), which is checked first.

### 4.3 Examples

Existing booking: cabin 2, `2026-12-20 → 2026-12-23` (nights of the 20th, 21st, 22nd).

| Requested | `ex.in < req.out` | `req.in < ex.out` | Result | Why |
| --- | --- | --- | --- | --- |
| 12-17 → 12-20 | 20 < 20 ✗ | — | **Allowed** | Adjacent: leaves the morning the other arrives |
| 12-23 → 12-26 | 20 < 26 ✓ | 23 < 23 ✗ | **Allowed** | Adjacent: arrives the morning the other leaves |
| 12-18 → 12-21 | ✓ | ✓ | **409** | Overlaps the night of the 20th |
| 12-22 → 12-25 | ✓ | ✓ | **409** | Overlaps the night of the 22nd |
| 12-21 → 12-22 | ✓ | ✓ | **409** | Inside the existing stay (this is the case Phase 0 confirmed is accepted today) |
| 12-19 → 12-24 | ✓ | ✓ | **409** | Contains the existing stay |
| 12-20 → 12-23 | ✓ | ✓ | **409** | Identical |
| Any dates, cabin 1 | — | — | **Allowed** | Only the same cabin is checked |

### 4.4 Why adjacent bookings must be allowed

With a closed interval (`<=`), a cabin could never be turned over the same day: one guest checking out on the 23rd would block another checking in on the 23rd. That wastes a night of revenue for no operational reason. It would also contradict how `checkOut` already behaves today: a one-night stay is `checkIn + 1`, so `checkOut` is plainly the departure day, not a night that is occupied.

### 4.5 Which bookings are checked

- Only **active** bookings on the **same cabin**. Cancelled bookings never block (§7 removes them from the active store).
- **Create**: the requested stay against every active booking of `request.cabinId`.
- **Update** of booking `B`: the new stay against every active booking of the **new** `cabinId` **except `B` itself** (`other.id != B.id`). Without the exclusion, re-saving a booking unchanged, or shifting it by a day within its own dates, would conflict with itself.
- When the update moves `B` to a different cabin, `B` is not in the new cabin's bookings anyway; the exclusion is harmless.

### 4.6 Update that overlaps another booking

The update is **rejected whole** with `409 Conflict`. The booking keeps its previous values (nothing is written, no history event is recorded). It is not partially applied, and the API does not move the other booking. The error message names the cabin and the clashing dates but **not** the other guest's name or phone (that is someone else's personal data):

```json
{
  "timestamp": "2026-12-20T09:14:03.120Z",
  "status": 409,
  "error": "Conflict",
  "message": "Cabin 2 is already booked from 2026-12-20 to 2026-12-23",
  "fields": {}
}
```

### 4.7 Where the rule lives

As an instance method on the immutable model, so it is one line, unit-testable without Spring, and impossible to apply inconsistently:

```java
// Booking (Phase 2)
public boolean overlaps(LocalDate otherCheckIn, LocalDate otherCheckOut) {
    return checkIn.isBefore(otherCheckOut) && otherCheckIn.isBefore(checkOut);
}
```

No separate validator class: there is one rule with one caller.

### 4.8 Order of checks on create / update

1. Bean Validation on the body → `400` with `fields` (existing behaviour).
2. Booking exists (update only) → `404` (existing behaviour; checked first today).
3. Cabin exists → `404` (existing).
4. `checkOut` after `checkIn` → `400` (existing).
5. Guests ≤ cabin `sleeps` → `400` (**⚑ Q-4**).
6. No overlap → `409` (new; done while holding the cabin lock, §6).

Steps 1–4 stay in today's order so existing error statuses for existing inputs do not change.

---

## 5. Idempotency Contract

> **Superseded in part.** This section is the Phase 1 plan. The contract a client sees is what was built (optional `Idempotency-Key` on `POST /api/bookings`, requests compared as values, replay of the original `201` with `Idempotent-Replayed: true`, `409` for the same key with a different request, nothing stored for a failed request, expiry after 24 hours, in memory only), but these details changed:
> - **Concurrent requests with the same key (§5.3 case 5, §5.4, §5.5).** They do **not** get `409 "still being processed"`. Same-key requests queue on a per-key lock (64 striped `ReentrantLock`s in `IdempotencyRegistry`); the first creates the booking, and each later one then gets a replay of the same `201`. There is no `IN_PROGRESS` state, no `putIfAbsent` reservation and no `release`: a key is stored only after the booking was created. Decision Q-2 was changed after review; see IMPLEMENTATION_DECISIONS decision 7.
> - **Lock order (§5.5 point 3).** The idempotency step is no longer lock-free and before the cabin lock: the key's lock is held around the whole creation, and the order is always key lock → cabin lock, never the reverse, so it cannot deadlock.
> - **Key value (§5.2).** Whitespace is not trimmed. A blank key or one over 255 characters gets `400` with `fields: {"Idempotency-Key": "must be 1-255 characters and not blank"}`.
> - **Retention (§5.6).** Expired keys are removed on each keyed `POST`. The 24 hours is a setting, `lodge.idempotency.ttl` (default `PT24H`); a zero or negative value stops start-up.
> - **Key scope.** Keys are global, not per client, so clients should send a fresh UUID.
> - **Storage and coordination (later change).** The in-memory store and the striped locks above were themselves replaced when the API moved to PostgreSQL. Keys are now rows in the `idempotency_key` table, written in the same transaction as the booking; same-key requests are serialised by a transaction-scoped advisory lock on the key's hash, on any instance; keys survive restarts. §5.5's `ConcurrentHashMap` and §5.7's restart and multi-instance limitations no longer apply.
>
> See [The final API, as built](#the-final-api-as-built), IMPLEMENTATION_DECISIONS decision 7 and the `IdempotencyRegistry` row in HANDOVER.

### 5.1 Options considered

| Option | Verdict |
| --- | --- |
| **A. Do nothing; rely on the overlap rule** | Rejected as the only mechanism. An exact retry of a booking would now get `409`, so no duplicate is created, but the client sees an error for a booking that **succeeded**, and cannot tell "my first try worked" from "someone else took the dates". |
| **B. Server-side payload fingerprint (dedupe identical bodies within N minutes)** | Rejected. The server has to guess intent: two deliberate, identical requests would be wrongly merged, and the dedupe window is arbitrary. |
| **C. Client-supplied `Idempotency-Key` header, optional** | **Chosen.** The client states intent explicitly; widely used (Stripe, IETF draft `draft-ietf-httpapi-idempotency-key-header`); optional, so existing clients are untouched. |
| **D. Client-generated booking id (PUT-to-create)** | Rejected. Changes the URI contract and id generation (tests assert server ids `3`, `4`). |

Option A still applies as a second line of defence: even without a key, a retried booking cannot create a **double-booking** of the same cabin. It can only produce a `409`.

### 5.2 Header

- Name: `Idempotency-Key`. Applies to **`POST /api/bookings` only**. `PUT` is already idempotent (full replacement); `DELETE` already has the same end state on repeat (`204` then `404`, which is existing, tested behaviour).
- Value: any non-blank string of 1–255 characters. Clients should send a UUID. Leading/trailing whitespace is trimmed. A blank or over-long value → `400`, `fields: {"Idempotency-Key": "must be 1-255 characters"}`.
- On other endpoints the header is ignored.

### 5.3 Behaviour

The "payload" compared is the **deserialised `BookingRequest` record**, compared with `equals()` (records give structural equality). This means JSON key order and whitespace between tokens do not matter, but any difference in a field value (including `"Ama"` vs `"Ama "`) counts as a different payload.

| # | Situation | Response |
| --- | --- | --- |
| 1 | **No header** | Exactly today's behaviour (plus the new overlap/capacity rules). Nothing stored. |
| 2 | **New key** | Key is reserved, booking is created normally. On `201` the response (body + booking id) is stored against the key. If creation fails (`400`/`404`/`409`), the reservation is **removed** and the error returned, so the client may fix the request and retry with the same key. |
| 3 | **Same key, identical payload, first request completed** | **`201 Created`**, same `Location`, the **same body as the first response** (a snapshot), and header `Idempotent-Replayed: true`. No new booking, no history event. The snapshot is returned even if the booking was later updated or cancelled; the replay answers "what happened to *this request*", not "what is the booking now". |
| 4 | **Same key, different payload** | **`409 Conflict`**, message `"Idempotency-Key has already been used with a different request"`. Nothing is created. |
| 5 | **Same key, identical payload, first request still in progress** (concurrent duplicate) | **`409 Conflict`**, message `"A request with this Idempotency-Key is still being processed; retry later"`. Nothing is created. The client's next retry gets case 3 (or case 2 if the first failed). **⚑ Decision Q-2** (alternative: make the second request wait). |
| 6 | **Same key, key expired** | Treated as a new key (case 2). |

Why `409` in case 5 rather than waiting: it needs no futures, timeouts or thread blocking, and guarantees no duplicate. A booking request completes in milliseconds, so a real client will almost never hit it, and if it does, its normal retry succeeds.

### 5.4 State machine for one key

```mermaid
stateDiagram-v2
    [*] --> Absent
    Absent --> InProgress: POST with key<br/>(putIfAbsent wins)
    InProgress --> Completed: booking created (201)<br/>store response snapshot
    InProgress --> Absent: creation failed (400/404/409)<br/>remove reservation
    Completed --> Completed: same payload → replay 201
    InProgress --> InProgress: same key arrives → 409 "in progress"
    Completed --> Completed: different payload → 409 "different request"
    Completed --> Absent: 24 h elapsed (expired, lazily evicted)
```

### 5.5 How it prevents duplicates (and is atomic)

Storage: `ConcurrentHashMap<String, IdempotencyEntry>`, where the entry holds the original `BookingRequest`, a state (`IN_PROGRESS` / `COMPLETED`), the stored response (when completed) and `createdAt`.

1. `putIfAbsent(key, inProgress(request, now))` is a single atomic operation. Of any number of concurrent requests with the same key, **exactly one** gets `null` back (it "wins") and proceeds. All others receive the existing entry and are answered from it (case 3, 4 or 5), never reaching booking creation.
2. Only the winning thread changes the entry afterwards: `replace(key, inProgress, completed)` on success, `remove(key, inProgress)` on failure (in a `finally`, so an unexpected exception cannot leave a key stuck in `IN_PROGRESS`).
3. The idempotency step takes **no locks** and is done **before** the cabin lock is taken (§6), so it cannot participate in a deadlock.

### 5.6 Retention

- Completed keys are kept for **24 hours** from creation (**⚑ Q-3**), long enough for any realistic client retry policy.
- Eviction is lazy: an expired entry found on lookup is treated as absent (removed with `remove(key, expiredEntry)` and the reservation retried). In addition, each keyed POST runs `entries.values().removeIf(expired)`; at lodge volumes (tens of bookings a day) this scan is negligible, and it bounds memory to roughly one day of keyed requests (`R8`). No scheduler is needed, so no `@EnableScheduling` configuration change.
- "Now" comes from an injected `java.time.Clock` bean so tests can advance time deterministically instead of sleeping.

### 5.7 Limitations (stated plainly)

- **Application restart:** all keys are lost (as are all bookings, since storage is in memory, `R7`). A client retrying an old key after a restart is treated as a new request.
- **Multiple instances:** each JVM has its own key store. Two instances behind a load balancer could each accept the same key once. This design gives **no guarantee** across instances. That would need a shared store (database unique constraint on the key, or Redis `SET NX`).
- The guarantee is therefore: *within one running instance, for 24 hours, one key creates at most one booking.*

---

## 6. Concurrency Strategy

> **Superseded in part.** This section is the Phase 1 plan. The strategy was built as described (one `ReentrantLock` per cabin around check-then-write, locks taken in ascending cabin id, history appended inside the lock, read-lock-recheck-retry when a booking moves), but these details changed:
> - **Classes (§6.4).** There is no `CabinLocks`. `concurrency/CabinLockRegistry` owns the lock objects and the ascending order (`withCabinLocks`, `withCabinLock`). `service/BookingLocks` decides which cabins a booking write must lock and runs the recheck-retry: at most `MAX_LOCK_ATTEMPTS = 10` attempts, then `409 "Booking … is being changed by another request; please retry"`.
> - **Cabin updates (§6.5, last row).** A cabin update takes that cabin's lock, because it now checks capacity against existing bookings (`409` if `sleeps` would drop below a booked party).
> - **Request flow (§6.6).** The key lock from §5 wraps the whole flow, and there are no `reserve`, `complete` or `release` calls. History records `before` and `after` snapshots, not `previous` and `current`.
> - **Database locks (later change).** The JVM locks described in this section, including the `CabinLockRegistry` and retry loop in the first bullet, were replaced when the API moved to PostgreSQL. Each write is now one transaction that takes PostgreSQL row locks (`SELECT … FOR UPDATE`): the booking's row first, then cabin rows in ascending id order, so there is no recheck-retry. The exclusion constraint suggested in §6.7 was added as a backstop. The single-JVM limitation of §6.7 no longer applies.
>
> See [The final API, as built](#the-final-api-as-built), IMPLEMENTATION_DECISIONS decisions 4–6 and the `service/BookingLocks` row in HANDOVER.

### 6.1 The race to prevent

Phase 0 `R1`: overlap checking is a read ("which bookings does this cabin have?") followed by a write ("save the new one"). If two requests for overlapping dates on the same cabin run at once, both can read "no conflict" before either writes, and both succeed. `ConcurrentHashMap` makes each `get`/`put` atomic but **not the pair**.

### 6.2 What must be atomic

For a given cabin, this sequence must run without interleaving:

> **re-check cabin exists → read active bookings of the cabin → overlap check (and capacity) → price → save booking → append history event**

That is the body of `BookingService.create`, `BookingService.update` and `BookingService.cancel` (the current `delete`). For `update` it also includes re-reading the booking itself. History is appended inside the same section so the history order always matches the order of writes.

### 6.3 Options considered

| Option | Verdict |
| --- | --- |
| `synchronized` on the service methods (one global lock) | Correct and simplest, but serialises bookings for **all** cabins. Requirement "different cabins proceed in parallel" is not met. Kept as the fallback if the per-cabin design is judged too complex. |
| **Per-cabin `ReentrantLock`** | **Chosen.** Same-cabin requests serialise; different cabins run in parallel. |
| `ConcurrentHashMap.compute()` on a per-cabin booking list | Atomic per key, but the docs require the remapping function to be short and not touch other map entries; moving a booking between cabins touches two keys, which `compute` cannot do atomically. |
| Optimistic versioning (compare-and-swap, retry) | More code (version fields, retry loops) for no benefit at this contention level. |

`ReentrantLock` over `synchronized(object)`: explicit `lock()/unlock()` makes the two-lock ordering in §6.5 easy to read, and it does not pin carrier threads if virtual threads are enabled later on Java 21.

### 6.4 `CabinLocks` component (superseded; see the note at the top of §6)

A small concrete `@Component` (no interface), used by `BookingService` and `CabinService`:

```java
// sketch only, not implemented
private final ConcurrentHashMap<Long, ReentrantLock> locks = new ConcurrentHashMap<>();

<T> T withLocks(Collection<Long> cabinIds, Supplier<T> action) {
    List<Long> ordered = cabinIds.stream().distinct().sorted().toList();   // fixed global order
    List<ReentrantLock> held = new ArrayList<>();
    try {
        for (Long id : ordered) {
            ReentrantLock lock = locks.computeIfAbsent(id, k -> new ReentrantLock());
            lock.lock();
            held.add(lock);
        }
        return action.get();
    } finally {
        for (int i = held.size() - 1; i >= 0; i--) held.get(i).unlock();   // always released
    }
}
```

- **Release is guaranteed** by `finally`, including when the action throws `ConflictException`, `NotFoundException` or anything unexpected. Only locks actually acquired are released.
- **No unbounded growth:** the service confirms the cabin exists *before* asking for its lock, so a flood of requests for `cabinId=99999` cannot create lock objects. One lock per real cabin is kept for the life of the application. That is a handful of objects and avoids the subtle bugs of removing locks while another thread may be about to use them.
- Separate class because it owns its own concurrency concern and is used by two services. It is unit-testable in isolation.

### 6.5 Scenarios

| Scenario | Locks taken | Effect |
| --- | --- | --- |
| Concurrent creates, **same cabin** | `{cabin}` | Serialised. The second sees the first's booking and gets `409` if dates overlap; succeeds if they don't (e.g. adjacent). |
| Concurrent creates, **different cabins** | `{cabinA}` / `{cabinB}` | Fully parallel. |
| **Update, same cabin** | `{cabin}` | Re-read booking inside the lock, check overlap excluding itself, save. |
| **Update moving cabin A → B** | `{A, B}` in ascending id order | Both cabins are frozen: nobody can book B's new dates meanwhile, and A's slot is freed atomically with B's being taken. |
| **Cancel** | `{booking's cabin}` | Prevents the Phase 0 "PUT resurrects a deleted booking" race: cancel and update of the same booking serialise; whichever runs second re-reads and sees the other's result (`404` after cancel). |
| **Cabin delete** (⚑ Q-5) | `{cabin}` | Check "no active bookings" and delete atomically, so a booking cannot be created for a cabin that is being deleted. |
| Cabin update (rate change) | none | A create reads the rate once under its own lock. A concurrent rate change lands either before (new rate) or after (old rate, which the booking then keeps, §8). Both outcomes are valid. |

**Deadlock avoidance:** the only time two locks are held is an update that moves cabins, and locks are always acquired in **ascending cabin id**. Two threads can never each hold one lock while waiting for the other's in reverse order, so no cycle can form. Idempotency (§5) uses no locks, and no code path takes a cabin lock while holding anything else.

**Update moving cabins — stale read.** The booking's *current* cabin must be known to choose the locks, but it is read before the locks are held, and another update could move the booking in between. Procedure:

1. Read booking `B` (unlocked) → current cabin `A`; requested cabin `N`.
2. Lock `{A, N}` in order.
3. Re-read `B` inside the locks. If it no longer exists → `404`. If its cabin is no longer `A` → release and go back to step 1 (bounded to a few attempts; in practice once).
4. Validate, check overlap in `N` excluding `B`, save, append history.

### 6.6 Request flow (create with key)

```mermaid
sequenceDiagram
    autonumber
    participant C as Client
    participant BC as BookingController
    participant BS as BookingService
    participant IR as IdempotencyRegistry
    participant L as CabinLocks
    participant BR as BookingRepository
    participant H as BookingHistoryRepository

    C->>BC: POST /api/bookings<br/>Idempotency-Key: k
    BC->>BC: @Valid BookingRequest (400 on failure)
    BC->>BS: create(request, k)
    BS->>IR: reserve(k, request)  [putIfAbsent, lock-free]
    alt key already COMPLETED, same request
        IR-->>BC: stored response → 201 + Idempotent-Replayed: true
    else key IN_PROGRESS or different request
        IR-->>BC: ConflictException → 409
    end
    BS->>BS: cabin exists? (404)  checkOut > checkIn? (400)
    BS->>L: withLocks({cabinId})
    activate L
    L->>BR: findByCabinId(cabinId)
    BS->>BS: overlap? → 409   capacity? → 400
    BS->>BS: totalPrice = price(cabin, dates)
    BS->>BR: save(booking)
    BS->>H: append(CREATED, previous=null, current=booking)
    deactivate L
    BS->>IR: complete(k, response)   (on failure: release(k))
    BS-->>BC: response
    BC-->>C: 201 Created + Location
```

### 6.7 Limitations of single-JVM locking

- Locks exist only inside one JVM. With two instances, both could pass the overlap check for the same dates. (Each instance also has its own in-memory data, so a multi-instance deployment is not meaningful with this storage anyway.)
- The production replacement is to enforce it in the database: an exclusion constraint (PostgreSQL `EXCLUDE USING gist (cabin_id WITH =, daterange(check_in, check_out) WITH &&)`), or `SELECT … FOR UPDATE` on the cabin row inside a transaction. The service structure designed here (one atomic section per cabin) maps directly onto a transaction.

---

## 7. Booking History Design

> **Superseded in part.** This section is the Phase 1 plan. The design (a separate append-only store, immutable before/after snapshots, events written inside the cabin lock, a read-only history endpoint) is what was built, but these details changed:
> - **Event fields (§7.2).** The fields are `eventId`, `before` and `after`, not `sequence`, `previous` and `current`.
> - **Phone numbers (§7.2 example).** History responses mask the phone to its last 4 characters (`******4567`); the booking endpoint still shows it in full.
> - **Storage (§7.3).** Each booking's events are an immutable list replaced as a whole, and every append takes one lock, so ids follow the order events were recorded across all bookings. There is no `CopyOnWriteArrayList` and no `AtomicLong`.
> - **Booking ids (§7.4).** The repositories assign ids inside a `synchronized` save, not from an `AtomicLong`. Ids are still never reused.
> - **PostgreSQL (later change).** The storage and id details above were replaced when the API moved to PostgreSQL. History is the `booking_event` table, with snapshots stored as JSONB and no foreign key to `booking`; booking and event ids come from identity columns. An event is written in the same transaction as its change, so a failed history write rolls the change back (the earlier best-effort undo is gone). Event ids follow each booking's order of changes, with no global order across bookings.
>
> See [The final API, as built](#the-final-api-as-built), IMPLEMENTATION_DECISIONS decisions 8 and 9 and the `repository` rows in HANDOVER.

### 7.1 Options considered

| Option | Verdict |
| --- | --- |
| **A. Soft delete:** add `status` to `Booking`, keep cancelled rows in the main store | Keeps the cancelled booking but **not previous values** of updates. Every query (list, list by cabin, get by id, overlap check, cabin delete) must remember to filter out `CANCELLED`, and forgetting one breaks `deletesABooking`/`listsBookings` or blocks dates with a cancelled stay. |
| **B. Append-only event log alongside the existing store** | **Chosen.** The main store keeps holding only active bookings, so every existing read behaves exactly as today with no filtering. The log holds every change with before/after values and timestamps. |
| C. Event sourcing (rebuild bookings from events) | Over-engineered for this lab. |

### 7.2 Model

```java
// new, in model/
public enum BookingEventType { CREATED, UPDATED, CANCELLED }

public record BookingEvent(
        long sequence,          // global, increasing: total order of events
        Long bookingId,
        BookingEventType type,
        Instant occurredAt,     // from injected Clock
        Booking previous,       // null for CREATED
        Booking current) { }    // null for CANCELLED
```

`Booking` is already immutable, so storing the instances themselves is a safe snapshot; no copying needed.

| Event | `previous` | `current` |
| --- | --- | --- |
| CREATED | `null` | booking as created (incl. `totalPrice`) |
| UPDATED | booking before the change | booking after |
| CANCELLED | booking at the moment of cancellation | `null` |

Storing both sides on every event means "what changed" is visible without diffing neighbouring events, and the **previous values of seeded bookings are preserved even though they have no CREATED event** (see 7.5).

### 7.3 Storage (superseded; see the note at the top of §7)

`BookingHistoryRepository` (concrete `@Repository`): `ConcurrentHashMap<Long, List<BookingEvent>>` keyed by booking id, values `CopyOnWriteArrayList` (rare writes, safe iteration while reading), plus an `AtomicLong` for `sequence`. Methods: `append(event)`, `findByBookingId(id)` → unmodifiable list in sequence order. Append-only: there is no update or delete method.

Events are appended **inside the cabin lock** of the operation that caused them (§6.2), so for one booking the event order matches the write order. A failed operation (`400`/`404`/`409`) appends nothing. An idempotent replay appends nothing.

### 7.4 Coexistence with the existing API (id assignment superseded; see the note at the top of §7)

| Existing behaviour (tested) | Under this design |
| --- | --- |
| `DELETE /api/bookings/{id}` → 204 | Unchanged. Internally: append `CANCELLED`, then remove from the active store. |
| `GET /api/bookings/{id}` after delete → 404 | Unchanged: the active store no longer has it. |
| `GET /api/bookings` lists only active bookings (2 seeded) | Unchanged: the active store holds only active bookings. |
| Second `DELETE` → 404 | Unchanged. |
| Cancelled booking frees its dates | Yes: overlap checks read the active store only. |
| Ids never reused | Unchanged (`AtomicLong`). A cancelled id stays unique in history. |

### 7.5 Exposing history (⚑ Decision Q-1)

**Recommendation: add a read-only endpoint `GET /api/bookings/{id}/history`.**

Justification: the requirement is that *disputed stays can be reconstructed*. Data that can only be read with a debugger does not meet that, and cannot be shown in a test or a live review. The endpoint is additive (new path, existing clients unaffected) and read-only, so it carries little risk.

- `200` with the events in order, for **active and cancelled** bookings alike. (`GET /{id}` returns 404 for a cancelled booking while `GET /{id}/history` returns 200. This is consistent: the booking resource is gone, but its history is a different resource.)
- `404` (ApiError) if the id was never seen: not in the active store and no events.
- A seeded booking that has not been changed returns `200 []` (it predates the log). See Q-6 for the alternative.

Response (new DTO `BookingEventResponse`, nested `BookingResponse` for snapshots):

```json
[
  { "sequence": 1, "type": "UPDATED", "occurredAt": "2026-12-20T09:00:00Z",
    "previous": { "id": 2, "cabinId": 1, "checkIn": "2026-12-27", "checkOut": "2026-12-29", "guests": 2,
                  "guestName": "Kwame Owusu", "phone": "0201234567", "totalPrice": 1300.00 },
    "current":  { "id": 2, "cabinId": 3, "checkIn": "2027-01-08", "checkOut": "2027-01-11", "guests": 5,
                  "guestName": "Nana Asante", "phone": "0277001122", "totalPrice": 3600.00 } },
  { "sequence": 2, "type": "CANCELLED", "occurredAt": "2026-12-20T09:05:00Z",
    "previous": { "...": "..." }, "current": null }
]
```

Alternative: keep history internal for now and expose it later. Simpler by one controller method and one DTO, but unverifiable from outside. Not recommended.

What history does **not** record (limitation): *who* made the change. There is no authentication, so there is no actor to record.

---

## 8. Pricing Design

> **Superseded in part.** This section is the Phase 1 plan. §8.2 below proposed a private `nightlyRateFor` method and argued against an interface. The final code asks an injected `NightlyRatePolicy` (today `FlatNightlyRate`) for each night, so seasonal pricing is a new class with no change to the calculator; see [The final API, as built](#the-final-api-as-built) and IMPLEMENTATION_DECISIONS decisions 10 and 15. The rest of §8 (per-night totals, stored prices, `BigDecimal` scale 2) is unchanged.

### 8.1 Decisions

- At creation, compute and store the **agreed total** on the booking: `totalPrice = Σ rate(cabin, night)` over every night in `[checkIn, checkOut)`. Today `rate(cabin, night) = cabin.nightlyRate` for every night, so this equals `nightlyRate × nights`.
- The stored `totalPrice` is **never recomputed from the cabin later**. A cabin rate change (`PUT /api/cabins/{id}`) affects only bookings made afterwards. This is what preserves the agreed price.
- Money stays `BigDecimal`, scale 2, `RoundingMode.HALF_UP`. Currency is not modelled (GHS implied), as today.

### 8.2 Where the calculation lives

A small concrete `@Component`, `BookingPriceCalculator`:

```java
// sketch only
BigDecimal totalFor(Cabin cabin, LocalDate checkIn, LocalDate checkOut) {
    return checkIn.datesUntil(checkOut)                     // each night
            .map(night -> nightlyRateFor(cabin, night))
            .reduce(BigDecimal.ZERO, BigDecimal::add)
            .setScale(2, RoundingMode.HALF_UP);
}

private BigDecimal nightlyRateFor(Cabin cabin, LocalDate night) {
    return cabin.getNightlyRate();          // the single place seasonal pricing will change
}
```

Why this shape, and why no more:

- **Per-night summation** is the one structural decision that makes seasonal pricing a local change. A stay spanning a season boundary (e.g. 30 Nov → 3 Dec) simply prices each night at its own rate. `rate × nights` would have to be redesigned for that.
- **Separate class, not an interface/strategy:** there is one pricing rule today. A class gives a single place to change and a plain unit test. When seasons arrive, `nightlyRateFor` looks up a season table. If several *interchangeable* policies are ever needed, an interface can be extracted then, with no change to callers.
- **Not stored per night:** only the total is stored. A per-night breakdown is not needed for any current requirement (**⚑ Q-7** if it is wanted for disputes).

### 8.3 Model and DTO changes

| Type | Change | Compatible? |
| --- | --- | --- |
| `Booking` | add `final BigDecimal totalPrice` (constructor + getter) | Internal. All constructor call sites (service, repository seeding) are updated in Phase 2. |
| `BookingResponse` | add `BigDecimal totalPrice` as the **last** component | **Yes.** JSON gains a field; no field renamed or removed. Existing tests use `jsonPath` on named fields and are unaffected. Clients that ignore unknown fields (the default for Jackson, and for JS consumers) are unaffected. |
| `BookingRequest` | **no change** | Clients cannot set or override the price. |
| `Cabin` / `CabinRequest` / `CabinResponse` | no change | — |
| Seeded bookings | given their computed totals at seed time: booking 1, cabin 2, 3 nights × 900.00 = `2700.00`; booking 2, cabin 1, 2 nights × 650.00 = `1300.00` | Tests don't assert price. |

### 8.4 Price on update (⚑ Decision Q-8)

**Recommendation:** re-price only if `cabinId`, `checkIn` or `checkOut` changes (at the cabin's *current* rate). If only `guests`, `guestName` or `phone` change, keep the agreed `totalPrice`. The old price stays visible in the `UPDATED` event's `previous` snapshot. Rationale: changing the stay is a new agreement; correcting a phone number is not.

---

## 9. HTTP Status and Error Contract

> **Superseded in part.** The §9.1 table is the Phase 1 plan. The final status contract differs in these rows:
> - **No "Idempotency key still in progress → `409`".** Concurrent same-key requests wait and replay `201` (see the note at the top of §5).
> - **`checkOut` not after `checkIn`** returns `400` with `fields.checkOut`, like every other input error.
> - **Added:** `406` for an `Accept` header the API cannot produce (for example `application/yaml`); `409` when a cabin update would cut `sleeps` below a booked party; `409` when a booking keeps moving during an update (after 10 attempts); `400` naming `fields.checkOut` for a stay over 365 nights.
> - **`415`** is also returned for any body that is not `application/json`, including YAML.
>
> The complete, current table is in [The final API, as built](#the-final-api-as-built), and `docs/openapi.json` lists every status per operation.

### 9.1 Status contract

| Situation | Status | Body | New? |
| --- | --- | --- | --- |
| Booking created | `201 Created` + `Location` | `BookingResponse` | existing |
| Idempotent replay | `201 Created` + same `Location` + `Idempotent-Replayed: true` | stored `BookingResponse` | new |
| Booking updated | `200 OK` | `BookingResponse` | existing |
| Booking cancelled | `204 No Content` | — | existing |
| Booking history | `200 OK` | `BookingEventResponse[]` | new (Q-1) |
| Cabin create / update / delete | `201` / `200` / `204` | as today | existing |
| Bean Validation failure | `400` | ApiError with `fields` | existing |
| `checkOut` not after `checkIn` | `400` | ApiError | existing |
| Guests exceed cabin capacity | `400` | ApiError, `fields.guests` | new (Q-4) |
| Malformed JSON / unreadable body | `400` | ApiError | **body shape changed** (was default) |
| Path/query type mismatch (`/api/bookings/abc`) | `400` | ApiError, `fields.{param}` | **body shape changed** |
| Invalid `Idempotency-Key` | `400` | ApiError, `fields.Idempotency-Key` | new |
| Unknown booking or cabin | `404` | ApiError | existing |
| Unknown path | `404` | ApiError | **body shape changed** |
| Method not allowed | `405` | ApiError (+ `Allow` header) | **body shape changed** |
| Overlapping booking (create or update) | `409` | ApiError | new |
| Idempotency key reused with a different payload | `409` | ApiError | new |
| Idempotency key still in progress | `409` | ApiError | new (Q-2) |
| Cabin has active bookings on delete | `409` | ApiError | new (Q-5) |
| Unsupported media type | `415` | ApiError | **body shape changed** |
| Unexpected server error | `500` | ApiError, generic message, no stack trace; full exception logged | **body shape changed** |

**Why `409` and not `422` for overlap:** the request is well-formed and valid on its own. It fails because of the *current state* of the resource (the cabin's calendar), which is exactly what `409 Conflict` means (RFC 9110 §15.5.10). `422` would suggest the content itself is wrong. Capacity (Q-4) is `400` because it is a property of the request against static cabin data, consistent with the existing `checkOut`-not-after-`checkIn` `400`.

### 9.2 Preserving `ApiError`

The record keeps its exact shape: `{timestamp, status, error, message, fields}`. No field is added, renamed or removed, so the existing `jsonPath("$.fields.checkIn")`-style assertions keep passing. `fields` is always present (`{}` when empty), as today.

`GlobalExceptionHandler` additions (Phase 2):

| Exception | Status | `message` | `fields` |
| --- | --- | --- | --- |
| `ConflictException` (new, in `exception/`) | 409 | from exception | `{}` |
| `HttpMessageNotReadableException` | 400 | `"Malformed request body"` | If the cause identifies a field (e.g. an unparseable date or `null` for `guests`), `{field: "invalid value"}`; otherwise `{}` |
| `MethodArgumentTypeMismatchException` | 400 | `"Invalid request"` | `{paramName: "must be a valid <type>"}` |
| `HttpRequestMethodNotSupportedException` | 405 | exception message | `{}` |
| `HttpMediaTypeNotSupportedException` | 415 | exception message | `{}` |
| `NoResourceFoundException` | 404 | `"Resource not found"` | `{}` |
| `Exception` (catch-all) | 500 | `"Unexpected error"` | `{}`; exception logged at ERROR |

Field-level validation: unchanged `MethodArgumentNotValidException` handling. When several constraints fail on one field, the current `LinkedHashMap.put` keeps the last; this is preserved (no behaviour change).

Malformed JSON example (after Phase 2):

```json
{ "timestamp": "2026-12-20T09:20:00Z", "status": 400, "error": "Bad Request",
  "message": "Malformed request body", "fields": { "checkIn": "invalid value" } }
```

Design choice: keep the custom `ApiError` rather than switching to RFC 9457 `ProblemDetail`. Switching would change the body shape the front desk and the tests already rely on.

---

## 10. Backward Compatibility

### 10.1 Must not change

| Area | Commitment |
| --- | --- |
| URIs and methods | All 10 endpoints in §2 keep their path and method. |
| Success statuses | `200` GET/PUT, `201` POST, `204` DELETE, for both resources. |
| `Location` header | `POST` still returns `.../api/{resource}/{id}`. Replays return the same `Location`. |
| Response field names and types | `CabinResponse` untouched. `BookingResponse` keeps all 7 fields with the same names and types; only `totalPrice` is appended. |
| Request bodies | `BookingRequest` and `CabinRequest` unchanged. No new required fields. The idempotency header is optional. |
| Booking list | `GET /api/bookings` returns active bookings sorted by id; `?cabinId=` filters; unknown `cabinId` → `200 []`. |
| Booking get / delete | Cancelled booking → `404` on `GET /{id}` and on a second `DELETE`. |
| Existing error statuses | `404` unknown cabin/booking, `400` validation and date order, keeping today's precedence (§4.8). |
| Cabin CRUD | Unchanged, **except** Q-5 (delete with active bookings). |
| Seed data and ids | 3 cabins (ids 1–3) and 2 bookings (ids 1–2) with the same values; next ids still `4` (cabin) and `3` (booking). Only `totalPrice` is added to seeded bookings. |
| Existing tests | `BookingApiTest` and `CabinApiTest` are **not modified** and must pass unchanged. |

### 10.2 Existing tests checked against the new rules

| Test | Interaction with new rules | Passes? |
| --- | --- | --- |
| `createsABooking` (cabin 3, 2027-01-08→11, 5 guests) | Cabin 3 has no seeded bookings; sleeps 6 ≥ 5; next id 3 | Yes |
| `updatesABooking` (booking 2 → cabin 3, same dates, 5 guests) | Moves cabin 1 → 3 (two locks); no overlap in cabin 3; capacity OK | Yes |
| `deletesABooking` | Cancel → removed from active store → 404 | Yes |
| `refusesABookingForAnUnknownCabin` | 404 precedes capacity/overlap | Yes |
| `refusesACheckOutThatIsNotAfterCheckIn` | 400 precedes capacity/overlap | Yes |
| `rejectsAnInvalidBooking` | Bean Validation unchanged | Yes |
| `listsBookings`, `listsBookingsForACabin`, `getsABooking` | Read paths unchanged | Yes |
| `deletesACabin` (cabin 3) | Cabin 3 has no seeded bookings, so Q-5 does not trigger | Yes |
| Other cabin tests | Unchanged code paths | Yes |

### 10.3 Intentional, visible changes (to be called out in the README)

1. Error bodies for malformed JSON, type mismatch, 404-unknown-path, 405, 415 and 500 switch from Spring's default shape to `ApiError`. **Statuses do not change.** No existing test asserts the old shape. This is requirement 6.
2. Requests that today wrongly succeed now fail: overlapping bookings (`409`), over-capacity (`400`, Q-4), deleting a cabin with active bookings (`409`, Q-5). These are the bugs the lab asks to fix.
3. `totalPrice` appears in booking responses.

---

## 11. Testing Strategy

> **Superseded in part.** This is the Phase 1 test plan. The test class names below are proposals; the current suite (184 tests, running against a PostgreSQL test database, including the original tests with their URLs moved to `/api/v1`) is listed in TESTING_GUIDE §4. The planned `CabinLocks` tests became `BookingLocksTest`, which now checks database row locks, and the planned "in-progress → conflict" idempotency case became a test that concurrent same-key requests create one booking and replay it. Test isolation (§11.4) now comes from wiping and re-seeding the test database before every test method.

Existing test classes stay untouched and serve as the regression suite. New tests go in new classes.

### 11.1 Unit tests (plain JUnit 5 + AssertJ, no Spring context, fast)

| Class under test | Cases |
| --- | --- |
| `Booking.overlaps` | Parameterised table from §4.3: before-adjacent, after-adjacent, overlap start, overlap end, inside, contains, identical, one-night stays touching. |
| `BookingPriceCalculator` | 1 night; 3 nights; scale 2 and rounding; rate with pence (e.g. 650.50 × 3); result independent of later cabin changes (it takes the `Cabin` it is given). |
| `IdempotencyRegistry` (with a fixed/mutable `Clock`) | New key reserves; completed + same request → replay; different request → conflict; in-progress → conflict; release on failure frees the key; expiry after 24 h makes the key new; eviction removes expired entries; blank/oversized key rejected. |
| `CabinLocks` | Locks released after normal return and after an exception; lock ordering (requesting `{5, 2}` acquires 2 then 5); two threads, same cabin, run mutually exclusively; different cabins run concurrently (latch-based). |
| `BookingService` with real repositories, calculator, locks and a fixed `Clock` (constructed by hand) | Overlap → `ConflictException`; adjacent allowed; update excluding itself; update into another booking → conflict and booking unchanged; history events (type, previous, current, timestamp) for create/update/cancel; no event on failure; re-price rules (Q-8); capacity (Q-4). |

### 11.2 Integration tests (`@SpringBootTest` + MockMvc, same style as existing tests)

| Test class (proposed) | Cases |
| --- | --- |
| `BookingOverlapApiTest` | POST overlapping seeded booking 1 → `409` with ApiError shape; POST adjacent before/after → `201`; POST same dates other cabin → `201`; PUT booking 2 onto booking 1's cabin/dates → `409` and `GET /2` unchanged; PUT booking 1 to the same dates (self) → `200`; PUT shifting booking within its own range → `200`; cancel then re-book same dates → `201`. |
| `BookingIdempotencyApiTest` | POST with key → `201`; same key + same body → `201`, same id, same `Location`, `Idempotent-Replayed: true`, booking count unchanged; same key + different body → `409`; no header → two POSTs create two bookings (no overlap, different dates); key on a failing request (`404` cabin) then same key with a fixed body → `201`; blank key → `400`. |
| `BookingHistoryApiTest` | Create → history `[CREATED]`; update → `[CREATED, UPDATED]` with `previous` = old values; cancel → `GET /{id}` `404` but history `200` ending `CANCELLED`; unknown id → `404`; seeded booking untouched → `[]` (or per Q-6); rejected update adds no event. |
| `BookingPricingApiTest` | Created booking has `totalPrice = rate × nights`; `PUT /api/cabins/{id}` changes rate → existing booking's `totalPrice` unchanged, new booking uses new rate; update changing dates re-prices; update changing only phone keeps price (Q-8). |
| `ErrorContractApiTest` | Malformed JSON, bad date, `guests: null`, `/api/bookings/abc`, PATCH (405), `text/plain` (415): each returns the ApiError shape with `timestamp`, `status`, `error`, `message`, `fields`. |
| `CabinDeletionApiTest` (Q-5) | Delete cabin with active booking → `409`; after cancelling its bookings → `204`. |

### 11.3 Concurrency tests

| Test | Level | Method |
| --- | --- | --- |
| N threads (e.g. 20) create **overlapping** bookings for one cabin simultaneously | Service (`@SpringBootTest`, autowired `BookingService`) | `ExecutorService` + `CountDownLatch` start gate; assert exactly **1** success and N−1 `ConflictException`; active bookings for the cabin = 1. Repeat in a loop (e.g. 50 iterations) to make a missed race likely to show. |
| N threads create **non-overlapping** bookings on different cabins | Service | All succeed (locks don't wrongly serialise or fail). |
| N threads POST the **same Idempotency-Key and body** | HTTP, real server: `@SpringBootTest(webEnvironment = RANDOM_PORT)` + REST Assured (already a declared dependency, currently unused) | Exactly 1 booking created; every response is `201` replay or `409 in progress`; no `5xx`. |
| Concurrent update-to-cabin-B and create-in-cabin-B for the same dates | Service | Exactly one wins. |
| Concurrent cancel and update of the same booking | Service | No resurrection: final state is either cancelled (and update got `404`) or updated then cancelled. |
| Opposite-direction cabin moves (A→B and B→A at once) | Service | Completes within a timeout (`assertTimeoutPreemptively`): proves no deadlock. |

Concurrency tests assert **invariants** (count of successes, final store contents), never timing, so they are deterministic in outcome even though scheduling varies.

### 11.4 Isolation

New Spring tests follow the existing `@DirtiesContext(AFTER_EACH_TEST_METHOD)` pattern so seed data is fresh, or use dates far from the seeds and assert on returned ids rather than fixed ids. The `Clock` bean is overridden in tests that check timestamps or expiry.

### 11.5 Regression

`mvn test` must report all 14 existing tests passing, unmodified, alongside the new ones at the end of every Phase 2 step.

---

## 12. Trade-offs and Limitations

| Decision | Benefit | Cost / limitation |
| --- | --- | --- |
| Half-open intervals | Same-day turnover; simple two-comparison rule | Requires `checkOut > checkIn` to be enforced first (it already is) |
| Optional idempotency header | Zero impact on existing clients | Clients that don't send it get no replay, only overlap protection (`409` on retry) |
| `409` for concurrent same-key requests | No blocking or futures; no duplicates | Client sees a transient `409` and must retry |
| Replay returns the original snapshot | Faithful to "what happened to this request" | May differ from the booking's current state |
| In-memory key store, 24 h TTL | Simple, bounded memory | Lost on restart; per-instance only |
| Per-cabin `ReentrantLock` | Parallel across cabins; deadlock-free by ordering | Single JVM only; one lock object per cabin kept forever (bounded by cabin count) |
| Event log beside active store | Existing reads unchanged; full before/after values | Two stores to keep in step (both written inside the same lock) |
| History endpoint | Disputes are reconstructable and testable | One more endpoint to document and maintain |
| Stored `totalPrice`, per-night calculation | Price fixed at agreement; seasons become a local change | No per-night breakdown stored (Q-7) |
| `ApiError` kept over `ProblemDetail` | Existing clients/tests unaffected | Not the RFC 9457 standard |
| No interfaces | Less code, nothing speculative | Mocking uses real collaborators or class mocks; an interface can be extracted when a second implementation exists |

General limitation: everything is in memory. Restarting the application loses bookings, history and idempotency keys. None of the guarantees above extend across restarts or across instances.

> **Superseded in part.** This table is the Phase 1 view. The rows on the in-memory key store, the per-cabin `ReentrantLock` and keeping two stores in step, and the general limitation above, no longer apply: data, history and keys are stored in PostgreSQL, writes are coordinated by database row locks, and a change and its history event are committed in one transaction. See IMPLEMENTATION_DECISIONS decisions 4–9 and 21.

---

## 13. Decisions Requiring User Approval

| ID | Decision | Recommendation | Alternative |
| --- | --- | --- | --- |
| **Q-1** | Expose history? | `GET /api/bookings/{id}/history`, read-only | Keep internal for now |
| **Q-2** | Concurrent request with an in-progress key | Immediate `409` "still being processed" | Second request waits (bounded) for the first and returns its result |
| **Q-3** | Key retention | 24 hours | Shorter (e.g. 1 h) or configurable property |
| **Q-4** | Enforce guests ≤ cabin `sleeps` (`D6`) | Yes, `400` with `fields.guests` | Leave as is (not one of the six requirements) |
| **Q-5** | Deleting a cabin with active bookings (`D8`) | `409 Conflict` | Leave as is (orphans), or cascade-cancel its bookings |
| **Q-6** | Seeded bookings in history | No synthetic events; history `[]` until first change (previous values still captured on change) | Record a `CREATED` event for each seed at startup |
| **Q-7** | Store per-night price breakdown | No, total only | Store a list of `{night, rate}` on the booking |
| **Q-8** | Price on update | Re-price only when cabin or dates change | Always re-price, or never re-price |
| **Q-9** | Reject past check-in dates (`D7`) | **Not now.** The existing tests use fixed 2027-01 dates; a "no past dates" rule would make `createsABooking` start failing after 2027-01-08 unless that test were changed, which is not allowed. Revisit with an injected `Clock` and test-controlled dates. | Enforce now with `@FutureOrPresent` |
| **Q-10** | Global lock instead of per-cabin locks | Per-cabin (meets "different cabins in parallel") | One service-wide lock: simpler, serialises everything |
| **Q-11** | OpenAPI accuracy (`D9`) | In Phase 2, add an `OpenAPI` info bean and `@ApiResponse` annotations for real statuses (201/204/400/404/409), the `ApiError` schema and the `Idempotency-Key` header | Leave auto-generated |
| **Q-12** | Housekeeping | `git init` with a local baseline commit (no push, no tool attribution); optionally add the Maven wrapper | Neither |

Once these are agreed, Phase 2 can implement in this order: error contract → overlap + locking → history → pricing → idempotency → OpenAPI/README, running the full suite after each step.

---

## Appendix — Phase 2 implementation notes

Phase 2 followed the Phase 2 brief where it refined this design:

| Topic | This design (Phase 1) | As implemented |
| --- | --- | --- |
| Concurrent request with the same `Idempotency-Key` | Immediate `409` "still being processed" (Q-2) | Requests with the same key are serialised by a per-key (striped) lock; later ones wait, then replay. Failures store nothing. |
| Key whitespace | Trimmed | Not trimmed; blank or >255 characters is `400` |
| Error handlers | Also 405, 415, unknown path and catch-all 500 in `ApiError` shape | Only `ConflictException`, `HttpMessageNotReadableException` and `MethodArgumentTypeMismatchException` added; 405/415 keep Spring's default |
| Lock class name | `CabinLocks` | `CabinLockRegistry` (package `concurrency`) |
| History event fields | `sequence`, `previous`, `current` | `eventId`, `before`, `after` |
| Response fields | `totalPrice` | `nights` and `totalPrice` |
| Cabin rate update | No lock | Takes the cabin lock, like booking writes |
| History append failure | Not specified | The write is reverted and the error propagates (best-effort compensation, not a transaction) |

The striped key lock, `CabinLockRegistry` and the best-effort compensation in this table were later replaced by PostgreSQL; see the last rows of the next appendix.

## Appendix — Later changes (Phase 3, Phase 4, reviews, improvement)

| Topic | This design (Phase 1) | As implemented | Source |
| --- | --- | --- | --- |
| Maximum stay | Not specified | At most 365 nights; longer → `400`, `fields.checkOut`, checked before any lock | Phase 3 review |
| Idempotency TTL | 24 h, configurable | Non-positive `lodge.idempotency.ttl` fails at startup | Phase 3 review |
| OpenAPI statuses | Listed per endpoint | Every 400/409 the code can return is annotated | Phase 3 review |
| Maven wrapper (Q-12) | Optional | Added (`mvnw`, `mvnw.cmd`) | Phase 4 |
| Cabin capacity reduction | Not specified | `PUT /api/cabins/{id}` returns `409` if `sleeps` would drop below the guests of an existing booking | Final acceptance audit (AUD-1) |
| Framework error bodies | `ApiError` for 405, 415, unknown path, 500 | Implemented as designed (Phase 2 had deferred it): 405 keeps `Allow`, 415 keeps `Accept`, 500 is generic and logged | Marking review |
| Input limits | Not in scope | `guestName` and cabin `name` ≤ 100 characters, `phone` ≤ 30, `nightlyRate` at most 2 decimals; violations are `400` with the field named | Marking review |
| Media types | Not specified | Endpoints declare `application/json` for requests and responses; YAML (available through springdoc's dependency) is refused with 415/406; errors are always JSON | Final review |
| Idempotency-key scope | Not specified | Documented as global, not per client; clients use a fresh UUID per booking attempt | Final review |
| Lock orchestration | `CabinLocks` component (§6.4) | Cabin locking in `concurrency/CabinLockRegistry`; which locks a booking write needs, and the recheck-retry loop, in `service/BookingLocks` (later replaced by database row locks; see "Concurrency control" below) | Final review |
| Phone and rate rules | Length only; rate ≥ 0 | `phone` may hold only digits, spaces and `+ ( ) - . /`; `nightlyRate` must be greater than 0 | Code review |
| History privacy | Full snapshots | History responses mask the phone to its last 4 characters; the booking endpoint still shows it in full | Code review |
| Seed data | In repository constructors | `src/main/resources/seed-data.json`, loaded at start-up by `config/SeedData`, seed prices from the calculator | Code review |
| Money format and missing fields | Not specified | `nightlyRate` stored and returned with 2 decimals; `guests` and `sleeps` are boxed so `{}` reports every missing field, not only the first number | Final marking |
| Pricing seam | private `nightlyRateFor` (§8.2), then `protected` | `NightlyRatePolicy` interface with `FlatNightlyRate`; seasonal pricing is a new policy class | SOLID review |
| Published spec | Runtime only | Committed `docs/openapi.json`, kept in sync by `OpenApiSnapshotTest` | SOLID review |
| Availability search | Not in scope | New `GET /api/cabins/available?checkIn=&checkOut=&guests=` (now `/api/v1/cabins/available`): free cabins with a price quote; missing query parameters return `ApiError` | Improvement beyond the brief |
| Storage | In memory (`ConcurrentHashMap`s) | PostgreSQL through Spring JDBC `JdbcClient`; schema by Flyway (`V1__create_schema.sql`); data, history and keys survive restarts | Persistence change |
| Concurrency control | Per-cabin JVM locks (§6) | One transaction per write with PostgreSQL row locks: booking row first, then cabin rows in ascending id order; no retry loop; exclusion constraint `booking_no_overlap` as a backstop; a database deadlock or lock failure is `409` | Persistence change |
| History write failure | Best-effort undo (Phase 2 appendix) | Written in the same transaction as the change; a failure rolls both back | Persistence change |
| Idempotency store | In memory with striped locks (§5) | `idempotency_key` table, written with the booking; same-key requests serialised by a transaction-scoped advisory lock; works across restarts and instances | Persistence change |
| Seed data loading | Every start | `lodge.seed.mode`: `if-empty` (default), `reset` (tests only), `none` | Persistence change |
| API version | Unversioned `/api/...` | Every endpoint under `/api/v1`; unversioned paths return `404`; the original tests had only their URLs changed, at the project owner's decision; OpenAPI info version 1.2.0 | API versioning |

Details and reasons are in `docs/IMPLEMENTATION_DECISIONS.md`.
