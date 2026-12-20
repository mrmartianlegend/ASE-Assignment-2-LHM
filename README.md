# LH Medical Company · Start a treatment course

This Java 21 console application follows an appointment from the initial request to the patient's decision on a treatment estimate. All records and fees are fictional.

[View the source code and tests](Lhm.java)

## Run the program

Download `Lhm.java` and open a terminal in its folder. The program uses only the Java standard library.

| Command | What it does |
| --- | --- |
| `java Lhm.java` | Runs the online example for P01. The patient accepts a £65 estimate. |
| `java Lhm.java run` | Starts an interactive booking. |
| `java Lhm.java test` | Runs all 20 tests. A successful run ends with `PASS 20 / 20`. |

## Try a walk-in appointment

Run `java Lhm.java run` and enter one response per prompt.

```text
P02
WALK_IN
Y
1
N
2026-11-20
N
```

P02 has an empty history. The practitioner can review it, quote £20 for one consultation block and record the refusal. The final line reads `C1 DECLINED`.

If a history lookup fails, the program blocks the estimate until a successful review. Test T15 checks that the practitioner can retry using the original course reference.

## Scope

Each run starts a new in-memory session dated 20 November 2026. The tests cover fee boundaries, estimate decisions, history checks and two simultaneous requests for one practitioner.
