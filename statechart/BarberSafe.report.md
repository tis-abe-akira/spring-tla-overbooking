# BarberSafe

TLC reached 34 states and 41 steps. The chart draws 6 states and 9 arrows.
The chart does not draw 3 steps that stay in one chart state.

## NoDeadlock breaks
The shortest path has 5 steps:
0. 床屋は待合を確認中、待合は空
1. 客が来て座る: 床屋は待合を確認中、待合に 1 人
2. 客が来るが満席で帰る: 床屋は待合を確認中、待合に 1 人
3. 床屋が先頭の客を呼ぶ: 散髪中、待合は空
4. 散髪が終わる: 床屋は待合を確認中、待合は空
5. 待合が空だと確認する: 床屋は寝ている、待合は空

## Rules that hold
TypeOK, QueueWithinChairs, NoSleepingWithWaiting, AtMostOneCutting, ServedInSeatOrder
