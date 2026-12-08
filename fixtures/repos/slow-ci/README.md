# slow-ci

A sample repo whose CI is too slow, for Anubis's `ci-durations` and `ci-job-times` checks. It declares a budget for its build job
(target 300 s, alarm 600 s) and a 20-minute time-out; the runs Anubis's tests answer with take 700, 650 and 720 s, so the job is
over its alarm and uses 60% of its time-out. The time-out of its e2e job is an expression, which nobody can read.
