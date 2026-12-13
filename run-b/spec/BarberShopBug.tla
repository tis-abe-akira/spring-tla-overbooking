---------------------------- MODULE BarberShopBug ----------------------------
(***************************************************************************)
(* BUG MODEL. Same as BarberShop.tla except that the barber's "is the     *)
(* queue empty?" check and "go to sleep" are two lock holds (labels Check  *)
(* and Sleep), with no guard in between. A customer can sit down in the   *)
(* gap, see the barber still awake and not wake him: lost wake-up.        *)
(* TLC must report NoSleepingWithWaiters (exit 12).                       *)
(*                                                                         *)
(* Sleeping barber (居眠り床屋), from spec/README.md.                       *)
(*                                                                         *)
(* Every label is one hold of the single lock in                           *)
(* src/main/java/barbershop/BarberShop.java (see .agents/formal-binding.md *)
(* and the label map in spec/LEDGER.md). An `await` at the start of a      *)
(* label is the Condition.await loop that opens that hold.                 *)
(***************************************************************************)
EXTENDS Naturals, Sequences, FiniteSets

CONSTANTS N,       \* number of customers (model bound only)
          Chairs   \* waiting-room chairs

ASSUME N \in Nat /\ Chairs \in Nat /\ Chairs >= 1

Customers == 1..N
BarberId  == 0
NoOne     == 0
CState    == {"outside", "waiting", "inChair", "done", "left"}

(* --algorithm BarberShopBug
variables
    queue  = <<>>,                          \* waiting customers, in seating order
    barber = "asleep",
    chair  = NoOne,                         \* customer in the cutting chair
    cstate = [c \in Customers |-> "outside"],
    seated = <<>>,                          \* history: order customers sat down
    called = <<>>;                          \* history: order the barber called them

define
    \* ---- pure decision operators (implemented in ShopRules.java) ----
    HasRoom(q, chairs) == Len(q) < chairs
    MustWake(b)        == b = "asleep"
    ShouldSleep(q)     == q = <<>>
    NextCustomer(q)    == Head(q)
    Without(q, c)      == SelectSeq(q, LAMBDA x : x # c)

    \* ---- invariants ----
    TypeOK ==
        /\ queue \in Seq(Customers)
        /\ barber \in {"asleep", "awake"}
        /\ chair \in Customers \cup {NoOne}
        /\ cstate \in [Customers -> CState]
        /\ seated \in Seq(Customers)
        /\ called \in Seq(Customers)

    \* Rule 1: waiting customers never exceed the waiting-room chairs.
    QueueBounded == Len(queue) <= Chairs

    \* Rule 2: no forgotten wake-up.
    NoSleepingWithWaiters == barber = "asleep" => queue = <<>>

    \* Rule 3: first come, first served (called ++ still waiting = seated order).
    FifoOrder == called \o queue = seated

    \* Rule 3: at most one customer in the cutting chair.
    AtMostOneInChair == Cardinality({c \in Customers : cstate[c] = "inChair"}) <= 1

    \* Bookkeeping consistency between the per-customer view and the shop view.
    WaitingMatchesQueue ==
        \A c \in Customers :
            (cstate[c] = "waiting") <=> (\E i \in 1..Len(queue) : queue[i] = c)
    ChairMatches == \A c \in Customers : (cstate[c] = "inChair") <=> (chair = c)

    \* ---- temporal property ----
    \* Rule 5: a customer who sat down is eventually done.
    SeatedAreServed ==
        \A c \in Customers : (cstate[c] = "waiting") ~> (cstate[c] = "done")
end define;

fair process Barber = BarberId
begin
Check:
    await barber # "asleep";
    if ShouldSleep(queue) then
        goto Sleep;     \* BUG: the decision and the write are two lock holds
    else
        with c = NextCustomer(queue) do
            queue  := Without(queue, c);
            chair  := c;
            cstate[c] := "inChair";
            called := Append(called, c);
        end with;
    end if;
Cut:
    cstate[chair] := "done";
    chair := NoOne;
    goto Check;
Sleep:
    barber := "asleep";
    goto Check;
end process;

process Customer \in Customers
begin
Enter:
    if HasRoom(queue, Chairs) then
        queue  := Append(queue, self);
        seated := Append(seated, self);
        cstate[self] := "waiting";
        if MustWake(barber) then
            barber := "awake";
        end if;
    else
        cstate[self] := "left";
        goto Done;
    end if;
Leave:
    await cstate[self] = "done";
end process;

end algorithm; *)
\* BEGIN TRANSLATION (chksum(pcal) = "3c293f6b" /\ chksum(tla) = "9a7bf5c")
VARIABLES pc, queue, barber, chair, cstate, seated, called

(* define statement *)
HasRoom(q, chairs) == Len(q) < chairs
MustWake(b)        == b = "asleep"
ShouldSleep(q)     == q = <<>>
NextCustomer(q)    == Head(q)
Without(q, c)      == SelectSeq(q, LAMBDA x : x # c)


TypeOK ==
    /\ queue \in Seq(Customers)
    /\ barber \in {"asleep", "awake"}
    /\ chair \in Customers \cup {NoOne}
    /\ cstate \in [Customers -> CState]
    /\ seated \in Seq(Customers)
    /\ called \in Seq(Customers)


QueueBounded == Len(queue) <= Chairs


NoSleepingWithWaiters == barber = "asleep" => queue = <<>>


FifoOrder == called \o queue = seated


AtMostOneInChair == Cardinality({c \in Customers : cstate[c] = "inChair"}) <= 1


WaitingMatchesQueue ==
    \A c \in Customers :
        (cstate[c] = "waiting") <=> (\E i \in 1..Len(queue) : queue[i] = c)
ChairMatches == \A c \in Customers : (cstate[c] = "inChair") <=> (chair = c)



SeatedAreServed ==
    \A c \in Customers : (cstate[c] = "waiting") ~> (cstate[c] = "done")


vars == << pc, queue, barber, chair, cstate, seated, called >>

ProcSet == {BarberId} \cup (Customers)

Init == (* Global variables *)
        /\ queue = <<>>
        /\ barber = "asleep"
        /\ chair = NoOne
        /\ cstate = [c \in Customers |-> "outside"]
        /\ seated = <<>>
        /\ called = <<>>
        /\ pc = [self \in ProcSet |-> CASE self = BarberId -> "Check"
                                        [] self \in Customers -> "Enter"]

Check == /\ pc[BarberId] = "Check"
         /\ barber # "asleep"
         /\ IF ShouldSleep(queue)
               THEN /\ pc' = [pc EXCEPT ![BarberId] = "Sleep"]
                    /\ UNCHANGED << queue, chair, cstate, called >>
               ELSE /\ LET c == NextCustomer(queue) IN
                         /\ queue' = Without(queue, c)
                         /\ chair' = c
                         /\ cstate' = [cstate EXCEPT ![c] = "inChair"]
                         /\ called' = Append(called, c)
                    /\ pc' = [pc EXCEPT ![BarberId] = "Cut"]
         /\ UNCHANGED << barber, seated >>

Cut == /\ pc[BarberId] = "Cut"
       /\ cstate' = [cstate EXCEPT ![chair] = "done"]
       /\ chair' = NoOne
       /\ pc' = [pc EXCEPT ![BarberId] = "Check"]
       /\ UNCHANGED << queue, barber, seated, called >>

Sleep == /\ pc[BarberId] = "Sleep"
         /\ barber' = "asleep"
         /\ pc' = [pc EXCEPT ![BarberId] = "Check"]
         /\ UNCHANGED << queue, chair, cstate, seated, called >>

Barber == Check \/ Cut \/ Sleep

Enter(self) == /\ pc[self] = "Enter"
               /\ IF HasRoom(queue, Chairs)
                     THEN /\ queue' = Append(queue, self)
                          /\ seated' = Append(seated, self)
                          /\ cstate' = [cstate EXCEPT ![self] = "waiting"]
                          /\ IF MustWake(barber)
                                THEN /\ barber' = "awake"
                                ELSE /\ TRUE
                                     /\ UNCHANGED barber
                          /\ pc' = [pc EXCEPT ![self] = "Leave"]
                     ELSE /\ cstate' = [cstate EXCEPT ![self] = "left"]
                          /\ pc' = [pc EXCEPT ![self] = "Done"]
                          /\ UNCHANGED << queue, barber, seated >>
               /\ UNCHANGED << chair, called >>

Leave(self) == /\ pc[self] = "Leave"
               /\ cstate[self] = "done"
               /\ pc' = [pc EXCEPT ![self] = "Done"]
               /\ UNCHANGED << queue, barber, chair, cstate, seated, called >>

Customer(self) == Enter(self) \/ Leave(self)

(* Allow infinite stuttering to prevent deadlock on termination. *)
Terminating == /\ \A self \in ProcSet: pc[self] = "Done"
               /\ UNCHANGED vars

Next == Barber
           \/ (\E self \in Customers: Customer(self))
           \/ Terminating

Spec == /\ Init /\ [][Next]_vars
        /\ WF_vars(Barber)

Termination == <>(\A self \in ProcSet: pc[self] = "Done")

\* END TRANSLATION 
=============================================================================
