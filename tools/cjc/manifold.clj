(ns cjc.manifold
  "Compare Manifold Garden's freestanding camera with a replacement Aim.h."
  (:require [babashka.fs :as fs]
            [babashka.process :as p]))

(def here (fs/parent (fs/canonicalize *file*)))
(def src (fs/path (fs/parent (fs/parent here)) "src/manifold"))

(load-file (str (fs/path here "compiler.clj")))
(require '[cjc.compiler :as compiler])

(def options
  {:native-types '#{Position Rotation Object View _Bool}
   :native-globals '#{changing wallTurn extendedLook originalMin originalMax lastRay tracked
                      finalView keepAim spring departure flexActive}
   :exports '#{GravityHeld AimJump CompareTurn TurnDelta}})

(defn candidate []
  (let [input (fs/file here "manifold/Aim.h.cjc")
        module (compiler/read-module (slurp input))]
    (str (slurp (fs/file here "manifold/host.h")) "\n"
         (:code (first (compiler/compile-module module input options)))
         "\n#undef HeldInput\n#undef ObjectAt\n#undef RotationAt\n#undef IntAt\n#undef FloatAt\n")))

(defn camera [dir mode aim oversized]
  ;; Match launcher.manifold/assemble. No retail files or game session needed.
  (:out (p/shell {:dir dir :out :string :shutdown p/destroy}
                 "clang" "-target" "x86_64-pc-windows-msvc" "-S" "-O2"
                 (str "-DAIM_DIRECTION=" aim) (str "-D" mode "=1") (str "-DOVERSIZED=" oversized)
                 "-fno-math-errno" "-ffreestanding" "-fno-asynchronous-unwind-tables"
                 "camera.c" "-o" "-")))

(defn compare-aim [candidate]
  (fs/with-temp-dir [dir {}]
    (doseq [file (concat (fs/glob src "*.h") [(fs/path src "camera.c")])]
      (fs/copy file (fs/path dir (fs/file-name file))))
    (spit (fs/file dir "Aim.h") candidate)
    (doseq [mode ["PLAY" "GRAVITY"] aim [0 1] oversized [0 1]]
      (let [reference (camera src mode aim oversized)
            actual (camera dir mode aim oversized)]
        (assert (and (seq reference) (= actual reference)) (str "Camera mismatch " [mode aim oversized]))
        (println mode aim oversized "Win64 camera assembly identical")))))

(when (= *file* (System/getProperty "babashka.file"))
  (if (= "emit" (first *command-line-args*)) (print (candidate)) (compare-aim (candidate))))
