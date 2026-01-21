---------------------------- MODULE _ItfTrace ----------------------------
LOCAL INSTANCE TLC
LOCAL INSTANCE TLCExt
LOCAL INSTANCE Json
LOCAL INSTANCE Sequences
LOCAL INSTANCE Naturals
LOCAL INSTANCE FiniteSets

CONSTANT _ItfTraceFile
CONSTANT _ItfTraceSource

\* Helper to convert a set to a sequence
LOCAL SetToSeq(S) ==
    LET f[s \in SUBSET S] ==
        IF s = {} THEN << >>
        ELSE LET x == CHOOSE x \in s : TRUE
             IN <<x>> \o f[s \ {x}]
    IN f[S]

LOCAL ItfTrace ==
    LET trace == ToTrace(CounterExample)
        \* Get variable names from the first state as a set
        varsSet == DOMAIN trace[1]
        \* Convert set to a sorted sequence for consistent ordering
        varSeq == SetToSeq(varsSet)

        \* Get current timestamp in milliseconds using JavaTime from TLC module
        timestamp == JavaTime

        \* Determine status based on whether there's a violation
        status == IF CounterExample.state = {} THEN "ok" ELSE "violation"

        \* Top-level metadata for ITF trace
        topMeta == [k \in {"format", "format-description", "source", "status", "description", "timestamp"} |->
            CASE k = "format" -> "ITF"
              [] k = "format-description" -> "https://apalache-mc.org/docs/adr/015adr-trace.html"
              [] k = "source" -> _ItfTraceSource
              [] k = "status" -> status
              [] k = "description" -> "Created by TLC on " \o ToString(JavaTime)
              [] k = "timestamp" -> timestamp]

        \* Convert trace to ITF states with metadata
        states == [i \in 1..Len(trace) |->
            LET state == trace[i]
                \* Create state record with #meta field
                stateWithMeta == [k \in varsSet \cup {"#meta"} |->
                    IF k = "#meta"
                    THEN [index |-> i + (0-1)]  \* 0-based indexing for ITF
                    ELSE state[k]]
            IN stateWithMeta]

        \* Check if there's a liveness loop by examining CounterExample.action
        \* For liveness violations, there's a back-edge from the last state to an earlier state
        \* A safety violation has empty action set or only forward edges
        actions == CounterExample.action
        hasLoop ==
            /\ actions # {}
            /\ \E a \in actions :
                /\ a[1][1] = Len(trace)  \* Action from last state
                /\ a[3][1] <= Len(trace)  \* Loops back to earlier state
                /\ a[3][1] < Len(trace)   \* Not to itself (that would be forward)

        \* If there's a loop, find the loop index
        loopIdx ==
            IF hasLoop THEN
                LET lastActions == {a \in actions : a[1][1] = Len(trace)}
                IN  IF lastActions # {}
                    THEN (CHOOSE a \in lastActions : TRUE)[3][1] + (0-1)  \* Convert to 0-based
                    ELSE 0
            ELSE 0

        \* Build ITF trace structure with top-level metadata and optional loop field
        baseTrace == [k \in {"#meta", "vars", "states"} |->
            CASE k = "#meta" -> topMeta
              [] k = "vars" -> varSeq
              [] k = "states" -> states]
        itfTrace == IF hasLoop
                    THEN baseTrace @@ [loop |-> loopIdx]
                    ELSE baseTrace
    IN itfTrace

_ItfTrace ==
    IF CounterExample.state = {} THEN TRUE ELSE
        /\ ItfSerialize(_ItfTraceFile, ItfTrace)
        /\ PrintT("CounterExample written (ITF): " \o _ItfTraceFile)

=============================================================================
