-------------------------- MODULE OverbookingSafe --------------------------
\* オーバーブッキング防止ポリシーの「ガードあり」v2 モデル。
\* 次の 3 つの仕組みを組み合わせ、有限モデル内の全インターリーブで安全性 (Safety) と
\* 無飢餓・終了性 (Termination / Liveness) の両方が成り立つことを TLC で検証する。
\*   1. 優先度付き待機キュー (追い越し上限 MaxOvertakes で STANDARD の飢餓を防ぐ)
\*   2. version 楽観ロック (CAS) + 競合時の先頭再投入リトライ (空き枠があるのに 409 にしない)
\*   3. DB の UNIQUE (event_id, guest_name) 制約に相当するコミット時の重複チェック
\* また、待機キューに入る前に満席を判定し、ランク上限に達していれば並ばずに拒否する (PreCheck)。

\* Naturals: 自然数演算、FiniteSets: 有限集合、Sequences: 待機キューと予約履歴の列操作
EXTENDS Naturals, FiniteSets, Sequences

\* モデル検査時のパラメータ。具体的な値は OverbookingSafe.cfg で与える。
\* MaxOvertakes         : 待機中の STANDARD が PREMIUM に追い越されてよい上限回数 (アプリでは K = 3)
\* MaxConcurrentCommits : 同時に CAS 読み取り〜更新へ進めるワーカー上限 (2 以上で競合を再現)
CONSTANTS
    Capacity,
    OverbookingLimit,
    MaxOvertakes,
    MaxConcurrentCommits,
    Workers,
    WorkerTier,
    WorkerGuest

\* 申込者ランクと各ワーカーの最終結果
Tiers == {"STANDARD", "PREMIUM"}
Outcomes == {"pending", "confirmed", "full", "duplicate"}

\* 予約を許可する合計上限 (正式枠 + PREMIUM 専用予備枠)
MaxAllowed == Capacity + OverbookingLimit

\* ランクごとの予約許可上限:
\*   PREMIUM  -> 正式枠 + 予備枠 (MaxAllowed)
\*   STANDARD -> 正式枠のみ (Capacity)
TierLimit(w) ==
    IF WorkerTier[w] = "PREMIUM" THEN MaxAllowed ELSE Capacity

\* 予約数 count のときに、ワーカー w のランクにまだ空きがあるか判定する純粋関数。
\* 待機キュー前の早期満席判定 (PreCheck) と確定時の満席判定 (CasCommit) の両方が使う。
HasRoom(count, w) ==
    count < TierLimit(w)

\* 予約履歴 rs の中に申込者 g の確定済み予約が含まれるか判定する純粋関数
GuestBooked(rs, g) ==
    \E i \in 1..Len(rs) : rs[i].guest = g

\* 予約履歴の各レコードが持つ型
ReservationRecord ==
    [worker : Workers, guest : {WorkerGuest[w] : w \in Workers}, tier : Tiers]

\* 非空の自然数集合から最小値を返す補助関数
Min(S) ==
    CHOOSE x \in S : \A y \in S : x <= y

\* 待機キュー q の中で、既に MaxOvertakes 回追い越されている STANDARD の添字集合
BlockingStdIndices(q, ov) ==
    {j \in 1..Len(q) : WorkerTier[q[j]] = "STANDARD" /\ ov[q[j]] >= MaxOvertakes}

\* 待機キュー q の中の PREMIUM ワーカーの添字集合
PremIndices(q) ==
    {i \in 1..Len(q) : WorkerTier[q[i]] = "PREMIUM"}

\* 優先制御スケジューラ (純粋関数):
\* 次にキューから取り出す添字を決定する。
\*   - 追い越し上限に達した STANDARD (blocking) より前に PREMIUM がいれば先頭の PREMIUM を選ぶ。
\*   - blocking が存在しない場合も先頭の PREMIUM を選ぶ。
\*   - それ以外 (PREMIUM がいない、または blocking が先頭側にある) は先頭 (1) を選んで飢餓を防ぐ。
NextEligibleIndex(q, ov) ==
    LET blocking == BlockingStdIndices(q, ov)
        prems    == PremIndices(q)
    IN IF prems # {} /\ (blocking = {} \/ Min(prems) < Min(blocking))
       THEN Min(prems)
       ELSE 1

