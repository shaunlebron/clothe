(ns flex.endpoint
  {:outputs [:c-header]})

;; Advance toward the previous target before accepting the new event.
(defn advance [progress :- float goal :- float elapsed :- double :-> float]
  (let [step (/ (float (max 0.0 elapsed)) (float 200.0))]
    (if (< progress goal)
      (min goal (+ progress step))
      (max goal (- progress step)))))

(defn flex-transition-update
  [state :- (* flex-endpoint) target :- int now :- double :-> float]
  (let [progress (if state->initialized
                   (advance state->progress (float state->target) (- now state->last-ms))
                   (float target))
        t (abs progress)]
    (set! state->initialized 1)
    (set! state->progress progress)
    (set! state->target target)
    (set! state->last-ms now)
    (copysign (* t t (- (float 3.0) (* (float 2.0) t))) progress)))
