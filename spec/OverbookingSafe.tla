-------------------------- MODULE OverbookingSafe --------------------------
\* オーバーブッキング防止ポリシーの「ガードあり」v3 モデル（予約キャンセル・再予約対応）。
\* 次の仕組みを組み合わせ、有限モデル内の全インターリーブで安全性 (Safety) と
\* 無飢餓・終了性 (Termination / Liveness) の両方が成り立つことを TLC で検証する。
\*   1. 優先度付き待機キュー (追い越し上限 MaxOvertakes で STANDARD の飢餓を防ぐ)
\*   2. version 楽観ロック (CAS) + 競合時の先頭再投入リトライ (予約確定・キャンセル双方の衝突を調停)
\*   3. 有効予約に対する重複チェック (DB のアクティブ一意制約相当。キャンセル後の同一ゲスト再予約を許可)
\*   4. 予約単位の原子的状態遷移 (CONFIRMED -> CANCELLED。二重キャンセルは 409 で拒否)

\* Naturals: 自然数演算、FiniteSets: 有限集合、Sequences: 待機キューと予約履歴の列操作
EXTENDS Naturals, FiniteSets, Sequences

\* モデル検査時のパラメータ。具体的な値は OverbookingSafe.cfg で与える。
\* MaxOvertakes         : 待機中の STANDARD が PREMIUM に追い越されてよい上限回数 (アプリでは K = 3)
\* MaxConcurrentCommits : 同時に CAS 読み取り〜更新へ進めるワーカー上限 (2 以上で競合を再現)
\* Cancelers            : 並行してキャンセルを実行するプロセス集合 (二重キャンセル・再予約競合を再現)
\* MaxCancels           : モデル検査で確定させてよいキャンセル上限回数 (状態空間を有限・高速に保つ)
CONSTANTS
    Capacity,
    OverbookingLimit,
    MaxOvertakes,
    MaxConcurrentCommits,
    Workers,
    Cancelers,
    MaxCancels,
    WorkerTier,
    WorkerGuest

\* 申込者ランク、予約ステータス、各ワーカー・キャンセラーの最終結果
Tiers == {"STANDARD", "PREMIUM"}
ReservationStatuses == {"CONFIRMED", "CANCELLED"}
Outcomes == {"pending", "confirmed", "full", "duplicate"}
CancelOutcomes == {"pending", "cancelled", "already_cancelled", "not_found", "skipped"}

\* 予約を許可する合計上限 (正式枠 + PREMIUM 専用予備枠)
MaxAllowed == Capacity + OverbookingLimit

\* ランクごとの予約許可上限:
\*   PREMIUM  -> 正式枠 + 予備枠 (MaxAllowed)
\*   STANDARD -> 正式枠のみ (Capacity)
TierLimit(w) ==
    IF WorkerTier[w] = "PREMIUM" THEN MaxAllowed ELSE Capacity

\* 有効 (CONFIRMED) な予約だけの部分列 (ID 順を保つ)
ActiveReservations(rs) ==
    SelectSeq(rs, LAMBDA r : r.status = "CONFIRMED")

\* キャンセル済み (CANCELLED) な予約だけの部分列
CancelledReservations(rs) ==
    SelectSeq(rs, LAMBDA r : r.status = "CANCELLED")

\* 予約履歴 rs の中に申込者 g の「有効な (CONFIRMED)」予約が含まれるか判定する純粋関数
\* キャンセル済みの履歴があっても有効予約がなければ FALSE となり、再予約が許可される。
GuestBooked(rs, g) ==
    \E i \in 1..Len(rs) : rs[i].status = "CONFIRMED" /\ rs[i].guest = g

