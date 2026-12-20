# Technical Defence Guide

Plain-language explanations of the main ideas in this project, for the live review. Each topic has the idea, where it is in the code, a small example, a question a reviewer might ask, and an answer that matches what the code actually does.

Paths are relative to `src/main/java/com/kakum/lodge/` unless stated otherwise.

---

## 1. Why the project uses a layered architecture

**Simple explanation.** Each layer has one job. Controllers speak HTTP (URLs, status codes, JSON). Services hold the business rules (no overlaps, prices, history). Repositories store and find data. Because the jobs are separate, you can change one without touching the others. For example, you could swap the in-memory maps for a database without rewriting the rules.

**Code.** `controller/BookingController.java` → `service/BookingService.java` → `repository/BookingRepository.java`. Errors go to `web/GlobalExceptionHandler.java`.

**Example.** `POST /api/bookings` arrives at `BookingController.create`. That method only builds the `201 Created` response and `Location` header. It calls `BookingService.create`, which checks the rules and calls `BookingRepository.save`.

**Reviewer question.** "Where would you add a rule that guests must be 18 or older?"

**Answer.** In the service (`BookingService.checkRequest`, or a new check called from `create`/`update`), and its error would be a `BadRequestException`. A simple field rule such as "not blank" belongs on the request DTO as a Bean Validation annotation. The controller would not change.

---

## 2. How constructor injection works

**Simple explanation.** A class lists what it needs as constructor parameters. Spring creates the needed objects (beans) and passes them in when it creates the class. Nothing is looked up or created inside the class. The fields are `final`, so they can never be missing or replaced later.

**Code.** `service/BookingService.java`: the constructor takes `BookingRepository`, `CabinRepository`, `BookingPriceCalculator`, `CabinLockRegistry`, `IdempotencyRegistry`, `BookingHistoryRepository` and `Clock`. There is one constructor, so Spring uses it without `@Autowired`.

**Example.** The tests build the same service by hand, with no Spring at all. `src/test/java/com/kakum/lodge/support/ServiceFixture.java` calls `new BookingService(bookings, cabins, new BookingPriceCalculator(), locks, idempotency, history, clock)`. A test can pass a special version of a dependency, such as a history store that fails (`BookingServiceTest.FailingHistoryRepository`) or a clock it controls (`MutableClock`).

**Reviewer question.** "Why not use `@Autowired` on fields?"

**Answer.** Field injection hides dependencies, allows `null` fields, and needs Spring or reflection to test. With constructor injection, dependencies are explicit and `final`, and you can create the object in a plain unit test.

---

## 3. How the booking overlap formula works

**Simple explanation.** Two stays clash if each one starts before the other one ends:

```
existing.checkIn < new.checkOut   AND   new.checkIn < existing.checkOut
```

If either part is false, one stay ends before (or exactly when) the other starts, so they don't share a night.

**Code.** `model/Booking.java`, method `overlaps(LocalDate otherCheckIn, LocalDate otherCheckOut)`, which is `checkIn.isBefore(otherCheckOut) && otherCheckIn.isBefore(checkOut)`. It is used by `BookingService.ensureNoOverlap`. There are 15 cases in `src/test/java/com/kakum/lodge/model/BookingOverlapTest.java`.

**Example.** The existing booking is 20 → 23 December.
- 22 → 24: 20 < 24 and 22 < 23 → overlap (409).
- 18 → 21: 20 < 21 and 18 < 23 → overlap.
- 23 → 26: 20 < 26 is true, but 23 < 23 is false → no overlap.

**Reviewer question.** "Does it catch a new stay that completely contains the old one?"

**Answer.** Yes. For 19 → 25 around 20 → 23: 20 < 25 and 19 < 23 → overlap. The same two comparisons cover containing, contained, identical and partial overlaps on either side.

---

## 4. Why adjacent bookings are allowed

**Simple explanation.** The check-out day is not a night of the stay. The guest leaves in the morning, so the next guest can arrive that same day. Stays are treated as half-open intervals `[checkIn, checkOut)`: they include the first day but not the last.

**Code.** `model/Booking.java` (`overlaps` uses strict `isBefore`, not "before or equal"). Tests: `BookingRulesApiTest.backToBackBookingsAreAccepted` and `BookingServiceTest$Overlaps.allowsBackToBackStaysOnEitherSide`.

**Example.** Seed booking 1 is cabin 2, 20 → 23 December. A booking for 17 → 20 and one for 23 → 26 are both accepted.

**Reviewer question.** "What would go wrong with `<=` instead of `<`?"

**Answer.** `23 <= 23` would count as an overlap, so a guest could never check in on the day the previous guest checks out. A cabin would lose a night between every pair of bookings.

---

## 5. What idempotency means

