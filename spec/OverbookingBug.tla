--------------------------- MODULE OverbookingBug ---------------------------
EXTENDS Naturals, FiniteSets

CONSTANTS Capacity, OverbookingLimit, Workers

ASSUME Capacity \in Nat /\ OverbookingLimit \in Nat /\ IsFiniteSet(Workers)

MaxAllowed == Capacity + OverbookingLimit

(*--algorithm OverbookingBug
variables
    reservedCount = 0,
    reservations = {};

process worker \in Workers
variables
    observedCount = 0;
begin
    CheckCapacity:
        observedCount := reservedCount;

    CommitReservation:
        if observedCount < MaxAllowed then
            reservedCount := reservedCount + 1;
            reservations := reservations \cup {self};
        end if;
end process;

end algorithm; *)
\* BEGIN TRANSLATION (chksum(pcal) = "3d7bb04b" /\ chksum(tla) = "9bad8d76")
VARIABLES pc, reservedCount, reservations, observedCount

vars == << pc, reservedCount, reservations, observedCount >>

ProcSet == (Workers)

Init == (* Global variables *)
        /\ reservedCount = 0
        /\ reservations = {}
        (* Process worker *)
        /\ observedCount = [self \in Workers |-> 0]
        /\ pc = [self \in ProcSet |-> "CheckCapacity"]

CheckCapacity(self) == /\ pc[self] = "CheckCapacity"
                       /\ observedCount' = [observedCount EXCEPT ![self] = reservedCount]
                       /\ pc' = [pc EXCEPT ![self] = "CommitReservation"]
                       /\ UNCHANGED << reservedCount, reservations >>

CommitReservation(self) == /\ pc[self] = "CommitReservation"
                           /\ IF observedCount[self] < MaxAllowed
                                 THEN /\ reservedCount' = reservedCount + 1
                                      /\ reservations' = (reservations \cup {self})
                                 ELSE /\ TRUE
                                      /\ UNCHANGED << reservedCount, 
                                                      reservations >>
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

TypeOK ==
    /\ reservedCount \in 0..Cardinality(Workers)
    /\ reservations \in SUBSET Workers
    /\ observedCount \in [Workers -> 0..Cardinality(Workers)]

NoOverbooking ==
    reservedCount <= MaxAllowed

ReservationCountConsistent ==
    reservedCount = Cardinality(reservations)

=============================================================================
