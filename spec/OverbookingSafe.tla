-------------------------- MODULE OverbookingSafe --------------------------
\* オーバーブッキング防止ポリシーの「ガードあり (楽観ロック / CAS)」モデル。
\* 読み取り時に取得した version を更新時の条件 (version = observedVersion) に含めることで、
\* すべての並行実行順序において上限超過が起きないことを TLC の全状態探索で証明する。

\* Naturals: 自然数演算、FiniteSets: 有限集合の要素数 (Cardinality)
EXTENDS Naturals, FiniteSets

\* モデル検査時のパラメータ。具体的な値は OverbookingSafe.cfg で与える。
CONSTANTS Capacity, OverbookingLimit, Workers

\* 定数の前提条件
ASSUME Capacity \in Nat /\ OverbookingLimit \in Nat /\ IsFiniteSet(Workers)

\* 予約を許可する上限 (定員 + 許容オーバーブッキング枠)
MaxAllowed == Capacity + OverbookingLimit

\* 各ワーカーの最終状態 ("confirmed": 確定, "conflict": 楽観ロック競合/409, "full": 満席)
Outcomes == {"pending", "confirmed", "conflict", "full"}

\* 以下は PlusCal による並行アルゴリズム記述。
(*--algorithm OverbookingSafe
variables
    \* DB の events.reserved_count に相当する共有状態
    reservedCount = 0,
    \* DB の events.version に相当する楽観ロック用バージョン番号
    version = 0,
    \* DB の reservations テーブルに相当する予約済みワーカー集合
    reservations = {};

\* Workers の各要素が 1 つの並行リクエストとして非決定的にインターリーブ実行される
process worker \in Workers
variables
    \* 読み取り時点の予約数とバージョン番号 (プロセス固有のローカル変数)
    observedCount = 0,
    observedVersion = 0,
    \* このリクエストの処理結果
    outcome = "pending";
begin
    \* ラベル 1 (Read): 予約数とバージョンを同時に読み取る。
    \* この直後に別ワーカーが割り込んで更新する可能性がある。
    ReadEvent:
        observedCount := reservedCount;
        observedVersion := version;

    \* ラベル 2 (CAS Write): 1 トランザクション内の原子的更新 (WHERE id = ? AND version = ?) に対応。
    \* 既に満席なら "full"、バージョンが一致した場合のみ予約数とバージョンを +1 して確定する。
    \* 別ワーカーの更新でバージョンが進んでいれば更新せず "conflict" (HTTP 409) とする。
    CheckAndCommit:
        if observedCount >= MaxAllowed then
            outcome := "full";
        elsif version = observedVersion then
            reservedCount := reservedCount + 1;
            version := version + 1;
            reservations := reservations \cup {self};
            outcome := "confirmed";
        else
            outcome := "conflict";
        end if;
end process;

end algorithm; *)
\* ↓ ここから下は pcal.trans による自動生成ブロック (手編集せず PlusCal 側を修正する)
\* BEGIN TRANSLATION (chksum(pcal) = "3eb7f866" /\ chksum(tla) = "a33edec6")
VARIABLES pc, reservedCount, version, reservations, observedCount, 
          observedVersion, outcome

vars == << pc, reservedCount, version, reservations, observedCount, 
           observedVersion, outcome >>

ProcSet == (Workers)

Init == (* Global variables *)
        /\ reservedCount = 0
        /\ version = 0
        /\ reservations = {}
        (* Process worker *)
        /\ observedCount = [self \in Workers |-> 0]
        /\ observedVersion = [self \in Workers |-> 0]
        /\ outcome = [self \in Workers |-> "pending"]
        /\ pc = [self \in ProcSet |-> "ReadEvent"]

ReadEvent(self) == /\ pc[self] = "ReadEvent"
                   /\ observedCount' = [observedCount EXCEPT ![self] = reservedCount]
                   /\ observedVersion' = [observedVersion EXCEPT ![self] = version]
                   /\ pc' = [pc EXCEPT ![self] = "CheckAndCommit"]
                   /\ UNCHANGED << reservedCount, version, reservations, 
                                   outcome >>

CheckAndCommit(self) == /\ pc[self] = "CheckAndCommit"
                        /\ IF observedCount[self] >= MaxAllowed
                              THEN /\ outcome' = [outcome EXCEPT ![self] = "full"]
                                   /\ UNCHANGED << reservedCount, version, 
                                                   reservations >>
                              ELSE /\ IF version = observedVersion[self]
                                         THEN /\ reservedCount' = reservedCount + 1
                                              /\ version' = version + 1
                                              /\ reservations' = (reservations \cup {self})
                                              /\ outcome' = [outcome EXCEPT ![self] = "confirmed"]
                                         ELSE /\ outcome' = [outcome EXCEPT ![self] = "conflict"]
                                              /\ UNCHANGED << reservedCount, 
                                                              version, 
                                                              reservations >>
                        /\ pc' = [pc EXCEPT ![self] = "Done"]
                        /\ UNCHANGED << observedCount, observedVersion >>

worker(self) == ReadEvent(self) \/ CheckAndCommit(self)

(* Allow infinite stuttering to prevent deadlock on termination. *)
Terminating == /\ \A self \in ProcSet: pc[self] = "Done"
               /\ UNCHANGED vars

Next == (\E self \in Workers: worker(self))
           \/ Terminating

Spec == Init /\ [][Next]_vars

Termination == <>(\A self \in ProcSet: pc[self] = "Done")

\* END TRANSLATION 

\* 型不変条件: 予約数・バージョンともに上限 MaxAllowed を超えない値域に収まること。
TypeOK ==
    /\ reservedCount \in 0..MaxAllowed
    /\ version \in 0..MaxAllowed
    /\ reservations \in SUBSET Workers
    /\ observedCount \in [Workers -> 0..MaxAllowed]
    /\ observedVersion \in [Workers -> 0..MaxAllowed]
    /\ outcome \in [Workers -> Outcomes]

\* 不変条件 1 (定員超過防止): どの瞬間も予約数が上限を超えないこと。
NoOverbooking ==
    reservedCount <= MaxAllowed

\* 不変条件 2 (件数整合性): カウンタと実際の予約集合の件数が常に一致すること。
ReservationCountConsistent ==
    reservedCount = Cardinality(reservations)

\* 不変条件 3 (結果整合性): "confirmed" となったワーカー集合と予約集合が完全に一致すること。
ConfirmedMatchesReservations ==
    {w \in Workers : outcome[w] = "confirmed"} = reservations

\* 不変条件 4 (バージョン整合性): 予約確定ごとに 1 ずつ増えるため、version と reservedCount が一致すること。
VersionMatchesReservedCount ==
    version = reservedCount

=============================================================================
