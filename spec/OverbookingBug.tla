--------------------------- MODULE OverbookingBug ---------------------------
\* オーバーブッキング防止ポリシーの「ガードなし (TOCTOU バグあり)」v2 モデル。
\* 残数チェック・重複チェック (CheckEligibility) と予約確定 (CommitReservation) を
\* 別ステップに分けることで、並行リクエスト時に次の 3 種類の不変条件違反が起きることを
\* TLC で検出する。
\*   1. WithinAllowedLimit: 合計予約数が Capacity + OverbookingLimit を超える
\*   2. BufferReservedForPremium: 予備枠 (Capacity 超) に STANDARD が侵入する
\*   3. NoDuplicateGuest: 同じ guestName の申込者が 2 件以上予約確定してしまう

\* Naturals: 自然数 (0, 1, 2, ...) と加減算・比較演算を使うための標準モジュール
\* FiniteSets: 有限集合の要素数 (Cardinality) や IsFiniteSet を使うための標準モジュール
\* Sequences: 予約履歴の列 (<< >>, Append, Len) を扱うための標準モジュール
EXTENDS Naturals, FiniteSets, Sequences

\* モデル検査時のパラメータ。具体的な値は OverbookingBug.cfg で与える。
\* WorkerTier  : 各ワーカーの申込者ランク ("STANDARD" または "PREMIUM")
\* WorkerGuest : 各ワーカーの正規化済み申込者名 (重複送信テスト用に同名を含む)
CONSTANTS Capacity, OverbookingLimit, Workers, WorkerTier, WorkerGuest

\* 申込者ランクの集合
Tiers == {"STANDARD", "PREMIUM"}

\* 予約を許可する合計上限 (正式枠 + PREMIUM 専用予備枠)
MaxAllowed == Capacity + OverbookingLimit

\* ランクごとの予約許可上限:
\*   PREMIUM  -> 正式枠 + 予備枠 (MaxAllowed)
\*   STANDARD -> 正式枠のみ (Capacity)
TierLimit(w) ==
    IF WorkerTier[w] = "PREMIUM" THEN MaxAllowed ELSE Capacity

\* 予約履歴 rs の中に申込者 g の確定済み予約が含まれるか判定する純粋関数
GuestBooked(rs, g) ==
    \E i \in 1..Len(rs) : rs[i].guest = g

\* 予約履歴の各レコードが持つ型
ReservationRecord ==
    [worker : Workers, guest : {WorkerGuest[w] : w \in Workers}, tier : Tiers]

\* OverbookingBug.cfg から関数定数として割り当てるテストベンチ定義:
\*   s1, s2 -> 同じ申込者 "alice" の STANDARD ダブルサブミット
\*   s3     -> 別の STANDARD 申込者 "bob"
\*   p1, p2 -> 予備枠まで利用できる PREMIUM 申込者 "vip1", "vip2"
ModelWorkerTier ==
    [w \in Workers |->
        IF w \in {"p1", "p2"} THEN "PREMIUM" ELSE "STANDARD"]

ModelWorkerGuest ==
    [w \in Workers |->
        CASE w = "s1" -> "alice"
          [] w = "s2" -> "alice"
          [] w = "s3" -> "bob"
          [] w = "p1" -> "vip1"
          [] w = "p2" -> "vip2"]

\* 定数の前提条件:
\* テストケースが意図した競合・予備枠・重複を必ず再現できるよう構造で強制する。
ASSUME
    /\ Capacity \in Nat
    /\ OverbookingLimit \in Nat
    /\ OverbookingLimit >= 1
    /\ IsFiniteSet(Workers)
    /\ Cardinality(Workers) > MaxAllowed
    /\ DOMAIN WorkerTier = Workers
    /\ \A w \in Workers : WorkerTier[w] \in Tiers
    /\ DOMAIN WorkerGuest = Workers
    /\ \E w \in Workers : WorkerTier[w] = "PREMIUM"
    /\ \E w \in Workers : WorkerTier[w] = "STANDARD"
    /\ \E w1, w2 \in Workers : w1 # w2 /\ WorkerGuest[w1] = WorkerGuest[w2]