**Simple explanation.** An operation is idempotent if doing it twice has the same effect as doing it once. `GET`, `PUT` and `DELETE` are idempotent by nature: reading twice, or setting the same values twice, changes nothing more. `POST` creates something new each time, so it is not idempotent unless the server makes it so.

**Code.** `service/IdempotencyRegistry.java` makes `POST /api/bookings` idempotent when the client sends an `Idempotency-Key`.

**Example.** Send the same booking request twice with `Idempotency-Key: demo-key-1`. Only one booking (id 3) is created, and both responses are `201` with `Location: …/api/bookings/3`.

**Reviewer question.** "Is `DELETE /api/bookings/3` idempotent if the second call returns 404?"

**Answer.** Yes, in the HTTP sense. The state of the server after the second call is the same (booking 3 is cancelled). Idempotency is about the effect, not about getting the same status code.

---

## 6. Why repeated POST requests can be dangerous

**Simple explanation.** Networks fail. A client sends a booking, the server creates it, and then the response is lost (timeout, dropped Wi-Fi). The client can't tell whether the booking was made, so it retries. Without protection, the retry creates a second booking. That means a double charge, or a cabin wrongly blocked for another guest.

**Code.** Phase 0 showed this: the same POST sent twice created two bookings (`docs/EXISTING_SYSTEM_ASSESSMENT.md`, D2). The fix is in `service/IdempotencyRegistry.java` and `controller/BookingController.java` (`create`).

**Example.** Without a key: two identical POSTs give 201, then 409 (the second overlaps the first), so the client is told its own successful booking failed. With a key: both POSTs give 201 with the same booking. Test: `BookingIdempotencyApiTest.aRepeatedRequestReplaysTheOriginal201ResponseAndCreatesNothing`.

**Reviewer question.** "Doesn't the overlap rule already stop duplicates?"

**Answer.** Only partly. The retry gets a 409 instead of the success it should get, so the client thinks the booking failed. The key lets the server recognise the retry and return the original 201.

---

## 7. How the Idempotency-Key prevents duplicate bookings

**Simple explanation.** The client generates a unique key (for example a UUID) for each booking it wants and sends it with the request. The server remembers each key with the request and the response it produced. If the same key arrives again with the same request, the server sends back the saved response and creates nothing. If the key arrives with a different request, the server answers 409. A request that fails is not remembered, so the client can fix it and retry with the same key.

**Code.** `IdempotencyRegistry.createOnce(key, request, creator)`:
1. `validateKey`: blank or longer than 255 characters → 400.
2. Lock the key's stripe (one of 64 locks, chosen by `key.hashCode()`), so requests with the same key take turns.
3. `evictExpired()`: forget keys older than `lodge.idempotency.ttl` (default 24 hours, measured with the injected `Clock`).
4. If there is a saved entry: an equal request (record `equals`) is replayed as `BookingCreation(response, replayed = true)`; anything else throws `ConflictException`.
5. Otherwise, create the booking. Save it only if creation succeeded.

`BookingController.create` adds `Idempotent-Replayed: true` to the response on a replay.

**Example.** Twelve threads send the same key at the same moment. One creates the booking; the other eleven wait on the stripe lock and then get the replay. Test: `HttpConcurrencyRestAssuredTest.concurrentRetriesWithTheSameIdempotencyKeyCreateOneBooking` (20 rounds over real HTTP).

**Reviewer question.** "What happens if the application restarts between the request and the retry?"

**Answer.** Keys and bookings are both in memory, so a restart loses both. The retry is treated as a new request and simply recreates the booking that was lost. There is no duplicate, but the original booking did not survive the restart. If bookings were moved to a database while keys stayed in memory, a retry after a restart *would* create a duplicate. That is why a real fix stores the key in the database, in the same transaction as the booking.

---

## 8. How concurrent requests are coordinated

**Simple explanation.** Checking "is the cabin free?" and then saving are two separate steps. If two requests for the same nights run at the same time, both could see "free" and both save. So the check and the save must happen as one step for that cabin. Each cabin has its own lock. A request holds the cabin's lock while it checks and saves, and other requests for that cabin wait. Requests for different cabins don't wait for each other.

**Code.**
- `concurrency/CabinLockRegistry.java`: one `ReentrantLock` per cabin, created on first use with `ConcurrentHashMap.computeIfAbsent`.
- `BookingService.create` runs capacity, overlap, pricing, save and history inside `cabinLocks.withCabinLock(cabinId, …)`.
- Update and cancel use `underBookingLocks`. It reads the booking's cabin, locks it, re-reads, and retries if the booking moved meanwhile (up to 10 attempts, then 409).
- `CabinService.update` (rate changes) also takes the cabin lock.

