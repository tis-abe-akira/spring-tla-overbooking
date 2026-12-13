------------------------ MODULE NextEligibleIndexTable ------------------------
\* OverbookingSafe!NextEligibleIndex を小さい入力すべてで TLC に評価させ、
\* 期待値テーブルを標準出力へ 1 行 1 ケースで書き出す。
\* ワーカーは 1..n、待機キューは <<1, ..., n>> とし、ランクと追い越し回数を全通り振る。
EXTENDS Naturals, Sequences, FiniteSets, TLC

CONSTANTS MaxLen, MaxOvertakesRange

VARIABLE dummy

Safe(n, tier, m) ==
    INSTANCE OverbookingSafe WITH
        Capacity <- 1, OverbookingLimit <- 1, MaxConcurrentCommits <- 2,
        Workers <- 1..n, WorkerTier <- tier, WorkerGuest <- [w \in 1..n |-> w],
        MaxOvertakes <- m,
        pc <- 0, reservedCount <- 0, version <- 0, reservations <- <<>>,
        waitQueue <- <<>>, overtaken <- 0, activeCommits <- 0,
        observedCount <- 0, observedVersion <- 0, alreadyBooked <- FALSE,
        outcome <- 0

Tiers == {"STANDARD", "PREMIUM"}

Cases ==
    UNION {
        UNION {
            { <<m, tier, ov>> : tier \in [1..n -> Tiers], ov \in [1..n -> 0..m] }
            : m \in MaxOvertakesRange }
        : n \in 1..MaxLen }

Emit(c) ==
    LET m == c[1]
        tier == c[2]
        ov == c[3]
        n == DOMAIN tier
        q == [i \in n |-> i]
    IN PrintT(<<m, [i \in n |-> tier[i]], [i \in n |-> ov[i]],
                Safe(Cardinality(n), tier, m)!NextEligibleIndex(q, ov)>>)

ASSUME \A c \in Cases : Emit(c)

Init == dummy = 0
Next == UNCHANGED dummy
================================================================================
