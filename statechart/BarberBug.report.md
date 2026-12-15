# BarberBug

TLC reached 53 states and 62 steps. The chart draws 9 states and 12 arrows.
The chart does not draw 7 steps that stay in one chart state.

## NoSleepingWithWaiting breaks
The shortest path has 3 steps:
0. 床屋は待合を確認中、待合は空
1. 待合が空だと確認する: 床屋は寝ようとしている、待合は空
2. 客が来て座る: 床屋は寝ようとしている、待合に 1 人
3. 床屋が寝る: 床屋は寝ている、待合に 1 人

## NoDeadlock breaks
The shortest path has 4 steps:
0. 床屋は待合を確認中、待合は空
1. 待合が空だと確認する: 床屋は寝ようとしている、待合は空
2. 客が来て座る: 床屋は寝ようとしている、待合に 1 人
3. 客が来るが満席で帰る: 床屋は寝ようとしている、待合に 1 人
4. 床屋が寝る: 床屋は寝ている、待合に 1 人

## Rules that hold
TypeOK, QueueWithinChairs, AtMostOneCutting, ServedInSeatOrder
