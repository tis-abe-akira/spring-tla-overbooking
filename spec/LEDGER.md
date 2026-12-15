# Rule ledger and atomic units (formalize-spec steps 2 and 4)

## Rule ledger

| Memo rule | Home | Name |
|---|---|---|
| 1. 空きがあれば座る、なければ帰る | guard in `Arrive`, via pure operator | `ArrivalDecision` |
| 1. 待っている客は `Chairs` 以下 | invariant | `QueueWithinChairs` |
| 2. 寝ている床屋を座った客が起こす | guard in `Arrive`, via pure operator | `WakesBarber` |
| 2. 床屋が寝ている間に待つ客はいない | invariant | `NoSleepingWithWaiting` |
| 3. 先着順に呼ぶ | guard in `Check` / `Sleep` (takes `Head`), invariant | `ServedInSeatOrder` |
| 3. 散髪中は 1 人まで | invariant | `AtMostOneCutting` |
| 4. 待つ客がいなければ寝る | guard in `Check` / `Sleep` | — |
| 5. 座った客はいつか必ず終わる | temporal property (weak fairness on every process) | `EverySeatedFinishes` |
| 散髪にかかる時間 | out of model: no shared state changes while cutting | — |

## Labels and their Java atomic units

One `ReentrantLock` in `BarberShop` guards all shared state. A `Condition.await` releases the lock, so the code before it and the code after it are two separate holds.

| Label | Process | Java atomic unit |
|---|---|---|
| `Arrive` | customer | `BarberShop.visit`: the one lock hold that decides, enqueues and signals the barber |
| `Check` | barber | `BarberShop.nextCustomer`: the lock hold from `lock()` to the first `await` (or to taking a customer) |
| `Sleep` | barber | `BarberShop.nextCustomer`: each lock hold that starts when `await` returns |
| `Finish` | barber | `BarberShop.finish`: the lock hold that marks the customer done and signals them |

The customer's wait for its own haircut (`await` on its done flag) changes no shared state, so it has no label.
