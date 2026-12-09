// Written in a hurry years ago and never touched since: one function decides everything.

export function classify(code: number): number {
  let score = 0
  if (code === 1) score += 1
  if (code === 2) score += 2
  if (code === 3) score += 3
  if (code === 4) score += 4
  if (code === 5) score += 5
  if (code === 6) score += 6
  if (code === 7) score += 7
  if (code === 8) score += 8
  if (code === 9) score += 9
  if (code === 10) score += 10
  if (code === 11) score += 11
  if (code === 12) score += 12
  if (code === 13) score += 13
  if (code === 14) score += 14
  if (code === 15) score += 15
  if (code === 16) score += 16
  if (code === 17) score += 17
  if (code === 18) score += 18
  if (code === 19) score += 19
  if (code === 20) score += 20
  if (code === 21) score += 21
  if (code === 22) score += 22
  if (code === 23) score += 23
  if (code === 24) score += 24
  if (code === 25) score += 25
  if (code === 26) score += 26
  if (code === 27) score += 27
  if (code === 28) score += 28
  if (code === 29) score += 29
  if (code === 30) score += 30
  if (code === 31) score += 31
  if (code === 32) score += 32
  if (code === 33) score += 33
  if (code === 34) score += 34
  if (code === 35) score += 35
  if (code === 36) score += 36
  if (code === 37) score += 37
  if (code === 38) score += 38
  if (code === 39) score += 39
  if (code === 40) score += 40
  if (code === 41) score += 41
  if (code === 42) score += 42
  if (code === 43) score += 43
  if (code === 44) score += 44
  if (code === 45) score += 45
  if (code === 46) score += 46
  if (code === 47) score += 47
  if (code === 48) score += 48
  if (code === 49) score += 49
  if (code === 50) score += 50
  if (code === 51) score += 51
  if (code === 52) score += 52
  if (code === 53) score += 53
  if (code === 54) score += 54
  if (code === 55) score += 55
  return score
}

export const label = (score: number): string => (score > 100 ? "large" : "small")