\* 列 q から添字 idx の要素を取り除いた新しい列を返す
RemoveAt(q, idx) ==
    SubSeq(q, 1, idx - 1) \o SubSeq(q, idx + 1, Len(q))

\* 添字 idx のワーカーが取り出されたときに、追い越し回数マップ ov を更新する。
\* 取り出されたのが PREMIUM の場合、その前に並んでいたすべての STANDARD の overtaken を +1 する。
UpdateOvertaken(q, idx, ov) ==
    IF WorkerTier[q[idx]] = "PREMIUM"
    THEN [w \in Workers |->
            IF \E k \in 1..(idx - 1) : q[k] = w /\ WorkerTier[w] = "STANDARD"
            THEN ov[w] + 1
            ELSE ov[w]]
    ELSE ov

\* OverbookingSafe.cfg から関数定数として割り当てるテストベンチ定義:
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
\* 予備枠・重複・追い越し・CAS 競合のすべてが到達可能になる構成を構造で強制する。
ASSUME
    /\ Capacity \in Nat
    /\ OverbookingLimit \in Nat
    /\ OverbookingLimit >= 1
    /\ MaxOvertakes \in Nat
    /\ MaxOvertakes >= 1
    /\ MaxConcurrentCommits \in Nat
    /\ MaxConcurrentCommits >= 2
    /\ IsFiniteSet(Workers)
    /\ Cardinality(Workers) > MaxAllowed
    /\ DOMAIN WorkerTier = Workers
    /\ \A w \in Workers : WorkerTier[w] \in Tiers
    /\ DOMAIN WorkerGuest = Workers
    /\ \E w \in Workers : WorkerTier[w] = "PREMIUM"
    /\ \E w \in Workers : WorkerTier[w] = "STANDARD"
    /\ \E w1, w2 \in Workers : w1 # w2 /\ WorkerGuest[w1] = WorkerGuest[w2]