\* 以下は PlusCal による並行アルゴリズム記述。
\* pcal.trans により直下の TLA+ 仕様へ自動変換される。
(*--algorithm OverbookingBug
variables
    \* DB の events.reserved_count に相当する共有カウンタ
    reservedCount = 0,
    \* DB の reservations テーブルに相当する確定順ログ (要素は [worker, guest, tier])
    reservations = << >>;

\* Workers の各要素が 1 つの並行リクエスト (スレッド) として非決定的にインターリーブ実行される
process worker \in Workers
variables
    \* 読み取り時点の予約数 (プロセス固有のローカル変数)
    observedCount = 0,
    \* 読み取り時点で同一人物が予約済みだったか (SELECT COUNT(1) の非ロック結果に相当)
    alreadyBooked = FALSE;
begin
    \* ラベル 1 (Read): 現在の予約数と重複有無を読み取る。
    \* PlusCal ではラベル単位が 1 つの原子ステップになるため、ここで他プロセスへ切り替わり得る。
    CheckEligibility:
        observedCount := reservedCount;
        alreadyBooked := GuestBooked(reservations, WorkerGuest[self]);

    \* ラベル 2 (Write): 古い読み取り結果だけで可否判定して書き込む (TOCTOU)。
    \* 他ワーカーの割り込みに気付かないため、上限超過・予備枠侵入・重複確定が起きる。
    CommitReservation:
        if ~alreadyBooked /\ observedCount < TierLimit(self) then
            reservedCount := reservedCount + 1;
            reservations := Append(
                reservations,
                [worker |-> self, guest |-> WorkerGuest[self], tier |-> WorkerTier[self]]
            );
        end if;
end process;

end algorithm; *)
\* ↓ ここから下は pcal.trans による自動生成ブロック (手編集せず PlusCal 側を修正する)
\* BEGIN TRANSLATION
VARIABLES pc, reservedCount, reservations, observedCount, alreadyBooked

vars == << pc, reservedCount, reservations, observedCount, alreadyBooked >>

ProcSet == (Workers)

Init == (* Global variables *)
        /\ reservedCount = 0
        /\ reservations = << >>
        (* Process worker *)
        /\ observedCount = [self \in Workers |-> 0]
        /\ alreadyBooked = [self \in Workers |-> FALSE]
        /\ pc = [self \in ProcSet |-> "CheckEligibility"]

CheckEligibility(self) == /\ pc[self] = "CheckEligibility"
                          /\ observedCount' = [observedCount EXCEPT ![self] = reservedCount]
                          /\ alreadyBooked' = [alreadyBooked EXCEPT ![self] = GuestBooked(reservations, WorkerGuest[self])]
                          /\ pc' = [pc EXCEPT ![self] = "CommitReservation"]
                          /\ UNCHANGED << reservedCount, reservations >>

CommitReservation(self) == /\ pc[self] = "CommitReservation"
                           /\ IF ~alreadyBooked[self] /\ observedCount[self] < TierLimit(self)
                                 THEN /\ reservedCount' = reservedCount + 1
                                      /\ reservations' =                 Append(
                                                             reservations,
                                                             [worker |-> self, guest |-> WorkerGuest[self], tier |-> WorkerTier[self]]
                                                         )
                                 ELSE /\ TRUE
                                      /\ UNCHANGED << reservedCount, 
                                                      reservations >>
                           /\ pc' = [pc EXCEPT ![self] = "Done"]
                           /\ UNCHANGED << observedCount, alreadyBooked >>

worker(self) == CheckEligibility(self) \/ CommitReservation(self)

(* Allow infinite stuttering to prevent deadlock on termination. *)
Terminating == /\ \A self \in ProcSet: pc[self] = "Done"
               /\ UNCHANGED vars

Next == (\E self \in Workers: worker(self))
           \/ Terminating

Spec == Init /\ [][Next]_vars

Termination == <>(\A self \in ProcSet: pc[self] = "Done")

\* END TRANSLATION

\* 型不変条件: 各変数が取り得る値域に収まっていること。
\* 安全性違反を TypeOK で握りつぶさないよう、上限は Cardinality(Workers) にしている。
TypeOK ==
    /\ reservedCount \in 0..Cardinality(Workers)
    /\ observedCount \in [Workers -> 0..Cardinality(Workers)]
    /\ alreadyBooked \in [Workers -> BOOLEAN]
    /\ Len(reservations) <= Cardinality(Workers)
    /\ \A i \in 1..Len(reservations) : reservations[i] \in ReservationRecord

\* 安全性不変条件 1 (合計上限の遵守):
\* どの瞬間も予約数が Capacity + OverbookingLimit を超えないこと。
WithinAllowedLimit ==
    /\ reservedCount <= MaxAllowed
    /\ Len(reservations) <= MaxAllowed

\* 安全性不変条件 2 (予備枠は PREMIUM 専用):
\* Capacity 件を超えた位置 (予備枠) に入る予約はすべて PREMIUM であること。
BufferReservedForPremium ==
    \A i \in 1..Len(reservations) :
        i > Capacity => reservations[i].tier = "PREMIUM"

\* 安全性不変条件 3 (同一人物の重複予約禁止):
\* 確定済み予約の中に同じ guestName が 2 件以上存在しないこと。
NoDuplicateGuest ==
    \A i, j \in 1..Len(reservations) :
        i # j => reservations[i].guest # reservations[j].guest

=============================================================================
