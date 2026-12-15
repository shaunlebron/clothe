(ns flex.endpoint
  {:outputs [:c-header]})

;; Advance toward the previous target before accepting the new event.
(defn ^float advance [^float progress ^float goal ^double elapsed]
  (let [step (/ (float (max 0.0 elapsed)) (float 200.0))]
    (if (< progress goal)
      (min goal (+ progress step))
      (max goal (- progress step)))))

(defn ^float flex-transition-update [^flex-endpoint* state ^int target ^double now]
  (let [progress (if (.initialized state)
                   (advance (.progress state) (float (.target state)) (- now (.last-ms state)))
                   (float target))
        t (abs progress)]
    (set! (.initialized state) 1)
    (set! (.progress state) progress)
    (set! (.target state) target)
    (set! (.last-ms state) now)
    (copysign (* t t (- (float 3.0) (* (float 2.0) t))) progress)))
