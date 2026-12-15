(ns flex.endpoint
  {:outputs [:c-header]})

;; Advance toward the previous target before accepting the new event.
(defn advance [progress :- float goal :- float elapsed :- double :-> float]
  (let [step (/ (float (max 0.0 elapsed)) 200.0f)]
    (if (< progress goal)
      (fminf goal (+ progress step))
      (fmaxf goal (- progress step)))))

(defn flex-transition-update
  [state :- (* flex-endpoint) target :- int now :- double :-> float]
  (let [progress (if state->initialized
                   (advance state->progress (float state->target) (- now state->last-ms))
                   (float target))
        t (fabsf progress)]
    (set! state->initialized 1)
    (set! state->progress progress)
    (set! state->target target)
    (set! state->last-ms now)
    (copysignf (* t t (- 3.0f (* 2.0f t))) progress)))