\* 予約履歴の各レコードが持つ型
ReservationRecord ==
    [id : 1..Cardinality(Workers),
     worker : Workers,
     guest : {WorkerGuest[w] : w \in Workers},
     tier : Tiers,
     status : ReservationStatuses]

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
\* 予備枠・重複・追い越し・CAS 競合・並行キャンセルと再予約のすべてが到達可能になる構成を構造で強制する。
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
    /\ IsFiniteSet(Cancelers)
    /\ Cardinality(Cancelers) >= 2
    /\ Workers \cap Cancelers = {}
    /\ MaxCancels \in Nat
    /\ MaxCancels >= 1
    /\ DOMAIN WorkerTier = Workers
    /\ \A w \in Workers : WorkerTier[w] \in Tiers
    /\ DOMAIN WorkerGuest = Workers
    /\ \E w \in Workers : WorkerTier[w] = "PREMIUM"
    /\ \E w \in Workers : WorkerTier[w] = "STANDARD"
    /\ \E w1, w2 \in Workers : w1 # w2 /\ WorkerGuest[w1] = WorkerGuest[w2]

\* 以下は PlusCal の弱公平 (fair) アルゴリズム記述。
\* 弱公平を付与することで、実行可能なワーカーおよびキャンセラーが放置されず必ず終了 (Termination) することを検証できる。
(*--fair algorithm OverbookingSafe
variables
    \* DB の events.reserved_count に相当する有効予約数の共有カウンタ
    reservedCount = 0,
    \* DB の events.version に相当する楽観ロック用バージョン番号 (確定・キャンセル双方で +1)
    version = 0,
    \* DB の reservations テーブルに相当する予約レコード列 (CONFIRMED / CANCELLED の履歴を保持)
    reservations = << >>,
    \* 受付調停用の待機キュー (先頭が index 1)
    waitQueue = << >>,
    \* 各ワーカーが後続の PREMIUM に追い越された回数
    overtaken = [w \in Workers |-> 0],
    \* 現在 AdmitAndRead 〜 CasCommit の間にある並行コミット中のワーカー数
    activeCommits = 0,
    \* これまでに確定したキャンセル件数 (モデル検査の状態爆発を抑える上界)
    cancelCount = 0,
    \* c1 が選択したキャンセル対象 ID (c2 と競合させるための共有ターゲット)
    sharedCancelTarget = 0;

\* Workers の各要素が 1 つの並行予約リクエストとして非決定的にインターリーブ実行される
process worker \in Workers
variables
    \* 読み取り時点の予約数・バージョン (コミット後に 0 へ戻して状態空間を抑える)
    observedCount = 0,
    observedVersion = 0,
    \* このリクエストの最終処理結果 ("pending" の間は CAS 衝突時にリトライする)
    outcome = "pending";
begin
    \* ラベル 1 (Enqueue): まず受付調停キューの末尾に並ぶ。
    Enqueue:
        waitQueue := Append(waitQueue, self);

    \* ラベル 2 (AdmitAndRead):
    \* 並行コミット枠に空きがあり、かつ優先スケジューラが自分を選んだときだけ出庫して読み取る。
    AdmitAndRead:
        await activeCommits < MaxConcurrentCommits
            /\ Len(waitQueue) > 0
            /\ waitQueue[NextEligibleIndex(waitQueue, overtaken)] = self;
        with idx = NextEligibleIndex(waitQueue, overtaken) do
            overtaken := UpdateOvertaken(waitQueue, idx, overtaken);
            waitQueue := RemoveAt(waitQueue, idx);
        end with;
        activeCommits := activeCommits + 1;
        observedCount := reservedCount;
        observedVersion := version;

    \* ラベル 3 (CasCommit):
    \* 1 トランザクション内の原子的更新 (有効予約へのアクティブ一意制約 + WHERE id = ? AND version = ?) に対応。
    \*   1. 既に同名の有効予約 (CONFIRMED) が存在 -> "duplicate" (409 DUPLICATE_RESERVATION)
    \*   2. version 不一致 (並行確定または並行キャンセルによる CAS 競合) -> キュー先頭へ戻して再試行
    \*   3. 自分のランク上限に到達済み -> "full" (409 EVENT_CAPACITY_EXCEEDED)
    \*   4. version 一致かつ空きあり -> 予約確定 ("confirmed") し reservedCount・version を +1
    CasCommit:
        activeCommits := activeCommits - 1;
        if GuestBooked(reservations, WorkerGuest[self]) then
            outcome := "duplicate";
            observedCount := 0;
            observedVersion := 0;
        elsif version # observedVersion then
            waitQueue := <<self>> \o waitQueue;
            \* 使い終わったローカル変数を初期化し、意味のない状態分岐を削減する
            observedCount := 0;
            observedVersion := 0;
            goto AdmitAndRead;
        elsif observedCount >= TierLimit(self) then
            outcome := "full";
            observedCount := 0;
            observedVersion := 0;
        else
            reservedCount := reservedCount + 1;
            version := version + 1;
            reservations := Append(
                reservations,
                [id |-> Len(reservations) + 1,
                 worker |-> self,
                 guest |-> WorkerGuest[self],
                 tier |-> WorkerTier[self],
                 status |-> "CONFIRMED"]
            );
            outcome := "confirmed";
            observedCount := 0;
            observedVersion := 0;
        end if;
end process;

\* Cancelers の各要素が並行キャンセルリクエストとして動作する。
\* targetId = 0 は「存在しない予約 ID」、同一 targetId の選択は「同時二重キャンセル」を表す。
process canceler \in Cancelers
variables
    targetId = 0,
    cancelObsVersion = 0,
    cancelObsStatus = "NONE",
    cancelOutcome = "pending";
begin
    \* ラベル 1 (CancelPickAndRead):
    \* c1 は 0 (存在しない予約) 〜 Len(reservations) の任意 ID を選択して読み取る。
    \* c2 は c1 が対象を選択した直後から同じ予約 ID を並行して狙い、同時二重キャンセルと CAS 競合を再現する。
    CancelPickAndRead:
        if self = "c1" then
            await Len(reservations) > 0 \/ (\A w \in Workers : pc[w] = "Done");
            with tid \in (IF Len(reservations) <= 1 THEN 0..Len(reservations) ELSE {1, Len(reservations)}) do
                if tid = 0 then
                    cancelOutcome := "not_found";
                    targetId := 0;
                    cancelObsVersion := 0;
                    cancelObsStatus := "NONE";
                    goto Done;
                else
                    targetId := tid;
                    sharedCancelTarget := tid;
                    cancelObsVersion := version;
                    cancelObsStatus := reservations[tid].status;
                end if;
            end with;
        else
            await sharedCancelTarget > 0 \/ pc["c1"] = "Done";
            if sharedCancelTarget > 0 then
                targetId := sharedCancelTarget;
                cancelObsVersion := version;
                cancelObsStatus := reservations[sharedCancelTarget].status;
            elsif Len(reservations) > 0 then
                targetId := 1;
                cancelObsVersion := version;
                cancelObsStatus := reservations[1].status;
            else
                cancelOutcome := "not_found";
                targetId := 0;
                cancelObsVersion := 0;
                cancelObsStatus := "NONE";
                goto Done;
            end if;
        end if;

    \* ラベル 2 (CancelCas):
    \* 対象予約の現在状態と events.version の CAS で原子的キャンセルを実行する。
    \*   1. 既に CANCELLED -> "already_cancelled" (409 RESERVATION_ALREADY_CANCELLED)
    \*   2. キャンセル上限到達 -> "skipped" (モデル検査上の打ち切り)
    \*   3. version 一致かつ CONFIRMED -> status を CANCELLED へ遷移し reservedCount を -1、version を +1
    \*   4. 並行予約や並行キャンセルと CAS 競合 -> 最新状態を読み直してリトライ
    CancelCas:
        if targetId = 0 \/ targetId > Len(reservations) then
            cancelOutcome := "not_found";
            targetId := 0;
            cancelObsVersion := 0;
            cancelObsStatus := "NONE";
        elsif cancelObsStatus = "CANCELLED" then
            cancelOutcome := "already_cancelled";
            targetId := 0;
            cancelObsVersion := 0;
            cancelObsStatus := "NONE";
        elsif cancelCount >= MaxCancels then
            cancelOutcome := "skipped";
            targetId := 0;
            cancelObsVersion := 0;
            cancelObsStatus := "NONE";
        elsif version = cancelObsVersion /\ reservations[targetId].status = "CONFIRMED" then
            reservedCount := reservedCount - 1;
            version := version + 1;
            cancelCount := cancelCount + 1;
            reservations[targetId].status := "CANCELLED";
            cancelOutcome := "cancelled";
            targetId := 0;
            cancelObsVersion := 0;
            cancelObsStatus := "NONE";
        else
            cancelObsVersion := version;
            cancelObsStatus := reservations[targetId].status;
            goto CancelCas;
        end if;
end process;

end algorithm; *)
\* ↓ ここから下は pcal.trans による自動生成ブロック (手編集せず PlusCal 側を修正する)
\* BEGIN TRANSLATION
VARIABLES pc, reservedCount, version, reservations, waitQueue, overtaken, 
          activeCommits, cancelCount, sharedCancelTarget, observedCount, 
          observedVersion, outcome, targetId, cancelObsVersion, 
          cancelObsStatus, cancelOutcome

