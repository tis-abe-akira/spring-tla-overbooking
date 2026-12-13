---------------------------- MODULE HasRoomTable ----------------------------
\* OverbookingSafe!HasRoom を小さい入力すべてで TLC に評価させ、
\* 期待値テーブルを標準出力へ 1 行 1 ケースで書き出す。
\* 1 行は <<Capacity, OverbookingLimit, ランク, 予約数, HasRoom の値>>。
EXTENDS Naturals, TLC

CONSTANTS CapacityRange, OverbookingLimitRange, MaxCount

VARIABLE dummy

Safe(c, o, tier) ==
    INSTANCE OverbookingSafe WITH
        Capacity <- c, OverbookingLimit <- o, MaxOvertakes <- 1, MaxConcurrentCommits <- 2,
        Workers <- {1}, WorkerTier <- [w \in {1} |-> tier], WorkerGuest <- [w \in {1} |-> w],
        pc <- 0, reservedCount <- 0, version <- 0, reservations <- <<>>,
        waitQueue <- <<>>, overtaken <- 0, activeCommits <- 0,
        observedCount <- 0, observedVersion <- 0, alreadyBooked <- FALSE,
        outcome <- 0

Tiers == {"STANDARD", "PREMIUM"}

Cases ==
    { <<c, o, tier, n>> : c \in CapacityRange, o \in OverbookingLimitRange, tier \in Tiers, n \in 0..MaxCount }

Emit(k) ==
    PrintT(<<k[1], k[2], k[3], k[4], Safe(k[1], k[2], k[3])!HasRoom(k[4], 1)>>)

ASSUME \A k \in Cases : Emit(k)

Init == dummy = 0
Next == UNCHANGED dummy
================================================================================