\* 以下は PlusCal の弱公平 (fair) アルゴリズム記述。
\* 弱公平を付与することで、実行可能なワーカーが放置されず必ず終了 (Termination) することを検証できる。
(*--fair algorithm OverbookingSafe
variables
    \* DB の events.reserved_count に相当する共有カウンタ
    reservedCount = 0,
    \* DB の events.version に相当する楽観ロック用バージョン番号
    version = 0,
    \* DB の reservations テーブルに相当する確定順ログ
    reservations = << >>,
    \* 受付調停用の待機キュー (先頭が index 1)
    waitQueue = << >>,
    \* 各ワーカーが後続の PREMIUM に追い越された回数
    overtaken = [w \in Workers |-> 0],
    \* 現在 Admit 〜 Release の間にある並行コミット中のワーカー数
    activeCommits = 0;

\* Workers の各要素が 1 つの並行リクエストとして非決定的にインターリーブ実行される
process worker \in Workers
variables
    \* 読み取り時点の予約数・バージョン・重複有無 (コミット後に 0 / FALSE へ戻して状態空間を抑える)
    observedCount = 0,
    observedVersion = 0,
    alreadyBooked = FALSE,
    \* このリクエストの最終処理結果 ("pending" の間は CAS 衝突時にリトライする)
    outcome = "pending";
begin
    \* ラベル 0 (PreCheck): 待機キューに入る前の早期満席判定。
    \* EventReservationService がキューに並ぶ前に 1 回だけ発行する events 行の SELECT (findById) に対応。
    \* 読んだ時点で自分のランク上限に達していれば、キューにも同時コミット枠にも触れずに "full" で終わる。
    \* 読んでから Enqueue までの間に他のワーカーが確定できるので、CasCommit の満席判定は残す。
    PreCheck:
        if ~HasRoom(reservedCount, self) then
            outcome := "full";
            goto Done;
        end if;

    \* ラベル 1 (Enqueue): 空きがあれば受付調停キューの末尾に並ぶ。
    Enqueue:
        waitQueue := Append(waitQueue, self);

    \* ラベル 2 (Admit): PriorityAdmissionQueue のレーンのロック内で行う出庫。
    \* 並行コミット枠に空きがあり、かつ優先スケジューラが自分を選んだときだけキューから外れて枠を 1 つ取る。
    Admit:
        await activeCommits < MaxConcurrentCommits
            /\ Len(waitQueue) > 0
            /\ waitQueue[NextEligibleIndex(waitQueue, overtaken)] = self;
        with idx = NextEligibleIndex(waitQueue, overtaken) do
            overtaken := UpdateOvertaken(waitQueue, idx, overtaken);
            waitQueue := RemoveAt(waitQueue, idx);
        end with;
        activeCommits := activeCommits + 1;

    \* ラベル 3 (Read): ReservationCommitter のトランザクション冒頭の読み取り。
    \* 出庫とは別のステップなので、出庫してから読むまでの間に他のワーカーのコミットが割り込める。
    Read:
        observedCount := reservedCount;
        observedVersion := version;
        alreadyBooked := GuestBooked(reservations, WorkerGuest[self]);

    \* ラベル 4 (CasCommit):
    \* 同じトランザクション内の判定と更新に対応。判定の順番も ReservationCommitter と同じにする。
    \*   1. 読み取り時点で同名予約済み -> "duplicate" (409 DUPLICATE_RESERVATION)
    \*   2. 読み取り時点で自分のランク上限に到達済み -> "full" (409 EVENT_CAPACITY_EXCEEDED)
    \*   3. version 一致 (WHERE id = ? AND version = ? の UPDATE が 1 行更新) -> INSERT へ進む
    \*      3a. UNIQUE (event_id, guest_name) 違反 -> "duplicate" (UPDATE ごとロールバック)
    \*      3b. それ以外 -> 予約確定 ("confirmed") し version を +1
    \*   4. version 不一致 (CAS 競合) -> outcome は "pending" のまま Release へ進み、再投入する
    \*      UPDATE が空振りしたので INSERT は行われず、UNIQUE 制約もここでは効かない
    CasCommit:
        if alreadyBooked then
            outcome := "duplicate";
        elsif ~HasRoom(observedCount, self) then
            outcome := "full";
        elsif version = observedVersion then
            if GuestBooked(reservations, WorkerGuest[self]) then
                outcome := "duplicate";
            else
                reservedCount := reservedCount + 1;
                version := version + 1;
                reservations := Append(
                    reservations,
                    [worker |-> self, guest |-> WorkerGuest[self], tier |-> WorkerTier[self]]
                );
                outcome := "confirmed";
            end if;
        end if;
        \* 使い終わったローカル変数を初期化し、意味のない状態分岐を削減する
        observedCount := 0;
        observedVersion := 0;
        alreadyBooked := FALSE;

    \* ラベル 5 (Release): トランザクション後にレーンのロック内でコミット枠を返す。
    \* CAS 競合なら、枠の返却とキュー先頭への再投入を同じロック内で行う (PriorityAdmissionQueue.releaseAndRequeue)。
    \* 2 つを別のステップにすると、キューから外れている間に PREMIUM が追い越し回数に数えられずに出庫でき、
    \* BoundedOvertakes が実装上は破れる。
    Release:
        activeCommits := activeCommits - 1;
        if outcome = "pending" then
            waitQueue := <<self>> \o waitQueue;
            goto Admit;
        end if;
end process;

end algorithm; *)
\* ↓ ここから下は pcal.trans による自動生成ブロック (手編集せず PlusCal 側を修正する)
\* BEGIN TRANSLATION
VARIABLES pc, reservedCount, version, reservations, waitQueue, overtaken, 
          activeCommits, observedCount, observedVersion, alreadyBooked, 
          outcome

vars == << pc, reservedCount, version, reservations, waitQueue, overtaken, 
           activeCommits, observedCount, observedVersion, alreadyBooked, 
           outcome >>

ProcSet == (Workers)

Init == (* Global variables *)
        /\ reservedCount = 0
        /\ version = 0
        /\ reservations = << >>
        /\ waitQueue = << >>
        /\ overtaken = [w \in Workers |-> 0]
        /\ activeCommits = 0
        (* Process worker *)
        /\ observedCount = [self \in Workers |-> 0]
        /\ observedVersion = [self \in Workers |-> 0]
        /\ alreadyBooked = [self \in Workers |-> FALSE]
        /\ outcome = [self \in Workers |-> "pending"]
        /\ pc = [self \in ProcSet |-> "PreCheck"]