vars == << pc, reservedCount, version, reservations, waitQueue, overtaken, 
           activeCommits, cancelCount, sharedCancelTarget, observedCount, 
           observedVersion, outcome, targetId, cancelObsVersion, 
           cancelObsStatus, cancelOutcome >>

ProcSet == (Workers) \cup (Cancelers)

Init == (* Global variables *)
        /\ reservedCount = 0
        /\ version = 0
        /\ reservations = << >>
        /\ waitQueue = << >>
        /\ overtaken = [w \in Workers |-> 0]
        /\ activeCommits = 0
        /\ cancelCount = 0
        /\ sharedCancelTarget = 0
        (* Process worker *)
        /\ observedCount = [self \in Workers |-> 0]
        /\ observedVersion = [self \in Workers |-> 0]
        /\ outcome = [self \in Workers |-> "pending"]
        (* Process canceler *)
        /\ targetId = [self \in Cancelers |-> 0]
        /\ cancelObsVersion = [self \in Cancelers |-> 0]
        /\ cancelObsStatus = [self \in Cancelers |-> "NONE"]
        /\ cancelOutcome = [self \in Cancelers |-> "pending"]
        /\ pc = [self \in ProcSet |-> CASE self \in Workers -> "Enqueue"
                                        [] self \in Cancelers -> "CancelPickAndRead"]

