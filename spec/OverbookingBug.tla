--------------------------- MODULE OverbookingBug ---------------------------
\* オーバーブッキング防止ポリシーの「ガードなし (TOCTOU バグあり)」モデル。
\* 残数チェック (CheckCapacity) と予約確定 (CommitReservation) を別ステップに分けることで、
\* 並行リクエスト時に許容上限の超過 (WithinAllowedLimit 違反) が起きることを TLC で検出する。

\* Naturals: 自然数 (0, 1, 2, ...) と加減算・比較演算を使うための標準モジュール
\* FiniteSets: 有限集合の要素数 (Cardinality) や IsFiniteSet を使うための標準モジュール
EXTENDS Naturals, FiniteSets

\* モデル検査時のパラメータ。具体的な値は OverbookingBug.cfg で与える。
\* Capacity と OverbookingLimit は計算上は和 (MaxAllowed) として使うが、
\* events テーブルの capacity / overbooking_limit カラムとの対応を明示するため分けている。
CONSTANTS Capacity, OverbookingLimit, Workers

\* 予約を許可する上限 (定員 + 許容オーバーブッキング枠)
MaxAllowed == Capacity + OverbookingLimit

\* 定数の前提条件:
\* ワーカー数が MaxAllowed 以下だとバグが空振りして通ってしまうため、
\* Cardinality(Workers) > MaxAllowed を前提条件として構造で強制する。
ASSUME
    /\ Capacity \in Nat
    /\ OverbookingLimit \in Nat
    /\ IsFiniteSet(Workers)
    /\ Cardinality(Workers) > MaxAllowed

\* 以下は PlusCal による並行アルゴリズム記述。
\* pcal.trans により直下の TLA+ 仕様へ自動変換される。
(*--algorithm OverbookingBug
variables
    \* DB の events.reserved_count に相当する共有状態
    reservedCount = 0;

\* Workers の各要素が 1 つの並行リクエスト (スレッド) として非決定的にインターリーブ実行される
process worker \in Workers
variables
    \* このリクエストが読み取った時点の予約数 (プロセス固有のローカル変数)
    observedCount = 0;
begin
    \* ラベル 1 (Read): 現在の予約数を読み取る。
    \* PlusCal ではラベル単位が 1 つの原子ステップになるため、ここで他プロセスへ切り替わり得る。
    CheckCapacity:
        observedCount := reservedCount;

    \* ラベル 2 (Write): 先ほど読んだ値だけで上限未満かを判定して書き込む (TOCTOU)。
    \* 複数ワーカーが同じ古い observedCount を見たままここへ到達すると、上限を超えて予約が確定する。
    CommitReservation:
        if observedCount < MaxAllowed then
            reservedCount := reservedCount + 1;
        end if;
end process;

end algorithm; *)
\* ↓ ここから下は pcal.trans による自動生成ブロック (手編集せず PlusCal 側を修正する)
\* BEGIN TRANSLATION
VARIABLES pc, reservedCount, observedCount

vars == << pc, reservedCount, observedCount >>

ProcSet == (Workers)

Init == (* Global variables *)
        /\ reservedCount = 0
        (* Process worker *)
        /\ observedCount = [self \in Workers |-> 0]
        /\ pc = [self \in ProcSet |-> "CheckCapacity"]

CheckCapacity(self) == /\ pc[self] = "CheckCapacity"
                       /\ observedCount' = [observedCount EXCEPT ![self] = reservedCount]
                       /\ pc' = [pc EXCEPT ![self] = "CommitReservation"]
                       /\ UNCHANGED reservedCount

CommitReservation(self) == /\ pc[self] = "CommitReservation"
                           /\ IF observedCount[self] < MaxAllowed
                                 THEN /\ reservedCount' = reservedCount + 1
                                 ELSE /\ TRUE
                                      /\ UNCHANGED reservedCount
                           /\ pc' = [pc EXCEPT ![self] = "Done"]
                           /\ UNCHANGED observedCount

worker(self) == CheckCapacity(self) \/ CommitReservation(self)

(* Allow infinite stuttering to prevent deadlock on termination. *)
Terminating == /\ \A self \in ProcSet: pc[self] = "Done"
               /\ UNCHANGED vars

Next == (\E self \in Workers: worker(self))
           \/ Terminating

Spec == Init /\ [][Next]_vars

Termination == <>(\A self \in ProcSet: pc[self] = "Done")

\* END TRANSLATION

\* 型不変条件: 各変数が取り得る値域に収まっていること。
\* 上限超過時に TypeOK ではなく WithinAllowedLimit で検出するため、上限は Cardinality(Workers) にしている。
TypeOK ==
    /\ reservedCount \in 0..Cardinality(Workers)
    /\ observedCount \in [Workers -> 0..Cardinality(Workers)]

\* 安全性不変条件 (許容上限の遵守): どの瞬間も予約数が Capacity + OverbookingLimit を超えないこと。
\* 本モデルでは TOCTOU によりこの不変条件が破られ、TLC が反例トレースを出力する。
WithinAllowedLimit ==
    reservedCount <= MaxAllowed

=============================================================================