PreCheck(self) == /\ pc[self] = "PreCheck"
                  /\ IF ~HasRoom(reservedCount, self)
                        THEN /\ outcome' = [outcome EXCEPT ![self] = "full"]
                             /\ pc' = [pc EXCEPT ![self] = "Done"]
                        ELSE /\ pc' = [pc EXCEPT ![self] = "Enqueue"]
                             /\ UNCHANGED outcome
                  /\ UNCHANGED << reservedCount, version, reservations, 
                                  waitQueue, overtaken, activeCommits, 
                                  observedCount, observedVersion, 
                                  alreadyBooked >>

Enqueue(self) == /\ pc[self] = "Enqueue"
                 /\ waitQueue' = Append(waitQueue, self)
                 /\ pc' = [pc EXCEPT ![self] = "Admit"]
                 /\ UNCHANGED << reservedCount, version, reservations, 
                                 overtaken, activeCommits, observedCount, 
                                 observedVersion, alreadyBooked, outcome >>

Admit(self) == /\ pc[self] = "Admit"
               /\   activeCommits < MaxConcurrentCommits
                  /\ Len(waitQueue) > 0
                  /\ waitQueue[NextEligibleIndex(waitQueue, overtaken)] = self
               /\ LET idx == NextEligibleIndex(waitQueue, overtaken) IN
                    /\ overtaken' = UpdateOvertaken(waitQueue, idx, overtaken)
                    /\ waitQueue' = RemoveAt(waitQueue, idx)
               /\ activeCommits' = activeCommits + 1
               /\ pc' = [pc EXCEPT ![self] = "Read"]
               /\ UNCHANGED << reservedCount, version, reservations, 
                               observedCount, observedVersion, alreadyBooked, 
                               outcome >>

Read(self) == /\ pc[self] = "Read"
              /\ observedCount' = [observedCount EXCEPT ![self] = reservedCount]
              /\ observedVersion' = [observedVersion EXCEPT ![self] = version]
              /\ alreadyBooked' = [alreadyBooked EXCEPT ![self] = GuestBooked(reservations, WorkerGuest[self])]
              /\ pc' = [pc EXCEPT ![self] = "CasCommit"]
              /\ UNCHANGED << reservedCount, version, reservations, waitQueue, 
                              overtaken, activeCommits, outcome >>

CasCommit(self) == /\ pc[self] = "CasCommit"
                   /\ IF alreadyBooked[self]
                         THEN /\ outcome' = [outcome EXCEPT ![self] = "duplicate"]
                              /\ UNCHANGED << reservedCount, version, 
                                              reservations >>
                         ELSE /\ IF ~HasRoom(observedCount[self], self)
                                    THEN /\ outcome' = [outcome EXCEPT ![self] = "full"]
                                         /\ UNCHANGED << reservedCount, 
                                                         version, reservations >>
                                    ELSE /\ IF version = observedVersion[self]
                                               THEN /\ IF GuestBooked(reservations, WorkerGuest[self])
                                                          THEN /\ outcome' = [outcome EXCEPT ![self] = "duplicate"]
                                                               /\ UNCHANGED << reservedCount, 
                                                                               version, 
                                                                               reservations >>
                                                          ELSE /\ reservedCount' = reservedCount + 1
                                                               /\ version' = version + 1
                                                               /\ reservations' =                 Append(
                                                                                      reservations,
                                                                                      [worker |-> self, guest |-> WorkerGuest[self], tier |-> WorkerTier[self]]
                                                                                  )
                                                               /\ outcome' = [outcome EXCEPT ![self] = "confirmed"]
                                               ELSE /\ TRUE
                                                    /\ UNCHANGED << reservedCount, 
                                                                    version, 
                                                                    reservations, 
                                                                    outcome >>
                   /\ observedCount' = [observedCount EXCEPT ![self] = 0]
                   /\ observedVersion' = [observedVersion EXCEPT ![self] = 0]
                   /\ alreadyBooked' = [alreadyBooked EXCEPT ![self] = FALSE]
                   /\ pc' = [pc EXCEPT ![self] = "Release"]
                   /\ UNCHANGED << waitQueue, overtaken, activeCommits >>