**Example.** Sixteen threads try overlapping stays in cabin 3 at once. Exactly one succeeds, and fifteen get `ConflictException`. Test: `BookingConcurrencyTest.concurrentOverlappingBookingsForOneCabinLetExactlyOneThrough`, repeated 100 times. When the locking was removed in an experiment, this test failed.

**Reviewer question.** "Why not just make the service methods `synchronized`?"

**Answer.** That would be one lock for the whole service, so a booking for cabin 1 would wait for an unrelated booking for cabin 3. Per-cabin locks allow different cabins to be booked in parallel. The cost is that they only work inside one JVM.

---

## 9. Why lock ordering matters

**Simple explanation.** Moving a booking between cabins needs two locks. Suppose request A moves a booking from cabin 1 to cabin 3, and request B moves one from cabin 3 to cabin 1. If each takes "its own" cabin first, A holds 1 and waits for 3 while B holds 3 and waits for 1. Both wait forever: a deadlock. The fix is that everyone takes locks in the same order, smallest cabin id first. Then A and B both try cabin 1 first; one gets it and the other waits, so no circle can form.

**Code.** `CabinLockRegistry.withCabinLocks`: `cabinIds.stream().distinct().sorted()`, lock in that order, unlock in reverse in `finally`. The idempotency stripe lock is always taken before any cabin lock, never after.

**Example.** Test `BookingConcurrencyTest.oppositeCabinMovesDoNotDeadlockAndKeepCalendarsConsistent` runs moves in both directions at once, 100 times. Every run finishes within the 30-second bound.

**Reviewer question.** "What if an exception is thrown after the first lock but before the second?"

**Answer.** The `finally` block releases only the locks that were actually acquired, which are tracked in the `acquired` list. Test: `CabinLockRegistryTest.releasesEveryLockWhenTheActionThrows`.

---

## 10. How booking history preserves snapshots

**Simple explanation.** Every create, update and cancel adds an event recording what the booking looked like before and after. A `Booking` object can never be changed once created (all fields `final`, no setters), so the "before" snapshot stays exactly as it was. The history list is only ever added to. There is no method to edit or delete events.

**Code.**
- `repository/BookingHistoryRepository.java`: `append` builds a new immutable list (`List.copyOf`) inside `ConcurrentHashMap.compute`. Readers therefore see either the old list or the new one, never a half-written one.
- `eventId` comes from one `AtomicLong`, so ids are unique and increase across all bookings.
- `model/BookingEvent.java` is a record `(eventId, bookingId, type, occurredAt, before, after)`.
- `BookingService.recordOrUndo` writes the event under the same cabin lock as the change. If recording fails, it undoes the change.

**Example.** For booking 3 (created, dates changed, cancelled), `GET /api/bookings/3/history` returns:
- CREATED (`before: null`)
- UPDATED (`before` has check-out 2027-03-04, `after` has 2027-03-03)
- CANCELLED (`after: null`)

`GET /api/bookings/3` returns 404 after the cancellation, but the history is still there.

**Reviewer question.** "Why keep cancelled bookings out of the normal booking list?"

**Answer.** The original contract (and test `deletesABooking`) says a cancelled booking returns 404 and isn't listed. Keeping history in a separate store preserves the past without changing existing endpoints.

---

## 11. Why BigDecimal is used for prices

**Simple explanation.** `double` stores numbers in binary and can't represent most decimal fractions exactly. Small errors appear and add up, and that isn't acceptable for money. `BigDecimal` stores exact decimal values and lets you choose how to round.

**Code.** `service/BookingPriceCalculator.java`: `totalFor` adds `BigDecimal` nightly rates with `BigDecimal::add` and rounds once with `setScale(2, RoundingMode.HALF_UP)`. There is no `double` or `float` anywhere in `src/main`.

**Example.** In Java, `0.1 + 0.2` as `double` is `0.30000000000000004`. As `BigDecimal`, `new BigDecimal("0.10").add(new BigDecimal("0.20"))` is exactly `0.30`. A 3-night stay at 1200.00 is exactly `3600.00`.

**Reviewer question.** "Why construct `BigDecimal` from a string, as in `new BigDecimal("900.00")`?"

**Answer.** `new BigDecimal(0.1)` copies the inexact binary value of the double, `0.1000000000000000055…`. The string constructor gives the exact decimal.

---

## 12. Why existing bookings keep their original prices

**Simple explanation.** The price is what was agreed with the guest when they booked. If the lodge raises the cabin's rate later, the guest shouldn't suddenly owe more. So the total is calculated once and stored with the booking, not recalculated from the cabin every time.

