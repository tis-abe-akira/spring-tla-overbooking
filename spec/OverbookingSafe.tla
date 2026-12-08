-------------------------- MODULE OverbookingSafe --------------------------
EXTENDS Naturals, FiniteSets

CONSTANTS Capacity, OverbookingLimit, Workers

ASSUME Capacity \in Nat /\ OverbookingLimit \in Nat /\ IsFiniteSet(Workers)

MaxAllowed == Capacity + OverbookingLimit
Outcomes == {"pending", "confirmed", "conflict", "full"}

(*--algorithm OverbookingSafe
variables
    reservedCount = 0,
    version = 0,
    reservations = {};

process worker \in Workers
variables
    observedCount = 0,
    observedVersion = 0,
    outcome = "pending";
begin
    ReadEvent:
        observedCount := reservedCount;
        observedVersion := version;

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

TypeOK ==
    /\ reservedCount \in 0..MaxAllowed
    /\ version \in 0..MaxAllowed
    /\ reservations \in SUBSET Workers
    /\ observedCount \in [Workers -> 0..MaxAllowed]
    /\ observedVersion \in [Workers -> 0..MaxAllowed]
    /\ outcome \in [Workers -> Outcomes]

NoOverbooking ==
    reservedCount <= MaxAllowed

ReservationCountConsistent ==
    reservedCount = Cardinality(reservations)

ConfirmedMatchesReservations ==
    {w \in Workers : outcome[w] = "confirmed"} = reservations

VersionMatchesReservedCount ==
    version = reservedCount

=============================================================================