Enqueue(self) == /\ pc[self] = "Enqueue"
                 /\ waitQueue' = Append(waitQueue, self)
                 /\ pc' = [pc EXCEPT ![self] = "AdmitAndRead"]
                 /\ UNCHANGED << reservedCount, version, reservations, 
                                 overtaken, activeCommits, cancelCount, 
                                 sharedCancelTarget, observedCount, 
                                 observedVersion, outcome, targetId, 
                                 cancelObsVersion, cancelObsStatus, 
                                 cancelOutcome >>

AdmitAndRead(self) == /\ pc[self] = "AdmitAndRead"
                      /\   activeCommits < MaxConcurrentCommits
                         /\ Len(waitQueue) > 0
                         /\ waitQueue[NextEligibleIndex(waitQueue, overtaken)] = self
                      /\ LET idx == NextEligibleIndex(waitQueue, overtaken) IN
                           /\ overtaken' = UpdateOvertaken(waitQueue, idx, overtaken)
                           /\ waitQueue' = RemoveAt(waitQueue, idx)
                      /\ activeCommits' = activeCommits + 1
                      /\ observedCount' = [observedCount EXCEPT ![self] = reservedCount]
                      /\ observedVersion' = [observedVersion EXCEPT ![self] = version]
                      /\ pc' = [pc EXCEPT ![self] = "CasCommit"]
                      /\ UNCHANGED << reservedCount, version, reservations, 
                                      cancelCount, sharedCancelTarget, outcome, 
                                      targetId, cancelObsVersion, 
                                      cancelObsStatus, cancelOutcome >>

