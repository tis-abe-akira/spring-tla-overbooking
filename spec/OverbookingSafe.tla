-------------------------- MODULE OverbookingSafe --------------------------
\* オーバーブッキング防止ポリシーの「ガードあり (楽観ロック / CAS)」モデル。
\* 読み取り時に取得した version を更新時の条件 (version = observedVersion) に含めることで、
\* OverbookingSafe.cfg で定めた有限範囲 (定員・許容枠・ワーカー数) における全状態探索で
\* 許容上限の超過が起きないことを検証する。
\*
\* 補足: 単一カウンタだけなら SQL の条件付き UPDATE (WHERE reserved_count < ?) でも保護でき、
\* 競合リトライも不要になる。本モデルでは複数カラム更新にも応用できる楽観ロック (version CAS) を
\* 意図的に採用し、backend-guarded の実装と 1 対 1 に対応させている。

\* Naturals: 自然数演算、FiniteSets: 有限集合の要素数 (Cardinality)
EXTENDS Naturals, FiniteSets

\* モデル検査時のパラメータ。具体的な値は OverbookingSafe.cfg で与える。
\* Capacity と OverbookingLimit は events テーブルの 2 カラムに対応させるため分けている。
CONSTANTS Capacity, OverbookingLimit, Workers

\* 予約を許可する上限 (定員 + 許容オーバーブッキング枠)
MaxAllowed == Capacity + OverbookingLimit

\* 各ワーカーの最終状態 ("confirmed": 確定, "conflict": 楽観ロック競合/409, "full": 満席)
Outcomes == {"pending", "confirmed", "conflict", "full"}

\* 定数の前提条件:
\* 満席 (full) や競合 (conflict) の分岐に確実に到達させるため、ワーカー数は MaxAllowed より多くする。
ASSUME
    /\ Capacity \in Nat
    /\ OverbookingLimit \in Nat
    /\ IsFiniteSet(Workers)
    /\ Cardinality(Workers) > MaxAllowed

\* 以下は PlusCal による並行アルゴリズム記述。
(*--algorithm OverbookingSafe
variables
    \* DB の events.reserved_count に相当する共有状態
    reservedCount = 0,
    \* DB の events.version に相当する楽観ロック用バージョン番号
    version = 0;

\* Workers の各要素が 1 つの並行リクエストとして非決定的にインターリーブ実行される
process worker \in Workers
variables
    \* 読み取り時点の予約数とバージョン番号 (プロセス固有のローカル変数)
    observedCount = 0,
    observedVersion = 0,
    \* このリクエストの処理結果 (競合時は 409 を返して終了し、再試行はクライアント責務とする)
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
            outcome := "confirmed";
        else
            outcome := "conflict";
        end if;
end process;

end algorithm; *)
\* ↓ ここから下は pcal.trans による自動生成ブロック (手編集せず PlusCal 側を修正する)
\* BEGIN TRANSLATION
VARIABLES pc, reservedCount, version, observedCount, observedVersion, outcome

vars == << pc, reservedCount, version, observedCount, observedVersion, 
           outcome >>

ProcSet == (Workers)

Init == (* Global variables *)
        /\ reservedCount = 0
        /\ version = 0
        (* Process worker *)
        /\ observedCount = [self \in Workers |-> 0]
        /\ observedVersion = [self \in Workers |-> 0]
        /\ outcome = [self \in Workers |-> "pending"]
        /\ pc = [self \in ProcSet |-> "ReadEvent"]

ReadEvent(self) == /\ pc[self] = "ReadEvent"
                   /\ observedCount' = [observedCount EXCEPT ![self] = reservedCount]
                   /\ observedVersion' = [observedVersion EXCEPT ![self] = version]
                   /\ pc' = [pc EXCEPT ![self] = "CheckAndCommit"]
                   /\ UNCHANGED << reservedCount, version, outcome >>

CheckAndCommit(self) == /\ pc[self] = "CheckAndCommit"
                        /\ IF observedCount[self] >= MaxAllowed
                              THEN /\ outcome' = [outcome EXCEPT ![self] = "full"]
                                   /\ UNCHANGED << reservedCount, version >>
                              ELSE /\ IF version = observedVersion[self]
                                         THEN /\ reservedCount' = reservedCount + 1
                                              /\ version' = version + 1
                                              /\ outcome' = [outcome EXCEPT ![self] = "confirmed"]
                                         ELSE /\ outcome' = [outcome EXCEPT ![self] = "conflict"]
                                              /\ UNCHANGED << reservedCount, 
                                                              version >>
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

\* 型不変条件: 安全性 (WithinAllowedLimit) を先取りしないよう、上限は Cardinality(Workers) に揃える。
\* これにより、バグ混入時に TypeOK ではなく WithinAllowedLimit が直接失敗する。
TypeOK ==
    /\ reservedCount \in 0..Cardinality(Workers)
    /\ version \in 0..Cardinality(Workers)
    /\ observedCount \in [Workers -> 0..Cardinality(Workers)]
    /\ observedVersion \in [Workers -> 0..Cardinality(Workers)]
    /\ outcome \in [Workers -> Outcomes]

\* 安全性不変条件 (許容上限の遵守): どの瞬間も予約数が Capacity + OverbookingLimit を超えないこと。
WithinAllowedLimit ==
    reservedCount <= MaxAllowed

\* 帰納的補題 (バージョン同期): 予約確定ごとに version と reservedCount が揃って +1 されること。
\* version のインクリメント漏れがあると、この補題と WithinAllowedLimit の両方が破れる。
VersionMatchesReservedCount ==
    version = reservedCount

\* 競合の妥当性: "conflict" で拒否されたなら、自分が読んだ後に他の誰かが予約を 1 件以上進めていること。
\* 理由なく 409 を返す退行実装を弾くための不変条件。
ConflictImpliesProgress ==
    \A w \in Workers : outcome[w] = "conflict" => reservedCount > observedCount[w]

\* 満席判定の妥当性: "full" で拒否されたなら、実際に予約数が許容上限に達していること。
FullImpliesCapacityReached ==
    \A w \in Workers : outcome[w] = "full" => reservedCount >= MaxAllowed

=============================================================================
