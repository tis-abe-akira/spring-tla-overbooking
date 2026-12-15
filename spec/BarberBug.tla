---------------------------- MODULE BarberBug ----------------------------
(* Sleeping barber: one barber, Chairs waiting chairs.                    *)
(* BUG: the barber checks the queue in one lock hold and goes to sleep  *)
(* in another, so a customer arriving in between wakes nobody.          *)
EXTENDS Naturals, Sequences, FiniteSets, TLC

CONSTANTS Chairs, Customers

ASSUME Chairs \in Nat \ {0}

(* --algorithm BarberBug
variables
    queue = <<>>,
    barber = "awake",
    cust = [c \in Customers |-> "outside"],
    seated = <<>>,
    served = <<>>;

define
    ArrivalDecision(q) == IF Len(q) < Chairs THEN "sit" ELSE "leave"
    WakesBarber(b) == b = "sleeping"

    TypeOK ==
        /\ barber \in {"awake", "sleeping", "cutting"}
        /\ cust \in [Customers -> {"outside", "waiting", "cutting", "done", "left"}]
    QueueWithinChairs == Len(queue) <= Chairs
    NoSleepingWithWaiting == barber = "sleeping" => queue = <<>>
    AtMostOneCutting == Cardinality({c \in Customers : cust[c] = "cutting"}) <= 1
    ServedInSeatOrder == served = SubSeq(seated, 1, Len(served))

    EverySeatedFinishes == \A c \in Customers : cust[c] = "waiting" ~> cust[c] = "done"
end define;

fair process Customer \in Customers
begin
    Arrive:
        if ArrivalDecision(queue) = "sit" then
            queue := Append(queue, self);
            seated := Append(seated, self);
            cust[self] := "waiting";
            if WakesBarber(barber) then
                barber := "awake";
            end if;
        else
            cust[self] := "left";
        end if;
end process;

fair process Barber = "barber"
variables current = "none";
begin
    Check:
        if queue = <<>> then
            goto GoToSleep;
        else
            current := Head(queue);
            queue := Tail(queue);
            cust[current] := "cutting";
            served := Append(served, current);
            barber := "cutting";
            goto Finish;
        end if;
    GoToSleep:
        barber := "sleeping";
    Sleep:
        await barber = "awake";
        if queue = <<>> then
            barber := "sleeping";
            goto Sleep;
        else
            current := Head(queue);
            queue := Tail(queue);
            cust[current] := "cutting";
            served := Append(served, current);
            barber := "cutting";
        end if;
    Finish:
        cust[current] := "done";
        barber := "awake";
        goto Check;
end process;
end algorithm; *)
\* BEGIN TRANSLATION (chksum(pcal) = "4a4fa46b" /\ chksum(tla) = "57af6460")
VARIABLES pc, queue, barber, cust, seated, served

(* define statement *)
ArrivalDecision(q) == IF Len(q) < Chairs THEN "sit" ELSE "leave"
WakesBarber(b) == b = "sleeping"

TypeOK ==
    /\ barber \in {"awake", "sleeping", "cutting"}
    /\ cust \in [Customers -> {"outside", "waiting", "cutting", "done", "left"}]
QueueWithinChairs == Len(queue) <= Chairs
NoSleepingWithWaiting == barber = "sleeping" => queue = <<>>
AtMostOneCutting == Cardinality({c \in Customers : cust[c] = "cutting"}) <= 1
ServedInSeatOrder == served = SubSeq(seated, 1, Len(served))

EverySeatedFinishes == \A c \in Customers : cust[c] = "waiting" ~> cust[c] = "done"

VARIABLE current

vars == << pc, queue, barber, cust, seated, served, current >>

ProcSet == (Customers) \cup {"barber"}

Init == (* Global variables *)
        /\ queue = <<>>
        /\ barber = "awake"
        /\ cust = [c \in Customers |-> "outside"]
        /\ seated = <<>>
        /\ served = <<>>
        (* Process Barber *)
        /\ current = "none"
        /\ pc = [self \in ProcSet |-> CASE self \in Customers -> "Arrive"
                                        [] self = "barber" -> "Check"]

Arrive(self) == /\ pc[self] = "Arrive"
                /\ IF ArrivalDecision(queue) = "sit"
                      THEN /\ queue' = Append(queue, self)
                           /\ seated' = Append(seated, self)
                           /\ cust' = [cust EXCEPT ![self] = "waiting"]
                           /\ IF WakesBarber(barber)
                                 THEN /\ barber' = "awake"
                                 ELSE /\ TRUE
                                      /\ UNCHANGED barber
                      ELSE /\ cust' = [cust EXCEPT ![self] = "left"]
                           /\ UNCHANGED << queue, barber, seated >>
                /\ pc' = [pc EXCEPT ![self] = "Done"]
                /\ UNCHANGED << served, current >>

Customer(self) == Arrive(self)

Check == /\ pc["barber"] = "Check"
         /\ IF queue = <<>>
               THEN /\ pc' = [pc EXCEPT !["barber"] = "GoToSleep"]
                    /\ UNCHANGED << queue, barber, cust, served, current >>
               ELSE /\ current' = Head(queue)
                    /\ queue' = Tail(queue)
                    /\ cust' = [cust EXCEPT ![current'] = "cutting"]
                    /\ served' = Append(served, current')
                    /\ barber' = "cutting"
                    /\ pc' = [pc EXCEPT !["barber"] = "Finish"]
         /\ UNCHANGED seated

GoToSleep == /\ pc["barber"] = "GoToSleep"
             /\ barber' = "sleeping"
             /\ pc' = [pc EXCEPT !["barber"] = "Sleep"]
             /\ UNCHANGED << queue, cust, seated, served, current >>

Sleep == /\ pc["barber"] = "Sleep"
         /\ barber = "awake"
         /\ IF queue = <<>>
               THEN /\ barber' = "sleeping"
                    /\ pc' = [pc EXCEPT !["barber"] = "Sleep"]
                    /\ UNCHANGED << queue, cust, served, current >>
               ELSE /\ current' = Head(queue)
                    /\ queue' = Tail(queue)
                    /\ cust' = [cust EXCEPT ![current'] = "cutting"]
                    /\ served' = Append(served, current')
                    /\ barber' = "cutting"
                    /\ pc' = [pc EXCEPT !["barber"] = "Finish"]
         /\ UNCHANGED seated

Finish == /\ pc["barber"] = "Finish"
          /\ cust' = [cust EXCEPT ![current] = "done"]
          /\ barber' = "awake"
          /\ pc' = [pc EXCEPT !["barber"] = "Check"]
          /\ UNCHANGED << queue, seated, served, current >>

Barber == Check \/ GoToSleep \/ Sleep \/ Finish

(* Allow infinite stuttering to prevent deadlock on termination. *)
Terminating == /\ \A self \in ProcSet: pc[self] = "Done"
               /\ UNCHANGED vars

Next == Barber
           \/ (\E self \in Customers: Customer(self))
           \/ Terminating

Spec == /\ Init /\ [][Next]_vars
        /\ \A self \in Customers : WF_vars(Customer(self))
        /\ WF_vars(Barber)

Termination == <>(\A self \in ProcSet: pc[self] = "Done")

\* END TRANSLATION 
=============================================================================