CasCommit(self) == /\ pc[self] = "CasCommit"
                   /\ activeCommits' = activeCommits - 1
                   /\ IF GuestBooked(reservations, WorkerGuest[self])
                         THEN /\ outcome' = [outcome EXCEPT ![self] = "duplicate"]
                              /\ observedCount' = [observedCount EXCEPT ![self] = 0]
                              /\ observedVersion' = [observedVersion EXCEPT ![self] = 0]
                              /\ pc' = [pc EXCEPT ![self] = "Done"]
                              /\ UNCHANGED << reservedCount, version, 
                                              reservations, waitQueue >>
                         ELSE /\ IF version # observedVersion[self]
                                    THEN /\ waitQueue' = <<self>> \o waitQueue
                                         /\ observedCount' = [observedCount EXCEPT ![self] = 0]
                                         /\ observedVersion' = [observedVersion EXCEPT ![self] = 0]
                                         /\ pc' = [pc EXCEPT ![self] = "AdmitAndRead"]
                                         /\ UNCHANGED << reservedCount, 
                                                         version, reservations, 
                                                         outcome >>
                                    ELSE /\ IF observedCount[self] >= TierLimit(self)
                                               THEN /\ outcome' = [outcome EXCEPT ![self] = "full"]
                                                    /\ observedCount' = [observedCount EXCEPT ![self] = 0]
                                                    /\ observedVersion' = [observedVersion EXCEPT ![self] = 0]
                                                    /\ UNCHANGED << reservedCount, 
                                                                    version, 
                                                                    reservations >>
                                               ELSE /\ reservedCount' = reservedCount + 1
                                                    /\ version' = version + 1
                                                    /\ reservations' =                 Append(
                                                                           reservations,
                                                                           [id |-> Len(reservations) + 1,
                                                                            worker |-> self,
                                                                            guest |-> WorkerGuest[self],
                                                                            tier |-> WorkerTier[self],
                                                                            status |-> "CONFIRMED"]
                                                                       )
                                                    /\ outcome' = [outcome EXCEPT ![self] = "confirmed"]
                                                    /\ observedCount' = [observedCount EXCEPT ![self] = 0]
                                                    /\ observedVersion' = [observedVersion EXCEPT ![self] = 0]
                                         /\ pc' = [pc EXCEPT ![self] = "Done"]
                                         /\ UNCHANGED waitQueue
                   /\ UNCHANGED << overtaken, cancelCount, sharedCancelTarget, 
                                   targetId, cancelObsVersion, cancelObsStatus, 
                                   cancelOutcome >>

worker(self) == Enqueue(self) \/ AdmitAndRead(self) \/ CasCommit(self)

