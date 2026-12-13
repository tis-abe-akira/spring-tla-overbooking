# Rule ledger and label map (formalize-spec hand-off)

Model: `spec/BarberShop.tla` (config `spec/BarberShop.cfg`, `N` = 4 customers, `Chairs` = 2). Memo: `spec/README.md`.

## Rule ledger

| # | Rule (memo) | Home | Name in the model |
|---|---|---|---|
| R1a | 来店: 待合に空きがあれば座る、なければ帰る | guard | label `Enter`, operator `HasRoom(q, chairs)` |
| R1b | 待っている客の数は常に `Chairs` 以下 | invariant | `QueueBounded` |
| R2a | 床屋が寝ているときに座った客が床屋を起こす | guard | label `Enter`, operator `MustWake(b)` |
| R2b | 床屋が寝ている間に待っている客がいてはいけない（起こし忘れの禁止） | invariant | `NoSleepingWithWaiters` |
| R3a | 一番早く座った客を呼ぶ（先着順） | invariant + guard | `FifoOrder`; label `Check`, operators `NextCustomer(q)`, `Without(q, c)` |
| R3b | 散髪中の客は同時に 1 人まで | invariant | `AtMostOneInChair` |
| R4 | 待っている客がいなければ床屋は寝る | guard | label `Check`, operator `ShouldSleep(q)` |
| R5 | 待合に座った客はいつか必ず散髪を終えて帰る | temporal property | `SeatedAreServed` (needs weak fairness on process `Barber`) |
| R6 | `Chairs` は 1 以上（補足） | out of model: input boundary | `ASSUME Chairs >= 1`; the implementation's constructor rejects `chairs < 1` |
| R7 | 1 回の散髪は有限の時間で終わる（補足、R5 の前提） | out of model: environment assumption | the haircut callback passed to `runBarber` must return; TLC cannot see real time |

Supporting invariants (not memo rules; they tie the per-customer view to the shop view): `TypeOK`, `WaitingMatchesQueue`, `ChairMatches`.

## Labels and their atomic units

Every unit is one hold of the single `ReentrantLock lock` in `src/main/java/barbershop/BarberShop.java`. A label that starts with `await` is a `while (!cond) condition.await()` loop at the start of the hold: while the condition is false the thread only reads and releases the lock (a stuttering step), and the label's step is the hold in which the condition is true.

| Label | Process | Atomic unit |
|---|---|---|
| `Check` | `Barber` | one hold in `BarberShop.callNextOrSleep()`: `while (barberAsleep) barberWake.await()`, then either set `barberAsleep = true` (R4) or take the head of the queue into the chair (R3) |
| `Cut` | `Barber` | one hold in `BarberShop.finishHaircut()`: mark the customer in the chair done, empty the chair, `haircutDone.signalAll()`. The haircut itself runs between `Check` and `Cut` without the lock and touches no shared state, so it is not a step |
| `Enter` | `Customer` | one hold in `BarberShop.enter()`: room check, enqueue and ticket, wake the barber if asleep (`barberWake.signal()`) — or turn away |
| `Leave` | `Customer` | one hold in `BarberShop.awaitDone(ticket)`: `while (state != DONE) haircutDone.await()`, then forget the ticket |

## Operators outside a translator rule table

The binding has no translator, so there is no rule table; `SelectSeq` (in `Without`) and `\o` (in `FifoOrder`) are used freely. Pure operators are checked by exhaustive property tests instead.

## Bug model

`spec/BarberShopBug.tla`: label `Check` only decides, a new label `Sleep` writes `barber := "asleep"` in a separate lock hold. TLC reports `NoSleepingWithWaiters` (exit 12) in 7 states: the barber sees an empty queue, a customer sits and finds the barber awake, the barber falls asleep with the customer waiting.