**Code.**
- `model/Booking.java` has a `totalPrice` field, set in `BookingService.create`.
- `BookingService.priceForUpdate` keeps the stored price if `Booking.isSameStay(cabinId, checkIn, checkOut)` is true. Otherwise it re-prices at today's rate.
- Seasonal pricing would only change `BookingPriceCalculator.nightlyRateFor(cabin, night)`.

**Example.** Booking 3 costs 3600.00 (3 nights × 1200.00). The rate changes to 1500.00, and booking 3 still shows 3600.00. Changing only the guest's phone keeps 3600.00. Changing the dates to 2 nights re-prices at the new rate: 2 × 1500.00 = 3000.00. Tests: `BookingServiceTest$Pricing.aCabinRateChangeDoesNotAlterExistingBookings` and `changingOnlyGuestDetailsKeepsTheAgreedPriceEvenAfterARateChange`.

**Reviewer question.** "How would you add a higher December rate?"

**Answer.** Change `nightlyRateFor(cabin, night)` to return the December rate when `night` is in December. `totalFor` already prices night by night, so a stay from 30 November to 3 December would correctly mix the two rates. Nothing else needs to change.

---

## 13. Why HTTP 409 is used for booking conflicts

**Simple explanation.** `409 Conflict` means the request is well-formed but clashes with the current state of the resource. The cabin is already taken for those nights, which is exactly that situation. `400 Bad Request` means the request itself is wrong (a missing field, check-out before check-in, too many guests), whatever the state of the server.

**Code.** `exception/ConflictException.java`, mapped to 409 in `web/GlobalExceptionHandler.conflict`. It is thrown for:
- an overlap (`BookingService.ensureNoOverlap`);
- a key reused with a different body (`IdempotencyRegistry.createOnce`);
- deleting a cabin that still has bookings (`CabinService.delete`);
- lock-retry exhaustion (`BookingService.underBookingLocks`).

**Example.** `POST` for cabin 3, 3 → 5 March, while 1 → 4 March is booked → `409 {"message":"Cabin 3 is already booked from 2027-03-01 to 2027-03-04", …}`. The same request becomes valid once the other booking is cancelled.

**Reviewer question.** "The 409 message mentions the other booking's dates. Isn't that a privacy leak?"

**Answer.** It gives only the cabin and dates, so the front desk can offer alternatives. It never gives the other guest's name or phone. Test: `BookingRulesApiTest.overlappingBookingIsRejectedWith409InTheApiErrorShapeWithoutTheOtherGuestsDetails` asserts the name and phone are absent.

---

## 14. Why DTOs are used instead of exposing domain objects

**Simple explanation.** A DTO (data transfer object) is the shape of the JSON the API promises to clients. The domain object is the shape the code works with internally. Keeping them separate means internal changes don't silently change the API, and the API can show values the model doesn't store.

**Code.** `dto/BookingRequest.java` (input, with validation annotations), `dto/BookingResponse.java`, `dto/BookingEventResponse.java`, `dto/CabinResponse.java`. Conversion happens in `BookingService.toResponse` and `toEventResponse`. Controllers never return `Booking` or `Cabin`.

**Example.** `nights` isn't stored on `Booking`; `toResponse` computes it from the dates. The original request DTO stayed exactly the same while the model gained `totalPrice`, so existing clients kept working.

**Reviewer question.** "Isn't the mapping code just duplication?"

**Answer.** It's a few lines per type, checked by the compiler, and it is the place where the API contract is decided. Returning domain objects directly would expose every field you add to the model, and would tie the JSON to internal names.

---

## 15. What the current in-memory implementation cannot guarantee

**Simple explanation.** Everything lives in the memory of one running program.
- **Durability:** a restart loses all bookings, history and idempotency keys, and the seed data comes back.
- **Multiple instances:** the locks and the key store exist inside one JVM, so two copies of the application behind a load balancer would not see each other's locks. Overlapping or duplicate bookings would become possible.
- **Transactions:** a booking change and its history event are kept consistent with the cabin lock and an undo step. This is not a database transaction, and readers (who take no lock) can briefly see a change that is then undone.

**Code.** `repository/*.java` use `ConcurrentHashMap`. `CabinLockRegistry` and `IdempotencyRegistry` keep state in fields. `BookingService.recordOrUndo` performs the undo. The limitations are stated in the README and `docs/HANDOVER.md`.

**Example.** Create a booking with `Idempotency-Key: k1`, restart the application, and retry with `k1`. The key is unknown and the first booking is gone, so the request is treated as new and creates the booking again.

**Reviewer question.** "What would you change first to run this in production?"

**Answer.** Move storage to a database:
- prevent overlaps with a database constraint or a row lock per cabin;
- store idempotency keys and history in the same transaction as the booking.

That gives durability, multi-instance safety and real atomicity. After that, add authentication, because today any caller can read guest names and phone numbers.