CancelPickAndRead(self) == /\ pc[self] = "CancelPickAndRead"
                           /\ IF self = "c1"
                                 THEN /\ Len(reservations) > 0 \/ (\A w \in Workers : pc[w] = "Done")
                                      /\ \E tid \in (IF Len(reservations) <= 1 THEN 0..Len(reservations) ELSE {1, Len(reservations)}):
                                           IF tid = 0
                                              THEN /\ cancelOutcome' = [cancelOutcome EXCEPT ![self] = "not_found"]
                                                   /\ targetId' = [targetId EXCEPT ![self] = 0]
                                                   /\ cancelObsVersion' = [cancelObsVersion EXCEPT ![self] = 0]
                                                   /\ cancelObsStatus' = [cancelObsStatus EXCEPT ![self] = "NONE"]
                                                   /\ pc' = [pc EXCEPT ![self] = "Done"]
                                                   /\ UNCHANGED sharedCancelTarget
                                              ELSE /\ targetId' = [targetId EXCEPT ![self] = tid]
                                                   /\ sharedCancelTarget' = tid
                                                   /\ cancelObsVersion' = [cancelObsVersion EXCEPT ![self] = version]
                                                   /\ cancelObsStatus' = [cancelObsStatus EXCEPT ![self] = reservations[tid].status]
                                                   /\ pc' = [pc EXCEPT ![self] = "CancelCas"]
                                                   /\ UNCHANGED cancelOutcome
                                 ELSE /\ sharedCancelTarget > 0 \/ pc["c1"] = "Done"
                                      /\ IF sharedCancelTarget > 0
                                            THEN /\ targetId' = [targetId EXCEPT ![self] = sharedCancelTarget]
                                                 /\ cancelObsVersion' = [cancelObsVersion EXCEPT ![self] = version]
                                                 /\ cancelObsStatus' = [cancelObsStatus EXCEPT ![self] = reservations[sharedCancelTarget].status]
                                                 /\ pc' = [pc EXCEPT ![self] = "CancelCas"]
                                                 /\ UNCHANGED cancelOutcome
                                            ELSE /\ IF Len(reservations) > 0
                                                       THEN /\ targetId' = [targetId EXCEPT ![self] = 1]
                                                            /\ cancelObsVersion' = [cancelObsVersion EXCEPT ![self] = version]
                                                            /\ cancelObsStatus' = [cancelObsStatus EXCEPT ![self] = reservations[1].status]
                                                            /\ pc' = [pc EXCEPT ![self] = "CancelCas"]
                                                            /\ UNCHANGED cancelOutcome
                                                       ELSE /\ cancelOutcome' = [cancelOutcome EXCEPT ![self] = "not_found"]
                                                            /\ targetId' = [targetId EXCEPT ![self] = 0]
                                                            /\ cancelObsVersion' = [cancelObsVersion EXCEPT ![self] = 0]
                                                            /\ cancelObsStatus' = [cancelObsStatus EXCEPT ![self] = "NONE"]
                                                            /\ pc' = [pc EXCEPT ![self] = "Done"]
                                      /\ UNCHANGED sharedCancelTarget
                           /\ UNCHANGED << reservedCount, version, 
                                           reservations, waitQueue, overtaken, 
                                           activeCommits, cancelCount, 
                                           observedCount, observedVersion, 
                                           outcome >>

