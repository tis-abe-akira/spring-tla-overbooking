---------------------------- MODULE BarbershopBug ----------------------------
(***************************************************************************)
(* BUG MODEL. Same as Barbershop except the barber's "nobody is waiting"  *)
(* check (Pick) and "go to sleep" (Sleep) are two lock holds, so a        *)
(* customer can sit down in between, see the barber still awake, and not  *)
(* wake him: the lost wake-up. TLC must report NoSleepWhileWaiting.       *)
(*                                                                         *)
(* Sleeping barber (spec/README.md).                                       *)
(*                                                                         *)
(* Every label is one hold of the single lock in                           *)
(* src/main/java/barbershop/BarberShop.java:                               *)
(*   Arrive  -- BarberShop.arrive: whole method body under the lock.       *)
(*   Leave   -- BarberShop.awaitHaircut: the hold that starts when         *)
(*              haircutDone.await() returns with this customer done.       *)
(*   Pick    -- BarberShop.pickNext: the hold that starts when lock() or   *)
(*              barberWake.await() returns with the barber awake, and      *)
(*              ends at return (customer called) or at barberWake.await()  *)
(*              (barber fell asleep).                                      *)
(*   Finish  -- BarberShop.finishHaircut: whole method body under the lock.*)
(* The haircut itself runs outside the lock, between Pick and Finish.      *)
(***************************************************************************)
EXTENDS Naturals, Sequences, FiniteSets

CONSTANTS Chairs,        \* waiting chairs
          NumCustomers   \* customers in one run; each arrives once

ASSUME Chairs \in Nat /\ NumCustomers \in Nat

Customers == 1..NumCustomers
BarberId  == 0
NoOne     == 0

(* --algorithm BarbershopBug
variables
    queue  = <<>>,                              \* waiting customers, oldest first
    barber = "asleep",                          \* "asleep" | "awake"
    chair  = NoOne,                             \* customer in the barber chair
    cust   = [c \in Customers |-> "outside"],   \* outside|waiting|cutting|done|left|balked
    seated = <<>>,                              \* ghost: order customers sat down
    called = <<>>;                              \* ghost: order the barber called them

define
    \* ---- pure operators (decisions) ----
    HasRoom(q, n)      == Len(q) < n
    MustWake(b)        == b = "asleep"
    ShouldSleep(q)     == q = <<>>
    NextCustomer(q)    == Head(q)
    RestAfterCall(q)   == Tail(q)
    IsPrefix(s, t)     == Len(s) <= Len(t) /\ SubSeq(t, 1, Len(s)) = s

    \* ---- invariants ----
    TypeOK ==
        /\ queue \in Seq(Customers)
        /\ barber \in {"asleep", "awake"}
        /\ chair \in Customers \cup {NoOne}
        /\ cust \in [Customers -> {"outside", "waiting", "cutting", "done", "left", "balked"}]

    \* Rule 1: waiting customers never exceed the waiting chairs.
    WaitingWithinCapacity == Len(queue) <= Chairs

    \* Rule 2: the barber never sleeps while someone waits (no lost wake-up).
    NoSleepWhileWaiting == barber = "asleep" => queue = <<>>

    \* Rule 3: customers are called in the order they sat down.
    FirstComeFirstServed == IsPrefix(called, seated)

    \* Rule 3: at most one customer is having a haircut.
    AtMostOneCutting == Cardinality({c \in Customers : cust[c] = "cutting"}) <= 1

    \* ---- temporal properties ----
    \* Rule 5: a seated customer eventually gets the haircut and leaves.
    SeatedEventuallyLeave ==
        \A c \in Customers : (cust[c] = "waiting") ~> (cust[c] = "left")

    \* Rule 4: an idle barber with nobody waiting eventually sleeps.
    IdleBarberSleeps ==
        (barber = "awake" /\ chair = NoOne /\ queue = <<>>)
            ~> (barber = "asleep" \/ queue # <<>>)
end define;

fair process customer \in Customers
begin
Arrive:
    if HasRoom(queue, Chairs) then
        queue := Append(queue, self) ||
        seated := Append(seated, self) ||
        cust[self] := "waiting";
        if MustWake(barber) then
            barber := "awake";
        end if;
    else
        cust[self] := "balked";
        goto Done;
    end if;
Leave:
    await cust[self] = "done";
    cust[self] := "left";
end process;

fair process barberProc = BarberId
begin
Pick:
    while TRUE do
        await barber = "awake";
        if ShouldSleep(queue) then
Sleep:
            barber := "asleep";
        else
            chair := NextCustomer(queue) ||
            queue := RestAfterCall(queue) ||
            called := Append(called, NextCustomer(queue)) ||
            cust[NextCustomer(queue)] := "cutting";
Finish:
            cust[chair] := "done" ||
            chair := NoOne;
        end if;
    end while;
end process;

end algorithm; *)
\* BEGIN TRANSLATION (chksum(pcal) = "759ee7fc" /\ chksum(tla) = "fc71e4bc")
VARIABLES pc, queue, barber, chair, cust, seated, called

(* define statement *)
HasRoom(q, n)      == Len(q) < n
MustWake(b)        == b = "asleep"
ShouldSleep(q)     == q = <<>>
NextCustomer(q)    == Head(q)
RestAfterCall(q)   == Tail(q)
IsPrefix(s, t)     == Len(s) <= Len(t) /\ SubSeq(t, 1, Len(s)) = s


TypeOK ==
    /\ queue \in Seq(Customers)
    /\ barber \in {"asleep", "awake"}
    /\ chair \in Customers \cup {NoOne}
    /\ cust \in [Customers -> {"outside", "waiting", "cutting", "done", "left", "balked"}]


WaitingWithinCapacity == Len(queue) <= Chairs


NoSleepWhileWaiting == barber = "asleep" => queue = <<>>


FirstComeFirstServed == IsPrefix(called, seated)


AtMostOneCutting == Cardinality({c \in Customers : cust[c] = "cutting"}) <= 1



SeatedEventuallyLeave ==
    \A c \in Customers : (cust[c] = "waiting") ~> (cust[c] = "left")


IdleBarberSleeps ==
    (barber = "awake" /\ chair = NoOne /\ queue = <<>>)
        ~> (barber = "asleep" \/ queue # <<>>)


vars == << pc, queue, barber, chair, cust, seated, called >>

ProcSet == (Customers) \cup {BarberId}

Init == (* Global variables *)
        /\ queue = <<>>
        /\ barber = "asleep"
        /\ chair = NoOne
        /\ cust = [c \in Customers |-> "outside"]
        /\ seated = <<>>
        /\ called = <<>>
        /\ pc = [self \in ProcSet |-> CASE self \in Customers -> "Arrive"
                                        [] self = BarberId -> "Pick"]

Arrive(self) == /\ pc[self] = "Arrive"
                /\ IF HasRoom(queue, Chairs)
                      THEN /\ /\ cust' = [cust EXCEPT ![self] = "waiting"]
                              /\ queue' = Append(queue, self)
                              /\ seated' = Append(seated, self)
                           /\ IF MustWake(barber)
                                 THEN /\ barber' = "awake"
                                 ELSE /\ TRUE
                                      /\ UNCHANGED barber
                           /\ pc' = [pc EXCEPT ![self] = "Leave"]
                      ELSE /\ cust' = [cust EXCEPT ![self] = "balked"]
                           /\ pc' = [pc EXCEPT ![self] = "Done"]
                           /\ UNCHANGED << queue, barber, seated >>
                /\ UNCHANGED << chair, called >>

Leave(self) == /\ pc[self] = "Leave"
               /\ cust[self] = "done"
               /\ cust' = [cust EXCEPT ![self] = "left"]
               /\ pc' = [pc EXCEPT ![self] = "Done"]
               /\ UNCHANGED << queue, barber, chair, seated, called >>

customer(self) == Arrive(self) \/ Leave(self)

Pick == /\ pc[BarberId] = "Pick"
        /\ barber = "awake"
        /\ IF ShouldSleep(queue)
              THEN /\ pc' = [pc EXCEPT ![BarberId] = "Sleep"]
                   /\ UNCHANGED << queue, chair, cust, called >>
              ELSE /\ /\ called' = Append(called, NextCustomer(queue))
                      /\ chair' = NextCustomer(queue)
                      /\ cust' = [cust EXCEPT ![NextCustomer(queue)] = "cutting"]
                      /\ queue' = RestAfterCall(queue)
                   /\ pc' = [pc EXCEPT ![BarberId] = "Finish"]
        /\ UNCHANGED << barber, seated >>

Sleep == /\ pc[BarberId] = "Sleep"
         /\ barber' = "asleep"
         /\ pc' = [pc EXCEPT ![BarberId] = "Pick"]
         /\ UNCHANGED << queue, chair, cust, seated, called >>

Finish == /\ pc[BarberId] = "Finish"
          /\ /\ chair' = NoOne
             /\ cust' = [cust EXCEPT ![chair] = "done"]
          /\ pc' = [pc EXCEPT ![BarberId] = "Pick"]
          /\ UNCHANGED << queue, barber, seated, called >>

barberProc == Pick \/ Sleep \/ Finish

(* Allow infinite stuttering to prevent deadlock on termination. *)
Terminating == /\ \A self \in ProcSet: pc[self] = "Done"
               /\ UNCHANGED vars

Next == barberProc
           \/ (\E self \in Customers: customer(self))
           \/ Terminating

Spec == /\ Init /\ [][Next]_vars
        /\ \A self \in Customers : WF_vars(customer(self))
        /\ WF_vars(barberProc)

Termination == <>(\A self \in ProcSet: pc[self] = "Done")

\* END TRANSLATION 
=============================================================================