Release(self) == /\ pc[self] = "Release"
                 /\ activeCommits' = activeCommits - 1
                 /\ IF outcome[self] = "pending"
                       THEN /\ waitQueue' = <<self>> \o waitQueue
                            /\ pc' = [pc EXCEPT ![self] = "Admit"]
                       ELSE /\ pc' = [pc EXCEPT ![self] = "Done"]
                            /\ UNCHANGED waitQueue
                 /\ UNCHANGED << reservedCount, version, reservations, 
                                 overtaken, observedCount, observedVersion, 
                                 alreadyBooked, outcome >>

worker(self) == PreCheck(self) \/ Enqueue(self) \/ Admit(self)
                   \/ Read(self) \/ CasCommit(self) \/ Release(self)

(* Allow infinite stuttering to prevent deadlock on termination. *)
Terminating == /\ \A self \in ProcSet: pc[self] = "Done"
               /\ UNCHANGED vars

Next == (\E self \in Workers: worker(self))
           \/ Terminating

Spec == /\ Init /\ [][Next]_vars
        /\ WF_vars(Next)

Termination == <>(\A self \in ProcSet: pc[self] = "Done")

\* END TRANSLATION

\* 型不変条件:
\* 安全性や追い越し上限の違反を TypeOK が先にマスクしないよう、
\* reservedCount / version は Cardinality(Workers) まで、overtaken は MaxOvertakes + 1 まで許容する。
TypeOK ==
    /\ reservedCount \in 0..Cardinality(Workers)
    /\ version \in 0..Cardinality(Workers)
    /\ observedCount \in [Workers -> 0..Cardinality(Workers)]
    /\ observedVersion \in [Workers -> 0..Cardinality(Workers)]
    /\ alreadyBooked \in [Workers -> BOOLEAN]
    /\ outcome \in [Workers -> Outcomes]
    /\ Len(reservations) <= Cardinality(Workers)
    /\ \A i \in 1..Len(reservations) : reservations[i] \in ReservationRecord
    /\ Len(waitQueue) <= Cardinality(Workers)
    /\ \A i \in 1..Len(waitQueue) : waitQueue[i] \in Workers
    /\ overtaken \in [Workers -> 0..(MaxOvertakes + 1)]
    /\ activeCommits \in 0..MaxConcurrentCommits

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

\* 公平性不変条件 (追い越し回数の上界):
\* どのワーカーも MaxOvertakes 回を超えて後続の PREMIUM に追い越されないこと。
BoundedOvertakes ==
    \A w \in Workers : overtaken[w] <= MaxOvertakes

\* 帰納的補題 (バージョン同期):
\* 予約確定ごとに version・reservedCount・reservations 件数が揃って +1 されること。
VersionMatchesReservedCount ==
    /\ version = reservedCount
    /\ Len(reservations) = reservedCount

\* 満席判定の妥当性:
\* "full" で拒否されたなら、実際に予約数がそのワーカーのランク上限に達していること。
FullImpliesTierLimitReached ==
    \A w \in Workers : outcome[w] = "full" => reservedCount >= TierLimit(w)

\* 早期満席判定の規則 (行動性質):
\* PreCheck を抜けるワーカーは、その時点の予約数で自分のランクに空きがあるときだけ Enqueue へ進み、
\* 空きが無ければ待機キューに並ばずに "full" で終わる。
PreCheckFollowsTierLimit ==
    [][\A w \in Workers :
        (pc[w] = "PreCheck" /\ pc'[w] # "PreCheck") =>
            IF HasRoom(reservedCount, w)
            THEN pc'[w] = "Enqueue" /\ outcome'[w] = "pending"
            ELSE pc'[w] = "Done" /\ outcome'[w] = "full" /\ waitQueue' = waitQueue]_vars

\* 重複判定の妥当性:
\* "duplicate" で拒否されたなら、同一人物の予約が実際に 1 件確定していること。
DuplicateImpliesGuestBooked ==
    \A w \in Workers : outcome[w] = "duplicate" => GuestBooked(reservations, WorkerGuest[w])

=============================================================================