CancelCas(self) == /\ pc[self] = "CancelCas"
                   /\ IF targetId[self] = 0 \/ targetId[self] > Len(reservations)
                         THEN /\ cancelOutcome' = [cancelOutcome EXCEPT ![self] = "not_found"]
                              /\ targetId' = [targetId EXCEPT ![self] = 0]
                              /\ cancelObsVersion' = [cancelObsVersion EXCEPT ![self] = 0]
                              /\ cancelObsStatus' = [cancelObsStatus EXCEPT ![self] = "NONE"]
                              /\ pc' = [pc EXCEPT ![self] = "Done"]
                              /\ UNCHANGED << reservedCount, version, 
                                              reservations, cancelCount >>
                         ELSE /\ IF cancelObsStatus[self] = "CANCELLED"
                                    THEN /\ cancelOutcome' = [cancelOutcome EXCEPT ![self] = "already_cancelled"]
                                         /\ targetId' = [targetId EXCEPT ![self] = 0]
                                         /\ cancelObsVersion' = [cancelObsVersion EXCEPT ![self] = 0]
                                         /\ cancelObsStatus' = [cancelObsStatus EXCEPT ![self] = "NONE"]
                                         /\ pc' = [pc EXCEPT ![self] = "Done"]
                                         /\ UNCHANGED << reservedCount, 
                                                         version, reservations, 
                                                         cancelCount >>
                                    ELSE /\ IF cancelCount >= MaxCancels
                                               THEN /\ cancelOutcome' = [cancelOutcome EXCEPT ![self] = "skipped"]
                                                    /\ targetId' = [targetId EXCEPT ![self] = 0]
                                                    /\ cancelObsVersion' = [cancelObsVersion EXCEPT ![self] = 0]
                                                    /\ cancelObsStatus' = [cancelObsStatus EXCEPT ![self] = "NONE"]
                                                    /\ pc' = [pc EXCEPT ![self] = "Done"]
                                                    /\ UNCHANGED << reservedCount, 
                                                                    version, 
                                                                    reservations, 
                                                                    cancelCount >>
                                               ELSE /\ IF version = cancelObsVersion[self] /\ reservations[targetId[self]].status = "CONFIRMED"
                                                          THEN /\ reservedCount' = reservedCount - 1
                                                               /\ version' = version + 1
                                                               /\ cancelCount' = cancelCount + 1
                                                               /\ reservations' = [reservations EXCEPT ![targetId[self]].status = "CANCELLED"]
                                                               /\ cancelOutcome' = [cancelOutcome EXCEPT ![self] = "cancelled"]
                                                               /\ targetId' = [targetId EXCEPT ![self] = 0]
                                                               /\ cancelObsVersion' = [cancelObsVersion EXCEPT ![self] = 0]
                                                               /\ cancelObsStatus' = [cancelObsStatus EXCEPT ![self] = "NONE"]
                                                               /\ pc' = [pc EXCEPT ![self] = "Done"]
                                                          ELSE /\ cancelObsVersion' = [cancelObsVersion EXCEPT ![self] = version]
                                                               /\ cancelObsStatus' = [cancelObsStatus EXCEPT ![self] = reservations[targetId[self]].status]
                                                               /\ pc' = [pc EXCEPT ![self] = "CancelCas"]
                                                               /\ UNCHANGED << reservedCount, 
                                                                               version, 
                                                                               reservations, 
                                                                               cancelCount, 
                                                                               targetId, 
                                                                               cancelOutcome >>
                   /\ UNCHANGED << waitQueue, overtaken, activeCommits, 
                                   sharedCancelTarget, observedCount, 
                                   observedVersion, outcome >>

canceler(self) == CancelPickAndRead(self) \/ CancelCas(self)

(* Allow infinite stuttering to prevent deadlock on termination. *)
Terminating == /\ \A self \in ProcSet: pc[self] = "Done"
               /\ UNCHANGED vars

Next == (\E self \in Workers: worker(self))
           \/ (\E self \in Cancelers: canceler(self))
           \/ Terminating

Spec == /\ Init /\ [][Next]_vars
        /\ WF_vars(Next)

Termination == <>(\A self \in ProcSet: pc[self] = "Done")

\* END TRANSLATION

\* 型不変条件:
\* 安全性や追い越し上限の違反を TypeOK が先にマスクしないよう、
\* reservedCount は Cardinality(Workers) まで、version は確定+キャンセル総数まで許容する。
TypeOK ==
    /\ reservedCount \in 0..Cardinality(Workers)
    /\ version \in 0..(Cardinality(Workers) + Cardinality(Cancelers))
    /\ observedCount \in [Workers -> 0..Cardinality(Workers)]
    /\ observedVersion \in [Workers -> 0..(Cardinality(Workers) + Cardinality(Cancelers))]
    /\ outcome \in [Workers -> Outcomes]
    /\ targetId \in [Cancelers -> 0..Cardinality(Workers)]
    /\ cancelObsVersion \in [Cancelers -> 0..(Cardinality(Workers) + Cardinality(Cancelers))]
    /\ cancelObsStatus \in [Cancelers -> (ReservationStatuses \cup {"NONE"})]
    /\ cancelOutcome \in [Cancelers -> CancelOutcomes]
    /\ Len(reservations) <= Cardinality(Workers)
    /\ \A i \in 1..Len(reservations) : reservations[i] \in ReservationRecord
    /\ Len(waitQueue) <= Cardinality(Workers)
    /\ \A i \in 1..Len(waitQueue) : waitQueue[i] \in Workers
    /\ overtaken \in [Workers -> 0..(MaxOvertakes + 1)]
    /\ activeCommits \in 0..MaxConcurrentCommits
    /\ cancelCount \in 0..MaxCancels
    /\ sharedCancelTarget \in 0..Cardinality(Workers)

\* 安全性不変条件 1 (合計上限の遵守):
\* どの瞬間も有効予約数が Capacity + OverbookingLimit を超えないこと。
WithinAllowedLimit ==
    /\ reservedCount <= MaxAllowed
    /\ Len(ActiveReservations(reservations)) <= MaxAllowed

\* 安全性不変条件 2 (予備枠は PREMIUM 専用):
\* 有効予約 (ID 順) の Capacity 件を超えた位置 (予備枠) に入る予約はすべて PREMIUM であること。
BufferReservedForPremium ==
    LET active == ActiveReservations(reservations) IN
    \A i \in 1..Len(active) :
        i > Capacity => active[i].tier = "PREMIUM"

\* 安全性不変条件 3 (同一人物の同時重複予約禁止):
\* 有効 (CONFIRMED) な予約の中に同じ guestName が 2 件以上存在しないこと (キャンセル後の再予約は許可)。
NoDuplicateGuest ==
    LET active == ActiveReservations(reservations) IN
    \A i, j \in 1..Len(active) :
        i # j => active[i].guest # active[j].guest

\* 公平性不変条件 (追い越し回数の上界):
\* どのワーカーも MaxOvertakes 回を超えて後続の PREMIUM に追い越されないこと。
BoundedOvertakes ==
    \A w \in Workers : overtaken[w] <= MaxOvertakes

\* 安全性不変条件 4 (件数・版番号の整合性):
\* キャンセルにより reservedCount は単調増加ではなくなるため、
\* reservedCount は「有効予約数」と一致し、version は「確定数 + キャンセル数」と一致することを検証する。
ReservedCountAndVersionConsistent ==
    /\ Len(ActiveReservations(reservations)) = reservedCount
    /\ version = Len(reservations) + Len(CancelledReservations(reservations))

\* 遷移性質 1 (満席判定の妥当性):
\* "full" で拒否したまさにその瞬間に、reservedCount が対象ワーカーのランク上限に達していたこと。
\* (後続のキャンセルで reservedCount が減った後も過去の結果として矛盾しないよう遷移で検証する)
FullRejectedOnlyWhenLimitReached ==
    [][\A w \in Workers :
        (outcome[w] # "full" /\ outcome'[w] = "full") => reservedCount >= TierLimit(w)]_vars

\* 遷移性質 2 (重複判定の妥当性):
\* "duplicate" で拒否したまさにその瞬間に、同一人物の有効予約が実際に存在したこと。
DuplicateRejectedOnlyWhenBooked ==
    [][\A w \in Workers :
        (outcome[w] # "duplicate" /\ outcome'[w] = "duplicate") => GuestBooked(reservations, WorkerGuest[w])]_vars

\* 遷移性質 3 (キャンセル時の減算・版番号整合性):
\* キャンセル確定のたびに reservedCount がちょうど 1 減り、version がちょうど 1 増えること。
CancelDecrementsCountAndAdvancesVersion ==
    [][\A c \in Cancelers :
        (cancelOutcome[c] # "cancelled" /\ cancelOutcome'[c] = "cancelled")
            => (reservedCount' = reservedCount - 1 /\ version' = version + 1)]_vars

=============================================================================
